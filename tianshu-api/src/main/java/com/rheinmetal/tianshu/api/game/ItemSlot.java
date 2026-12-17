package com.rheinmetal.tianshu.api.game;

import com.rheinmetal.tianshu.api.entity.EntitySlot;

import java.util.Objects;

/**
 * Where one item is: a container index, or a named equipment position.
 *
 * <p>Two places exist because two storages exist. The carried slots are a container and are addressed by index; what a
 * body wears or holds in its off hand is not in that container at all, so it is addressed by name. Pretending there is
 * one index space is how "the chestplate" turns into "slot 38" and a caller has to know the game's internal layout to
 * read an answer.</p>
 *
 * <p>Exactly one half is set, and the wire form says which: {@code {"index":3}} or {@code {"equip":"chest"}}. Naming an
 * equipment position this platform does not have is refused while the call is being built, not answered as "no such
 * slot" — a misspelled position is a malformed request, not an empty slot.</p>
 */
public record ItemSlot(Integer index, String equip) {

    /** The name a caller uses for "not carried": the position {@link EntitySlot} names. */
    public ItemSlot {
        if (index == null && (equip == null || equip.isBlank())) {
            throw new IllegalArgumentException("an item slot needs an index or an equipment position");
        }
        if (index != null && equip != null && !equip.isBlank()) {
            throw new IllegalArgumentException("an item slot is an index or an equipment position, not both");
        }
        if (index != null && index < 0) {
            throw new IllegalArgumentException("a container index cannot be negative: " + index);
        }
        if (equip != null) {
            EntitySlot named = EntitySlot.fromWireName(equip);
            if (named == null) {
                throw new IllegalArgumentException("unknown equipment position: " + equip
                        + " (expected " + EntitySlot.wireNameList() + ")");
            }
            equip = named.wireName();
        } else {
            equip = null;
        }
    }

    public static ItemSlot of(int index) {
        return new ItemSlot(index, null);
    }

    public static ItemSlot of(EntitySlot slot) {
        return new ItemSlot(null, Objects.requireNonNull(slot, "slot").wireName());
    }

    /**
     * The same, from the two arguments a tool receives: a container index or an equipment position, exactly one.
     *
     * @throws IllegalArgumentException when neither or both are given, which the tool reports as bad arguments
     */
    public static ItemSlot of(Integer index, String equip) {
        boolean hasEquip = equip != null && !equip.isBlank();
        if (index != null && hasEquip) {
            throw new IllegalArgumentException("give a container slot or an equipment position, not both");
        }
        if (index == null && !hasEquip) {
            throw new IllegalArgumentException("give a container slot or an equipment position: "
                    + EntitySlot.wireNameList() + " are the positions");
        }
        return hasEquip ? new ItemSlot(null, equip) : new ItemSlot(index, null);
    }

    /** True when this names an equipment position rather than a carried slot. */
    public boolean equipped() {
        return equip != null;
    }

    /** The position as the platform's enum, or empty when this addresses a container slot. */
    public java.util.Optional<EntitySlot> position() {
        return java.util.Optional.ofNullable(equip).map(EntitySlot::fromWireName);
    }

    /** One sentence for an error message that has to say where the caller was looking. */
    public String describe() {
        return equip != null ? "the " + equip + " position" : "slot " + index;
    }
}
