package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.game.InventoryEntry;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.mc.body.McSlots;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns a container and a living entity into the snapshot the platform reports.
 *
 * <p>One implementation for both sides of the read: a player's inventory and a body's container have the same 36 slots in
 * the same order, and the worn items come from the entity in both cases — a body's equipment is mirrored onto its
 * carrier precisely so that a read does not need to know which kind it is looking at.</p>
 *
 * <p>The main hand is not one of the positions. It is the hotbar index the actor is holding, so it is passed in as a
 * pointer; reporting it as a position as well would be a second copy that can disagree.</p>
 */
final class InventorySnapshots {

    /** Hotbar slots come first in the vanilla container, then storage. */
    private static final int HOTBAR_SLOTS = 9;
    /** Carried slots stop here; what a body wears is named rather than numbered. */
    static final int MAIN_SLOTS = 36;

    /** What is worn or held off-hand, in a fixed order so the list reads the same every time. */
    private static final List<EntitySlot> WORN = List.of(
            EntitySlot.HEAD, EntitySlot.CHEST, EntitySlot.LEGS, EntitySlot.FEET, EntitySlot.OFF_HAND);

    private InventorySnapshots() {
    }

    static InventorySnapshot of(Container inventory, LivingEntity living, int activeSlot) {
        List<InventoryEntry> hotbar = new ArrayList<>();
        List<InventoryEntry> backpack = new ArrayList<>();
        int carried = Math.min(MAIN_SLOTS, inventory.getContainerSize());
        for (int slot = 0; slot < carried; slot++) {
            InventoryEntry entry = entry(inventory.getItem(slot), ItemSlot.of(slot));
            if (entry == null) {
                continue;
            }
            (slot < HOTBAR_SLOTS ? hotbar : backpack).add(entry);
        }
        List<InventoryEntry> equipment = new ArrayList<>();
        for (EntitySlot position : WORN) {
            InventoryEntry entry = entry(living.getItemBySlot(McSlots.of(position)), ItemSlot.of(position));
            if (entry != null) {
                equipment.add(entry);
            }
        }
        return new InventorySnapshot(activeSlot, hotbar, backpack, equipment);
    }

    /** One occupied slot, or null when nothing is there: an empty slot is not reported at all. */
    private static InventoryEntry entry(ItemStack stack, ItemSlot at) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) {
            return null;
        }
        return new InventoryEntry(at, id.toString(), stack.getCount());
    }
}
