package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.event.PlayerFoodConsumption;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reports a finished meal on the server.
 *
 * <p>1.21.2 moved completed consumption out of {@code Player#eat} and into the item's {@link Consumable} component, so
 * that is where "the food was actually eaten" now happens — with the stack and its components still intact. The food
 * check keeps potions and other consumables out of a fact that is about food.</p>
 */
@Mixin(Consumable.class)
abstract class FoodConsumptionMixin {
    @Inject(method = "onConsume(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;"
            + "Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"))
    private void tianshu$onConsume(Level level, LivingEntity entity, ItemStack stack,
                                   CallbackInfoReturnable<ItemStack> callback) {
        if (entity instanceof ServerPlayer player && stack.has(DataComponents.FOOD)) {
            PlayerFoodConsumption.record(player, stack);
        }
    }
}