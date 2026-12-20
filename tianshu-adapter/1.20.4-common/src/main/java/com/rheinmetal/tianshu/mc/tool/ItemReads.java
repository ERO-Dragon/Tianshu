package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One stack read, for every caller that needs it.
 *
 * <p>Durability is reported as both the damage taken and what is left, because "damage 3 of 131" makes a caller do
 * arithmetic and "128 left" is the number the decision needs; enchantments are the one family worth spelling out,
 * because "is the pickaxe enchanted" is a decision rather than a curiosity.</p>
 *
 * <p>1.20.4 has no data components — they arrived in 1.20.5 — so the component list stays empty instead of being filled
 * with the stack's NBT keys: a key named {@code Damage} is not a component id, and putting it where a caller expects one
 * would answer a different question than the one asked.</p>
 *
 * <p>Split out of the single-item tool so the same numbers can appear in an action report: a tool that wore down during
 * a swing is the fact the next decision needs, and it should not have to come from a second call.</p>
 */
public final class ItemReads {

    private ItemReads() {
    }

    /** The stack as the platform describes it. Callers check {@link ItemStack#isEmpty()} first. */
    public static ItemInspectResult of(ItemStack stack, ItemSlot at) {
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        boolean damageable = stack.isDamageableItem();
        int damage = stack.getDamageValue();
        int maxDamage = stack.getMaxDamage();
        return new ItemInspectResult(
                at,
                itemId == null ? "" : itemId.toString(),
                stack.getCount(),
                stack.getMaxStackSize(),
                damageable,
                damage,
                maxDamage,
                damageable ? Math.max(0, maxDamage - damage) : 0,
                stack.hasCustomHoverName() ? stack.getHoverName().getString() : "",
                enchantmentsOf(stack),
                // No data components on this line; see the class comment for why NBT keys are not reported instead.
                List.of(),
                "read");
    }

    private static List<String> enchantmentsOf(ItemStack stack) {
        // 1.20.4 keeps the enchantment list in the stack's NBT, so it is read through the helper that understands that
        // layout rather than from a component that does not exist yet. This also picks up enchantments a book carries,
        // which is what a caller comparing two stacks needs.
        Map<Enchantment, Integer> enchantments = EnchantmentHelper.getEnchantments(stack);
        if (enchantments.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>(enchantments.size());
        for (Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
            ResourceLocation id = BuiltInRegistries.ENCHANTMENT.getKey(entry.getKey());
            if (id != null) {
                ids.add(id + " " + entry.getValue());
            }
        }
        // Sorted so two reads of the same stack answer in the same order, whatever the compound's hash order is.
        ids.sort(String::compareTo);
        return List.copyOf(ids);
    }
}
