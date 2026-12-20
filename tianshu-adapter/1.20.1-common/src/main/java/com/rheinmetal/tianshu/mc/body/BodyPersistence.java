package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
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
    private static final int MAIN_SLOTS = 36;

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
        CompoundTag root = new CompoundTag();
        root.putInt("version", VERSION);
        ListTag saved = new ListTag();
        for (BodyRegistry.BodyState state : bodies.states()) {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("id", state.id());
            tag.putString("kind", state.kind().token());
            tag.putString("carrier", state.carrierToken());
            if (state.appearance() != null) {
                tag.putString("appearance", state.appearance().toString());
            }
            if (state.owner() != null) {
                tag.putUUID("owner", state.owner());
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
            // Playerdata owns all human inventory and equipment, including the selected hotbar stack.
            if (state.kind() == BodyKind.CUSTOM) {
                ListTag equipment = new ListTag();
                for (EntitySlot slot : EntitySlot.values()) {
                    ItemStack stack = bodies.equipment(state.id().toString(), slot);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    CompoundTag item = new CompoundTag();
                    item.putString("slot", slot.name());
                    item.put("item", writtenStack(stack));
                    equipment.add(item);
                }
                tag.put("equipment", equipment);
            }
            if (state.kind() == BodyKind.CUSTOM && state.inventory() != null) {
                ListTag inventory = new ListTag();
                for (int slot = 0; slot < MAIN_SLOTS; slot++) {
                    ItemStack stack = state.inventory().getItem(slot);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    CompoundTag item = new CompoundTag();
                    item.putInt("slot", slot);
                    item.put("item", writtenStack(stack));
                    inventory.add(item);
                }
                tag.put("inventory", inventory);
            }
            saved.add(tag);
        }
        root.put("bodies", saved);
        Path path = server.getWorldPath(LevelResource.ROOT).resolve(FILE);
        Path temporary = path.resolveSibling(FILE + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            // Write beside the real file, then swap: a crash mid-write must never leave a half file where a good one was.
            // This generation's NBT file API takes `File`, and its reader takes a size bound from NbtAccounter's own
            // constants rather than a factory method.
            NbtIo.writeCompressed(root, temporary.toFile());
            replaceAtomically(temporary, path);
        } catch (IOException failure) {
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

    /**
     * Writes one stack into a fresh compound. Before 1.20.5 a stack is saved as plain NBT with no component layer and no
     * version stamp, so the whole operation is "save into a new tag".
     */
    private static CompoundTag writtenStack(ItemStack stack) {
        CompoundTag saved = new CompoundTag();
        stack.save(saved);
        return saved;
    }

    /**
     * Reads one stack back. This era has no component-aware parse that can refuse: {@link ItemStack#of} answers an empty
     * stack for anything it cannot read, so one damaged entry drops that stack instead of failing the whole body file.
     */
    private static Optional<ItemStack> readStack(CompoundTag item) {
        ItemStack stack = ItemStack.of(item.getCompound("item"));
        return stack.isEmpty() ? Optional.empty() : Optional.of(stack);
    }

    public void load(MinecraftServer server, BodyRegistry bodies) {
        Path path = server.getWorldPath(LevelResource.ROOT).resolve(FILE);
        if (Files.notExists(path)) {
            loadFailed = false;
            return;
        }
        try {
            // The size bound is not a parameter on this generation's compressed reader: it opens the file with the
            // game's own default allowance, which a body record is far below.
            CompoundTag root = NbtIo.readCompressed(path.toFile());
            if (root.getInt("version") > VERSION || !root.contains("bodies", Tag.TAG_LIST)) {
                throw new IOException("body.load.unsupported_format");
            }
            ListTag saved = root.getList("bodies", Tag.TAG_COMPOUND);
            boolean complete = true;
            for (int index = 0; index < saved.size(); index++) {
                try {
                    restoreOne(server, bodies, saved.getCompound(index));
                } catch (RuntimeException failure) {
                    complete = false;
                    LOGGER.warn("body.load.record_failed index=" + index, failure);
                }
            }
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
        if (!tag.contains("id") || !tag.contains("kind") || tag.getBoolean("playerLike")) {
            return;
        }
        UUID id = tag.getUUID("id");
        Optional<BodyKind> kind = BodyKind.parse(tag.getString("kind"));
        if (kind.isEmpty()) {
            return;
        }
        boolean online = !tag.contains("online") || tag.getBoolean("online");
        Entity entity = kind.get() == BodyKind.HUMAN
                ? online ? server.getPlayerList().getPlayer(id) : null
                : find(server, id);
        // Early records stored only the shape. Learn their exact type when the original UUID loads.
        String carrier = tag.getString("carrier");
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
                || !declaredInventory ? null : new SimpleContainer(MAIN_SLOTS);
        ListTag items = tag.getList("inventory", Tag.TAG_COMPOUND);
        for (int index = 0; index < items.size() && restoredInventory != null; index++) {
            CompoundTag item = items.getCompound(index);
            int slot = item.getInt("slot");
            if (slot < 0 || slot >= MAIN_SLOTS || !item.contains("item")) {
                continue;
            }
            readStack(item).ifPresent(value -> restoredInventory.setItem(slot, value));
        }
        String dimension = tag.contains("dimension")
                ? tag.getString("dimension")
                : (entity == null ? "" : entity.level().dimension().location().toString());
        net.minecraft.world.phys.Vec3 position = tag.contains("x")
                ? new net.minecraft.world.phys.Vec3(tag.getDouble("x"), tag.getDouble("y"), tag.getDouble("z"))
                : (entity == null ? net.minecraft.world.phys.Vec3.ZERO : entity.position());
        var state = new BodyRegistry.BodyState(id, kind.get(), carrier, restoredInventory,
                tag.hasUUID("owner") ? tag.getUUID("owner") : null, tag.getString("ownerModule"),
                tag.getBoolean("operator"), entity, dimension, position);
        if (tag.contains("online") && !tag.getBoolean("online")) {
            state.setShouldBeOnline(false);
        }
        bodies.restore(state, tag.contains("activeSlot") ? tag.getInt("activeSlot") : -1);
        if (tag.contains("appearance")) {
            com.rheinmetal.tianshu.api.entity.AppearanceId.parse(tag.getString("appearance"))
                    .ifPresent(appearance -> bodies.bindAppearance(id.toString(), appearance));
        }
        ListTag equipment = tag.getList("equipment", Tag.TAG_COMPOUND);
        for (int index = 0; state.kind() == BodyKind.CUSTOM && index < equipment.size(); index++) {
            CompoundTag item = equipment.getCompound(index);
            EntitySlot slot = null;
            for (EntitySlot candidate : EntitySlot.values()) {
                if (candidate.name().equals(item.getString("slot"))) {
                    slot = candidate;
                }
            }
            if (slot == null || !item.contains("item")) {
                continue;
            }
            EntitySlot target = slot;
            readStack(item).ifPresent(stack -> bodies.setEquipment(id.toString(), target, stack));
        }
        bodies.applyEquipment(state);
        EntityAccess access = parseAccess(tag.getString("access"));
        var players = new LinkedHashSet<UUID>();
        ListTag trusted = tag.getList("trusted", Tag.TAG_STRING);
        for (int index = 0; index < trusted.size(); index++) {
            try {
                players.add(UUID.fromString(trusted.getString(index)));
            } catch (IllegalArgumentException notAUuid) {
                LOGGER.warn("body.load.invalid_trusted_id");
            }
        }
        bodies.restoreAccess(id, access, players);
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
