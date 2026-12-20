package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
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
        try {
            CompoundTag root = snapshot(server, bodies);
            Files.createDirectories(path.getParent());
            Path temporary = Files.createTempFile(path.getParent(), FILE, ".tmp");
            try {
                NbtIo.writeCompressed(root, temporary);
                replaceAtomically(temporary, path);
            } finally {
                Files.deleteIfExists(temporary);
            }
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
            loadFailed = !restoreSnapshot(server, bodies, root);
            if (loadFailed) {
                return;
            }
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
        if ((root.contains("version") && !root.contains("version", Tag.TAG_INT))
                || root.getInt("version") > VERSION || !(root.get("bodies") instanceof ListTag saved)
                || (!saved.isEmpty() && saved.getElementType() != Tag.TAG_COMPOUND)) {
            LOGGER.warn("body.load.unsupported_format");
            return false;
        }
        var restoredIds = new HashSet<UUID>();
        boolean complete = true;
        for (int index = 0; index < saved.size(); index++) {
            CompoundTag record = saved.getCompound(index);
            // Pre-alpha player carriers have no corresponding NPC entity in the world save.
            if (record.getBoolean("playerLike")) {
                continue;
            }
            try {
                if (!record.hasUUID("id")) {
                    throw new IllegalArgumentException("body.load.invalid_id");
                }
                UUID id = record.getUUID("id");
                if (restoredIds.contains(id)) {
                    throw new IllegalArgumentException("body.load.duplicate_id");
                }
                restoreOne(server, bodies, id, record);
                restoredIds.add(id);
            } catch (RuntimeException failure) {
                complete = false;
                LOGGER.warn("body.load.record_failed index=" + index, failure);
            }
        }
        return complete;
    }

    private static void restoreOne(MinecraftServer server, BodyRegistry bodies, UUID id, CompoundTag tag) {
        BodyKind kind = BodyKind.parse(tag.getString("kind")).orElseThrow();
        boolean online = !tag.contains("online") || tag.getBoolean("online");
        Entity entity = switch (kind) {
            case MARKER, CUSTOM -> find(server, id);
            case HUMAN -> online ? server.getPlayerList().getPlayer(id) : null;
        };
        // Early records stored only the shape. Learn their exact type when the original UUID loads.
        String carrier = tag.getString("carrier");
        if (BodyKind.parse(carrier).isPresent()) {
            carrier = "";
        }
        if (!BodyRegistry.matches(kind, carrier, entity)) {
            entity = null;
        }
        // Decode every custom item before publishing the body or touching its carrier.
        Container inventory = switch (kind) {
            case MARKER -> null;
            case HUMAN -> entity instanceof ServerPlayer player ? player.getInventory() : null;
            case CUSTOM -> readInventory(tag, carrier);
        };
        Map<EntitySlot, ItemStack> equipment = kind == BodyKind.CUSTOM ? readEquipment(tag) : Map.of();
        EntityAccess access = parseAccess(tag.getString("access"));
        var players = new LinkedHashSet<UUID>();
        ListTag trusted = optionalList(tag, "trusted", Tag.TAG_STRING);
        for (int index = 0; index < trusted.size(); index++) {
            players.add(UUID.fromString(trusted.getString(index)));
        }
        var appearance = tag.contains("appearance")
                ? AppearanceId.parse(tag.getString("appearance")).orElse(null)
                : null;
        String dimension = tag.contains("dimension")
                ? tag.getString("dimension")
                : (entity == null ? "" : entity.level().dimension().location().toString());
        Vec3 position = tag.contains("x")
                ? new Vec3(tag.getDouble("x"), tag.getDouble("y"), tag.getDouble("z"))
                : (entity == null ? Vec3.ZERO : entity.position());
        UUID owner = tag.contains("owner") ? tag.getUUID("owner") : null;
        int activeSlot = tag.contains("activeSlot") ? tag.getInt("activeSlot") : -1;
        if ((tag.contains("activeSlot") && !tag.contains("activeSlot", Tag.TAG_INT))
                || activeSlot < -1 || activeSlot >= Inventory.INVENTORY_SIZE) {
            throw new IllegalArgumentException("body.load.invalid_active_slot");
        }
        var state = new BodyRegistry.BodyState(id, kind, carrier, inventory, owner,
                tag.getString("ownerModule"), tag.getBoolean("operator"), entity, dimension, position);
        state.setShouldBeOnline(online);
        if (appearance != null) {
            state.bindAppearance(appearance);
        }
        bodies.restore(state, activeSlot);
        if (kind == BodyKind.CUSTOM) {
            equipment.forEach((slot, stack) -> bodies.setEquipment(id.toString(), slot, stack));
            bodies.applyEquipment(state);
        }
        bodies.restoreAccess(id, access, players);
    }

    // Older records may omit these fields. CompoundTag.getList would also accept a wrong type as empty.
    private static ListTag optionalList(CompoundTag tag, String key, int elementType) {
        Tag value = tag.get(key);
        if (value == null) {
            return new ListTag();
        }
        if (!(value instanceof ListTag list) || (!list.isEmpty() && list.getElementType() != elementType)) {
            throw new IllegalArgumentException("body.load.invalid_list " + key);
        }
        return list;
    }

    private static Container readInventory(CompoundTag tag, String carrier) {
        ListTag entries = optionalList(tag, "inventory", Tag.TAG_COMPOUND);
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
            CompoundTag entry = entries.getCompound(index);
            if (!(entry.get("slot") instanceof IntTag slot)
                    || slot.getAsInt() < 0 || slot.getAsInt() >= inventory.getContainerSize()
                    || !inventory.getItem(slot.getAsInt()).isEmpty()) {
                throw new IllegalArgumentException("body.load.invalid_inventory_slot");
            }
            ItemStack stack = decodeItem(entry);
            // SimpleContainer.setItem would silently clamp this stack.
            if (stack.getCount() > inventory.getMaxStackSize()) {
                throw new IllegalArgumentException("body.load.invalid_item_count");
            }
            inventory.setItem(slot.getAsInt(), stack);
        }
        return inventory;
    }

    private static Map<EntitySlot, ItemStack> readEquipment(CompoundTag tag) {
        ListTag entries = optionalList(tag, "equipment", Tag.TAG_COMPOUND);
        var equipment = new EnumMap<EntitySlot, ItemStack>(EntitySlot.class);
        for (int index = 0; index < entries.size(); index++) {
            CompoundTag entry = entries.getCompound(index);
            EntitySlot slot = EntitySlot.valueOf(entry.getString("slot"));
            if (equipment.putIfAbsent(slot, decodeItem(entry)) != null) {
                throw new IllegalArgumentException("body.load.duplicate_equipment_slot");
            }
        }
        return equipment;
    }

    /**
     * Reads one stack and refuses anything this era's reader would silently repair.
     *
     * <p>1.20.4 has no component-aware strict codec: {@link ItemStack#of} returns an empty stack for an unknown
     * item and reads {@code Count} as a signed byte, so a missing or malformed count would become a default or a
     * clamped stack. The three checks below are what makes a damaged entry fail its record instead: a known id, a
     * numeric count that survives the byte read, and a parsed stack whose count is exactly that number.</p>
     */
    private static ItemStack decodeItem(CompoundTag entry) {
        if (!(entry.get("item") instanceof CompoundTag item)) {
            throw new IllegalArgumentException("body.load.invalid_item");
        }
        if (!item.contains("id", Tag.TAG_STRING)) {
            throw new IllegalArgumentException("body.load.invalid_item_id");
        }
        ResourceLocation id = ResourceLocation.tryParse(item.getString("id"));
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("body.load.unknown_item");
        }
        if (!(item.get("Count") instanceof NumericTag count)) {
            throw new IllegalArgumentException("body.load.invalid_item_count");
        }
        ItemStack stack = ItemStack.of(item.copy());
        if (stack.isEmpty() || count.getAsDouble() != stack.getCount()
                || count.getAsDouble() < 1 || count.getAsDouble() > stack.getMaxStackSize()) {
            throw new IllegalArgumentException("body.load.invalid_item_count");
        }
        return stack;
    }

    static CompoundTag snapshot(MinecraftServer server, BodyRegistry bodies) {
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
                item.put("item", writtenStack(stack, Byte.MAX_VALUE));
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
                    item.put("item", writtenStack(stack, state.inventory().getMaxStackSize()));
                    inventory.add(item);
                }
            }
            tag.put("inventory", inventory);
        }
        root.put("bodies", saved);
        return root;
    }

    /**
     * Writes one stack into a fresh compound. Before 1.20.5 a stack is plain NBT with no component layer and no
     * version stamp, so the whole operation is "save into a new tag".
     */
    /** Refuse a snapshot that the legacy Count byte or the destination slot cannot restore. */
    private static CompoundTag writtenStack(ItemStack stack, int slotLimit) {
        int count = stack.getCount();
        if (count < 1 || count > Math.min(slotLimit, Byte.MAX_VALUE) || count > stack.getMaxStackSize()) {
            throw new IllegalArgumentException("body.save.invalid_item_count");
        }
        CompoundTag saved = new CompoundTag();
        stack.save(saved);
        return saved;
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
