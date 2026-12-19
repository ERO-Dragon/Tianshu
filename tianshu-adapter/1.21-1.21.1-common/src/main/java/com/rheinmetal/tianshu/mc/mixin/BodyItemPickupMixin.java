package com.rheinmetal.tianshu.mc.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.rheinmetal.tianshu.api.entity.PickedItem;
import com.rheinmetal.tianshu.mc.body.BodyEvents;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/** Creative mode can discard overflow. Only the actual inventory increase counts as a pickup. */
@Mixin(ItemEntity.class)
abstract class BodyItemPickupMixin {
    @WrapOperation(method = "playerTouch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean tianshu$pickup(Inventory inventory, ItemStack stack, Operation<Boolean> add) {
        if (!PlayerBodies.isBody(inventory.player)) return add.call(inventory, stack);
        var item = stack.getItem();
        int before = inventory.countItem(item);
        boolean accepted = add.call(inventory, stack);
        int picked = inventory.countItem(item) - before;
        if (accepted && picked > 0) {
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            BodyEvents.pickedUp(inventory.player, List.of(new PickedItem(id, picked)));
        }
        return accepted;
    }
}
