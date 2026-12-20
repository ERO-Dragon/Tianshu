package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.mc.storage.Tags;

import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.rheinmetal.tianshu.api.LogSink;

/**
 * Saves the body registry across restarts: kind, owner, active slot and the 36 main slots, keyed by entity id.
 *
 * <p>The carrier entity itself already belongs to the world, so a restart keeps it; this file only restores the
 * registry entry and the inventory the platform owns. A body whose entity cannot be found (unloaded chunk, removed
 * by an operator) is skipped instead of being recreated at a guessed position.</p>
 */
public final class BodyPersistence {

    private static final LogSink LOGGER = LogSink.SYSTEM;
    private static final String FILE = "tianshu_bodies.nbt";
    private static final int VERSION = 4;
    private static final int SAVE_INTERVAL_TICKS = 6000;

    private int ticks;
    /** Set when the file could not be read: until a read succeeds, this process must not overwrite it. */
    private boolean loadFailed = true;

    BodyPersistence() {
    }

    /** Called once per server tick; writes every five minutes so a crash loses at most that window. */
    public void tick(MinecraftServer server, BodyRegistry bodies) {
        if (++ticks >= SAVE_INTERVAL_TICKS) {
            ticks = 0;
            save(server, bodies);
        }
    }

    public void save(MinecraftServer server, BodyRegistry bodies) {
        if (loadFailed) {
            // A read failure means the registry does not know what the file held; writing now would replace a good
            // snapshot with a partial one. The file stays as it is until a read succeeds.
            LOGGER.warn("body.save.unverified_snapshot");
            return;
        }
        Path path = server.getWorldPath(LevelResource.ROOT).resolve(FILE);
        Path temporary = path.resolveSibling(FILE + ".tmp");
        try {
            CompoundTag root = snapshot(server, bodies);
            Files.createDirectories(path.getParent());
            // Write beside the real file, then swap: a crash mid-write must never leave a half file where a good one was.
            NbtIo.writeCompressed(root, temporary);
            replaceAtomically(temporary, path);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("body.save.failed", failure);
        }
    }

    private static void replaceAtomically(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
            Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public void load(MinecraftServer server, BodyRegistry bodies) {
        Path path = server.getWorldPath(LevelResource.ROOT).resolve(FILE);
        if (Files.notExists(path)) {
            loadFailed = false;
            return;
        }
        try {
            CompoundTag root = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
            if (Tags.integer(root, "version") > VERSION || !Tags.has(root, "bodies", Tag.TAG_LIST)) {
                throw new IOException("body.load.unsupported_format");
            }
            ListTag saved = Tags.list(root, "bodies", Tag.TAG_COMPOUND);
            boolean complete = restoreRecords(server, bodies, saved);
            loadFailed = !complete;
            // A record whose carrier is not loaded yet is not a restored body: the chunk may simply not be in memory
            // at this point, and saying "restored" for it sent a reader looking for a body that only shows up once its
            // chunk loads. Two numbers, so the line means what it says.
            var restored = bodies.states();
            long attached = restored.stream().filter(BodyRegistry.BodyState::loaded).count();
            LOGGER.info("body.load.complete attached=" + attached
                    + " waiting=" + (restored.size() - attached) + " total=" + restored.size());
        } catch (IOException | RuntimeException failure) {
            // Remembered, not just logged: a save on top of an unreadable file would replace whatever the file still
            // held with the partial set this process happened to see.
            loadFailed = true;
            LOGGER.warn("body.load.failed", failure);
        }
    }

    private static void restoreOne(MinecraftServer server, BodyRegistry bodies, CompoundTag tag) {
        // Pre-alpha player carriers have no corresponding NPC entity in the world save.
        if (!tag.contains("id") || !tag.contains("kind") || Tags.flag(tag, "playerLike")) {
            return;
        }
        UUID id = Tags.uuid(tag, "id").orElseThrow();
        Optional<BodyKind> kind = BodyKind.parse(Tags.string(tag, "kind"));
        if (kind.isEmpty()) {
            return;
        }
        boolean online = !tag.contains("online") || Tags.flag(tag, "online");
        Entity entity = kind.get() == BodyKind.HUMAN
                ? online ? server.getPlayerList().getPlayer(id) : null
                : find(server, id);
        // Early records stored only the shape. Learn their exact type when the original UUID loads.
        String carrier = Tags.string(tag, "carrier");
        if (BodyKind.parse(carrier).isPresent()) {
            carrier = "";
        }
        if (!BodyRegistry.matches(kind.get(), carrier, entity)) {
            entity = null;
        }
        // A marker has no inventory and a player body keeps its items in playerdata, so neither gets a container here.
        // A declared body without the INVENTORY capability has nowhere to put things either, and the same rule has to
        // hold after a reload or the body would gain a container the world never had.
        boolean declaredInventory = BodyCarriers.spec(carrier)
                .map(spec -> spec.capabilities().contains(com.rheinmetal.tianshu.api.entity.EntityCapability.INVENTORY))
                .orElse(true);
        Container restoredInventory = kind.get() == BodyKind.MARKER || kind.get() == BodyKind.HUMAN
                || !declaredInventory ? null : new SimpleContainer(Inventory.INVENTORY_SIZE);
        ListTag items = Tags.list(tag, "inventory", Tag.TAG_COMPOUND);
        for (int index = 0; index < items.size() && restoredInventory != null; index++) {
            CompoundTag item = Tags.compound(items, index);
            var slotTag = item.get("slot");
            if (!(slotTag instanceof net.minecraft.nbt.IntTag slotValue)
                    || slotValue.value() < 0 || slotValue.value() >= restoredInventory.getContainerSize()
                    || !restoredInventory.getItem(slotValue.value()).isEmpty()) {
                throw new IllegalArgumentException("body.load.invalid_inventory_slot");
            }
            if (!item.contains("item")) {
                throw new IllegalArgumentException("body.load.missing_inventory_item");
            }
            ItemStack stack = decodeItem(itemOps(server), item.get("item"));
            // SimpleContainer.setItem would silently clamp this stack.
            if (stack.getCount() > restoredInventory.getMaxStackSize(stack)) {
                throw new IllegalArgumentException("body.load.invalid_item_count");
            }
            restoredInventory.setItem(slotValue.value(), stack);
        }
        List<SavedEquipment> restoredEquipment = readEquipment(server, kind.get(), tag);
        EntityAccess access = parseAccess(Tags.string(tag, "access"));
        var players = new LinkedHashSet<UUID>();
        ListTag trusted = Tags.list(tag, "trusted", Tag.TAG_STRING);
        for (int index = 0; index < trusted.size(); index++) {
            try {
                players.add(UUID.fromString(Tags.string(trusted, index)));
            } catch (IllegalArgumentException notAUuid) {
                LOGGER.warn("body.load.invalid_trusted_id");
            }
        }
        var appearance = tag.contains("appearance")
                ? com.rheinmetal.tianshu.api.entity.AppearanceId.parse(Tags.string(tag, "appearance")).orElse(null)
                : null;
        String dimension = tag.contains("dimension")
                ? Tags.string(tag, "dimension")
                : (entity == null ? "" : entity.level().dimension().location().toString());
        net.minecraft.world.phys.Vec3 position = tag.contains("x")
                ? new net.minecraft.world.phys.Vec3(Tags.decimal(tag, "x"), Tags.decimal(tag, "y"), Tags.decimal(tag, "z"))
                : (entity == null ? net.minecraft.world.phys.Vec3.ZERO : entity.position());
        // One item source for a player body: the player's own inventory, never a container built from the record.
        Container inventory = kind.get() == BodyKind.HUMAN
                && entity instanceof net.minecraft.server.level.ServerPlayer player
                ? player.getInventory()
                : restoredInventory;
        var state = new BodyRegistry.BodyState(id, kind.get(), carrier, inventory, Tags.uuid(tag, "owner").orElse(null),
                Tags.string(tag, "ownerModule"), Tags.flag(tag, "operator"), entity, dimension, position);
        if (tag.contains("online") && !Tags.flag(tag, "online")) {
            state.setShouldBeOnline(false);
        }
        bodies.restore(state, tag.contains("activeSlot") ? Tags.integer(tag, "activeSlot") : -1);
        if (appearance != null) {
            bodies.bindAppearance(id.toString(), appearance);
        }
        if (kind.get() == BodyKind.CUSTOM) {
            for (SavedEquipment item : restoredEquipment) {
                bodies.setEquipment(id.toString(), item.slot(), item.stack());
            }
            BodyRegistry.BodyState restored = bodies.state(id.toString()).orElse(null);
            if (restored != null) {
                bodies.applyEquipment(restored);
            }
        }
        bodies.restoreAccess(id, access, players);
    }

    private static List<SavedEquipment> readEquipment(MinecraftServer server, BodyKind kind, CompoundTag tag) {
        if (kind != BodyKind.CUSTOM) {
            return List.of();
        }
        RegistryOps<Tag> ops = itemOps(server);
        ListTag saved = Tags.list(tag, "equipment", Tag.TAG_COMPOUND);
        List<SavedEquipment> equipment = new ArrayList<>(saved.size());
        for (int index = 0; index < saved.size(); index++) {
            CompoundTag item = Tags.compound(saved, index);
            String slotName = Tags.string(item, "slot");
            EntitySlot slot = null;
            for (EntitySlot candidate : EntitySlot.values()) {
                if (candidate.name().equals(slotName)) {
                    slot = candidate;
                    break;
                }
            }
            if (slot == null) {
                throw new IllegalArgumentException("body.load.invalid_equipment_slot");
            }
            if (!item.contains("item")) {
                throw new IllegalArgumentException("body.load.missing_equipment_item");
            }
            EntitySlot resolved = slot;
            if (equipment.stream().anyMatch(existing -> existing.slot() == resolved)) {
                throw new IllegalArgumentException("body.load.duplicate_equipment_slot");
            }
            equipment.add(new SavedEquipment(slot, decodeItem(ops, item.get("item"))));
        }
        return List.copyOf(equipment);
    }

    static CompoundTag snapshot(MinecraftServer server, BodyRegistry bodies) {
        CompoundTag root = new CompoundTag();
        root.putInt("version", VERSION);
        ListTag saved = new ListTag();
        RegistryOps<Tag> ops = itemOps(server);
        for (BodyRegistry.BodyState state : bodies.states()) {
            CompoundTag tag = new CompoundTag();
            Tags.putUuid(tag, "id", state.id());
            tag.putString("kind", state.kind().token());
            tag.putString("carrier", state.carrierToken());
            if (state.appearance() != null) {
                tag.putString("appearance", state.appearance().toString());
            }
            if (state.owner() != null) {
                Tags.putUuid(tag, "owner", state.owner());
            }
            tag.putString("ownerModule", state.ownerModule());
            tag.putBoolean("operator", state.operator());
            tag.putBoolean("online", state.shouldBeOnline());
            // Where the body is, not only which entity carries it: an unloaded carrier still has a home.
            tag.putString("dimension", state.dimensionId());
            tag.putDouble("x", state.position().x);
            tag.putDouble("y", state.position().y);
            tag.putDouble("z", state.position().z);
            tag.putInt("activeSlot", bodies.activeSlot(state.id().toString()));
            tag.putString("access", bodies.access(state.id().toString()).name());
            ListTag trusted = new ListTag();
            for (UUID player : bodies.trusted(state.id().toString())) {
                trusted.add(StringTag.valueOf(player.toString()));
            }
            tag.put("trusted", trusted);
            saved.add(tag);
            // Human inventory and equipment are owned and saved together by the player.
            if (state.kind() != BodyKind.CUSTOM) {
                continue;
            }
            ListTag equipment = new ListTag();
            for (EntitySlot slot : EntitySlot.values()) {
                ItemStack stack = bodies.equipment(state.id().toString(), slot);
                if (stack.isEmpty()) {
                    continue;
                }
                CompoundTag item = new CompoundTag();
                item.putString("slot", slot.name());
                item.put("item", encodeItem(ops, stack));
                equipment.add(item);
            }
            tag.put("equipment", equipment);
            ListTag inventory = new ListTag();
            if (state.inventory() != null) {
                for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                    ItemStack stack = state.inventory().getItem(slot);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    CompoundTag item = new CompoundTag();
                    item.putInt("slot", slot);
                    item.put("item", encodeItem(ops, stack));
                    inventory.add(item);
                }
            }
            tag.put("inventory", inventory);
        }
        root.put("bodies", saved);
        return root;
    }

    static boolean restoreSnapshot(MinecraftServer server, BodyRegistry bodies, CompoundTag root) {
        return restoreRecords(server, bodies, Tags.list(root, "bodies", Tag.TAG_COMPOUND));
    }

    private static boolean restoreRecords(MinecraftServer server, BodyRegistry bodies, ListTag saved) {
        boolean complete = true;
        for (int index = 0; index < saved.size(); index++) {
            CompoundTag record = Tags.compound(saved, index);
            try {
                restoreOne(server, bodies, record);
            } catch (RuntimeException failure) {
                complete = false;
                LOGGER.warn("body.load.failed id=" + Tags.uuid(record, "id"), failure);
            }
        }
        return complete;
    }

    private record SavedEquipment(EntitySlot slot, ItemStack stack) {
    }

    private static RegistryOps<Tag> itemOps(MinecraftServer server) {
        return RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
    }

    private static Tag encodeItem(RegistryOps<Tag> ops, ItemStack stack) {
        return ItemStack.CODEC.encodeStart(ops, stack).getOrThrow();
    }

    private static ItemStack decodeItem(RegistryOps<Tag> ops, Tag tag) {
        ItemStack stack = ItemStack.CODEC.parse(ops, tag).getOrThrow();
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("body.load.invalid_item");
        }
        // The vanilla codec defaults an invalid count to one. Only an omitted count may use that default.
        if (tag instanceof CompoundTag compound && compound.contains("count")
                && compound.getInt("count").orElseThrow() != stack.getCount()) {
            throw new IllegalArgumentException("body.load.invalid_item_count");
        }
        return stack;
    }

    private static EntityAccess parseAccess(String name) {
        for (EntityAccess access : EntityAccess.values()) {
            if (access.name().equalsIgnoreCase(name)) {
                return access;
            }
        }
        return EntityAccess.OWNER;
    }

    private static Entity find(MinecraftServer server, UUID id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity found = level.getEntity(id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
