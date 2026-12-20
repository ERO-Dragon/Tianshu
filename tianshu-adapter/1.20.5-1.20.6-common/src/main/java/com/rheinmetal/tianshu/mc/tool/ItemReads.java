package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.ArrayList;
import java.util.List;

/**
 * One stack read, for every caller that needs it.
 *
 * <p>Durability is reported as both the damage taken and what is left, because "damage 3 of 131" makes a caller do
 * arithmetic and "128 left" is the number the decision needs. Components are listed by id rather than interpreted: a
 * modded stack carries data this platform cannot understand, and naming it honestly is better than guessing at its
 * meaning; enchantments are the one family spelled out because "is the pickaxe enchanted" is a decision.</p>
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
                stack.has(DataComponents.CUSTOM_NAME) ? stack.getHoverName().getString() : "",
                enchantmentsOf(stack),
                componentsOf(stack),
                "read");
    }

    private static List<String> enchantmentsOf(ItemStack stack) {
        ItemEnchantments enchantments = stack.get(DataComponents.ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        // The key set holds registry holders here and getLevel takes the value, so the value is unwrapped.
        for (var enchantment : enchantments.keySet()) {
            ResourceLocation id = enchantment.unwrapKey().map(key -> key.location()).orElse(null);
            if (id != null) {
                ids.add(id + " " + enchantments.getLevel(enchantment.value()));
            }
        }
        return ids;
    }

    private static List<String> componentsOf(ItemStack stack) {
        List<String> ids = new ArrayList<>();
        for (DataComponentType<?> type : stack.getComponents().keySet()) {
            ResourceLocation id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (id != null) {
                ids.add(id.toString());
            }
        }
        return ids;
    }
}
