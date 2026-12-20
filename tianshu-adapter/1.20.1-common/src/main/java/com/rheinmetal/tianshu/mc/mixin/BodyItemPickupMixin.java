package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.api.entity.PickedItem;
import com.rheinmetal.tianshu.mc.body.BodyEvents;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/**
 * Creative mode can discard overflow. Only the actual inventory increase counts as a pickup.
 *
 * <p>A plain {@code @Redirect} rather than MixinExtras' {@code @WrapOperation}: the extras are bundled from NeoForge
 * 20.2 on, and this line's 1.20.1 toolchain has neither the annotation nor its runtime. Redirecting the one
 * {@link Inventory#add} call in {@code playerTouch} gives the same "call it, then look at what it did" shape; the
 * price is that a second mod redirecting the same call would conflict, which is what this era accepts.</p>
 */
@Mixin(ItemEntity.class)
abstract class BodyItemPickupMixin {
    @Redirect(method = "playerTouch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean tianshu$pickup(Inventory inventory, ItemStack stack) {
        if (!PlayerBodies.isBody(inventory.player)) return inventory.add(stack);
        var item = stack.getItem();
        int before = inventory.countItem(item);
        boolean accepted = inventory.add(stack);
        int picked = inventory.countItem(item) - before;
        // What entered the inventory is the whole test, not what the call answered: this era's Inventory#add returns
        // false for a stack it only partly took (62 diamonds plus a drop of 5 leaves 64 and three on the ground), so
        // asking the return value would report no pickup for the two that did arrive. The return value is still what
        // the caller acts on, so it is passed through untouched.
        if (picked > 0) {
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            BodyEvents.pickedUp(inventory.player, List.of(new PickedItem(id, picked)));
        }
        return accepted;
    }
}
