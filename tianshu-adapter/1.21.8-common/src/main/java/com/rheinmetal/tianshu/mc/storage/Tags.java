package com.rheinmetal.tianshu.mc.storage;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.Optional;
import java.util.UUID;

/**
 * Typed reads and writes for the tags this adapter owns.
 *
 * <p>1.21.5 turned every {@link CompoundTag} getter into an {@code Optional} and removed {@code putUUID}/
 * {@code getUUID}. Writing the defaults out once keeps the readers readable, and gives the next line a single file
 * to swap: 1.21.6 replaces this implementation with {@code ValueInput}/{@code ValueOutput} without touching a
 * single call site.</p>
 *
 * <p>UUIDs are stored as text here. The older lines wrote them with {@code putUUID} (an {@code int[4]}); a record
 * written by those lines is still read correctly, so a world does not have to be reset when the adapter moves.</p>
 */
public final class Tags {

    private Tags() {
    }

    /** The text under {@code key}, or the empty string when it is absent or not text. */
    public static String string(CompoundTag tag, String key) {
        return tag.getStringOr(key, "");
    }

    /** The number under {@code key}, or zero when it is absent or not a number. */
    public static int integer(CompoundTag tag, String key) {
        return tag.getIntOr(key, 0);
    }

    /** The number under {@code key}, or zero when it is absent or not a number. */
    public static double decimal(CompoundTag tag, String key) {
        return tag.getDoubleOr(key, 0.0D);
    }

    /** The flag under {@code key}, or false when it is absent or not a flag. */
    public static boolean flag(CompoundTag tag, String key) {
        return tag.getBooleanOr(key, false);
    }

    /** The nested tag under {@code key}; an absent or mistyped entry reads as an empty tag. */
    public static CompoundTag compound(CompoundTag tag, String key) {
        return tag.getCompoundOrEmpty(key);
    }

    /**
     * The list under {@code key}, or an empty list when the entry is absent or holds a different element type.
     *
     * <p>The element type is checked here rather than thrown from the read: a record whose shape changed should be
     * skipped, not take the whole load down.</p>
     */
    public static ListTag list(CompoundTag tag, String key, int elementType) {
        if (!(tag.get(key) instanceof ListTag list)) {
            return new ListTag();
        }
        // The element type is only readable through the first element (the raw-type accessor is package private),
        // which is enough: a NBT list is homogeneous by definition, so one element says what the whole list holds.
        if (!list.isEmpty() && list.get(0).getId() != elementType) {
            return new ListTag();
        }
        return list;
    }

    /** The text of one list element, or the empty string when it is not text. */
    public static String string(ListTag list, int index) {
        return list.getStringOr(index, "");
    }

    /** The number of one list element, or zero when it is not a number. */
    public static int integer(ListTag list, int index) {
        return list.getIntOr(index, 0);
    }

    /** The nested tag of one list element; a non-compound element reads as an empty tag. */
    public static CompoundTag compound(ListTag list, int index) {
        return list.getCompoundOrEmpty(index);
    }

    /** Stores a UUID as text. */
    public static void putUuid(CompoundTag tag, String key, UUID id) {
        tag.putString(key, id.toString());
    }

    /**
     * The UUID under {@code key}, in either of the two shapes this project has written.
     *
     * <p>Text is the current shape; an {@code int[4]} is what {@code putUUID} produced before 1.21.5 removed it.
     * A record with neither, or with text that is not a UUID, reads as empty.</p>
     */
    public static Optional<UUID> uuid(CompoundTag tag, String key) {
        String text = tag.getStringOr(key, "");
        if (!text.isBlank()) {
            try {
                return Optional.of(UUID.fromString(text));
            } catch (IllegalArgumentException notAUuid) {
                return Optional.empty();
            }
        }
        return tag.getIntArray(key).flatMap(Tags::uuidFromInts);
    }

    private static Optional<UUID> uuidFromInts(int[] parts) {
        if (parts.length != 4) {
            return Optional.empty();
        }
        return Optional.of(new UUID(
                ((long) parts[0] << 32) | (parts[1] & 0xFFFFFFFFL),
                ((long) parts[2] << 32) | (parts[3] & 0xFFFFFFFFL)));
    }

    /** Whether the tag holds an entry under {@code key} of the given type. */
    public static boolean has(CompoundTag tag, String key, int type) {
        Tag value = tag.get(key);
        return value != null && value.getId() == type;
    }
}