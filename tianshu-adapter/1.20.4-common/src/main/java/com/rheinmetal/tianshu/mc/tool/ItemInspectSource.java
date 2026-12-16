package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The stack read before 1.20.5: durability, raw stack data and the name of one inventory slot.
 *
 * <p>Durability is reported as both the damage taken and what is left, because "damage 3 of 131" makes a caller do
 * arithmetic and "128 left" is the number the decision needs.</p>
 *
 * <p>This era has no data components yet: a stack carries a flat NBT compound instead. {@code components} therefore
 * lists the compound's top-level keys, sorted, which is the same kind of honest, uninterpreted answer the component
 * listing gives on newer versions — a modded stack brings data this platform cannot understand, and naming it is better
 * than guessing at its meaning. Enchantments are the one family spelled out, because "is the pickaxe enchanted" is a
 * decision.</p>
 */
public final class ItemInspectSource implements ItemInspectPort {

    private final MinecraftServer server;

    public ItemInspectSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<ItemInspectResult> inspect(ActorRef actor, ItemInspectRequest request) {
        return CompletableFuture.supplyAsync(() -> inspectNow(actor, request), server);
    }

    private ItemInspectResult inspectNow(ActorRef actor, ItemInspectRequest request) {
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return ItemInspectResult.failure(request.slot(), actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        Container inventory = holder.inventory();
        if (inventory == null) {
            return ItemInspectResult.failure(request.slot(), "that agent body has no inventory");
        }
        if (request.slot() < 0 || request.slot() >= inventory.getContainerSize()) {
            return ItemInspectResult.failure(request.slot(), "that slot does not exist");
        }
        ItemStack stack = inventory.getItem(request.slot());
        if (stack.isEmpty()) {
            return ItemInspectResult.failure(request.slot(), "the slot is empty");
        }
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        boolean damageable = stack.isDamageableItem();
        int damage = stack.getDamageValue();
        int maxDamage = stack.getMaxDamage();
        return new ItemInspectResult(
                request.slot(),
                itemId == null ? "" : itemId.toString(),
                stack.getCount(),
                stack.getMaxStackSize(),
                damageable,
                damage,
                maxDamage,
                damageable ? Math.max(0, maxDamage - damage) : 0,
                stack.hasCustomHoverName() ? stack.getHoverName().getString() : "",
                enchantmentsOf(stack),
                dataKeysOf(stack),
                "read");
    }

    private static List<String> enchantmentsOf(ItemStack stack) {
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

    private static List<String> dataKeysOf(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.isEmpty()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>(tag.getAllKeys());
        keys.sort(String::compareTo);
        return List.copyOf(keys);
    }
}
