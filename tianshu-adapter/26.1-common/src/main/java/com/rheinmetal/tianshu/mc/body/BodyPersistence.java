package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.mc.storage.Tags;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;

/**
 * Saves body metadata and custom inventories and equipment across restarts, keyed by entity id.
 *
 * <p>Custom carriers are saved with their chunks. Their registry entries wait for the original entity to load.
 * Human bodies use vanilla playerdata for all their items.</p>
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
            loadFailed = !restoreSnapshot(server, bodies, root);
            if (loadFailed) {
                return;
            }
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

    /** Restore independent records even when one fails. Only a complete read can replace the previous save. */
    static boolean restoreSnapshot(MinecraftServer server, BodyRegistry bodies, CompoundTag root) {
        if (!Tags.has(root, "bodies", Tag.TAG_LIST)) {
            return false;
        }
        ListTag saved = Tags.list(root, "bodies", Tag.TAG_COMPOUND);
        RegistryOps<Tag> ops = itemOps(server);
        boolean complete = true;
        for (int index = 0; index < saved.size(); index++) {
            CompoundTag record = Tags.compound(saved, index);
            try {
                restoreOne(server, bodies, record, ops);
            } catch (RuntimeException failure) {
                complete = false;
                LOGGER.warn("body.load.failed id=" + Tags.uuid(record, "id"), failure);
            }
        }
        return complete;
    }

    private static void restoreOne(MinecraftServer server, BodyRegistry bodies, CompoundTag tag, RegistryOps<Tag> ops) {
        // Pre-alpha player carriers have no corresponding NPC entity in the world save.
        if (Tags.flag(tag, "playerLike")) {
            return;
        }
        UUID id = Tags.uuid(tag, "id").orElseThrow();
        BodyKind kind = BodyKind.parse(Tags.string(tag, "kind")).orElseThrow();
        boolean online = !tag.contains("online") || Tags.flag(tag, "online");
        Entity entity = switch (kind) {
            case MARKER, CUSTOM -> find(server, id);
            case HUMAN -> online ? server.getPlayerList().getPlayer(id) : null;
        };
        // Early records stored only the shape. Learn their exact type when the original UUID loads.
        String carrier = Tags.string(tag, "carrier");
        if (BodyKind.parse(carrier).isPresent()) {
            carrier = "";
        }
        if (!BodyRegistry.matches(kind, carrier, entity)) {
            entity = null;
        }
        // Decode all custom items before publishing the body or touching its carrier. Humans own their playerdata.
        Container inventory = switch (kind) {
            case MARKER -> null;
            case HUMAN -> entity instanceof ServerPlayer player ? player.getInventory() : null;
            case CUSTOM -> readInventory(ops, tag, carrier);
        };
        Map<EntitySlot, ItemStack> equipment = kind == BodyKind.CUSTOM ? readEquipment(ops, tag) : Map.of();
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
                : (entity == null ? "" : entity.level().dimension().identifier().toString());
        net.minecraft.world.phys.Vec3 position = tag.contains("x")
                ? new net.minecraft.world.phys.Vec3(Tags.decimal(tag, "x"), Tags.decimal(tag, "y"), Tags.decimal(tag, "z"))
                : (entity == null ? net.minecraft.world.phys.Vec3.ZERO : entity.position());
        var state = new BodyRegistry.BodyState(id, kind, carrier, inventory, Tags.uuid(tag, "owner").orElse(null),
                Tags.string(tag, "ownerModule"), Tags.flag(tag, "operator"), entity, dimension, position);
        state.setShouldBeOnline(online);
        bodies.restore(state, tag.contains("activeSlot") ? Tags.integer(tag, "activeSlot") : -1);
        if (appearance != null) {
            bodies.bindAppearance(id.toString(), appearance);
        }
        if (kind == BodyKind.CUSTOM) {
            equipment.forEach((slot, stack) -> bodies.setEquipment(id.toString(), slot, stack));
            bodies.applyEquipment(state);
        }
        bodies.restoreAccess(id, access, players);
    }

    // Older records may omit a list. A present list of the wrong type must never turn into an empty inventory.
    private static ListTag itemEntries(CompoundTag tag, String key) {
        if (!tag.contains(key)) {
            return new ListTag();
        }
        if (!Tags.has(tag, key, Tag.TAG_LIST)) {
            throw new IllegalArgumentException("body.load.invalid_" + key);
        }
        return Tags.list(tag, key, Tag.TAG_COMPOUND);
    }

    private static Container readInventory(RegistryOps<Tag> ops, CompoundTag tag, String carrier) {
        ListTag entries = itemEntries(tag, "inventory");
        boolean hasInventory = BodyCarriers.spec(carrier)
                .map(spec -> spec.capabilities().contains(EntityCapability.INVENTORY)).orElse(true);
        if (!hasInventory) {
            if (!entries.isEmpty()) {
                throw new IllegalArgumentException("body.load.inventory_unavailable");
            }
            return null;
        }
        var inventory = new SimpleContainer(Inventory.INVENTORY_SIZE);
        for (int index = 0; index < entries.size(); index++) {
            CompoundTag entry = Tags.compound(entries, index);
            if (!(entry.get("slot") instanceof IntTag)) {
                throw new IllegalArgumentException("body.load.invalid_inventory_slot");
            }
            int slot = Tags.integer(entry, "slot");
            if (slot < 0 || slot >= inventory.getContainerSize() || !inventory.getItem(slot).isEmpty()) {
                throw new IllegalArgumentException("body.load.invalid_inventory_slot");
            }
            ItemStack stack = decodeItem(ops, entry);
            // SimpleContainer.setItem would silently clamp this stack.
            if (stack.getCount() > inventory.getMaxStackSize(stack)) {
                throw new IllegalArgumentException("body.load.invalid_item_count");
            }
            inventory.setItem(slot, stack);
        }
        return inventory;
    }

    private static Map<EntitySlot, ItemStack> readEquipment(RegistryOps<Tag> ops, CompoundTag tag) {
        ListTag entries = itemEntries(tag, "equipment");
        var equipment = new EnumMap<EntitySlot, ItemStack>(EntitySlot.class);
        for (int index = 0; index < entries.size(); index++) {
            CompoundTag entry = Tags.compound(entries, index);
            EntitySlot slot = EntitySlot.valueOf(Tags.string(entry, "slot"));
            if (equipment.putIfAbsent(slot, decodeItem(ops, entry)) != null) {
                throw new IllegalArgumentException("body.load.duplicate_equipment_slot");
            }
        }
        return equipment;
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

    private static RegistryOps<Tag> itemOps(MinecraftServer server) {
        return RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
    }

    private static Tag encodeItem(RegistryOps<Tag> ops, ItemStack stack) {
        return ItemStack.CODEC.encodeStart(ops, stack).getOrThrow();
    }

    private static ItemStack decodeItem(RegistryOps<Tag> ops, CompoundTag entry) {
        if (!(entry.get("item") instanceof CompoundTag item)) {
            throw new IllegalArgumentException("body.load.invalid_item");
        }
        ItemStack stack = ItemStack.CODEC.parse(ops, item).getOrThrow();
        // Only an omitted count may use the codec default. Reject lossy numeric conversions.
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("body.load.invalid_item_count");
        }
        if (item.contains("count") && Tags.decimal(item, "count") != stack.getCount()) {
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
