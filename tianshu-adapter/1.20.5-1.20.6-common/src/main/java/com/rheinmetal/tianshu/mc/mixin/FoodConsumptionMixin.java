package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.event.PlayerFoodConsumption;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Food consumption at the moment this generation applies it.
 *
 * <p>1.20.6 finishes a used item in {@code ItemStack.finishUsingItem}: the stack and its components still exist
 * there, which is what the fact needs. The 1.21 lines have {@code Player.eat} for the same moment; this generation
 * has no such method, so the stack is the hook. The food component is what tells a meal from a potion, since drinks
 * travel through the same call.</p>
 */
@Mixin(ItemStack.class)
abstract class FoodConsumptionMixin {
    @Inject(method = "finishUsingItem", at = @At("HEAD"))
    private void tianshu$onFinishUsing(Level level, LivingEntity entity, CallbackInfoReturnable<ItemStack> callback) {
        ItemStack self = (ItemStack) (Object) this;
        if (entity instanceof ServerPlayer player && self.has(DataComponents.FOOD)) {
            PlayerFoodConsumption.record(player, self);
        }
    }
}