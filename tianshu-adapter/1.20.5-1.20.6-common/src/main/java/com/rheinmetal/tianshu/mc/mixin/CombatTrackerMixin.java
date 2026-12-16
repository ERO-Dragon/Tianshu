package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.event.PlayerFacts;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.CombatTracker;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CombatTracker.class)
abstract class CombatTrackerMixin {
    @Shadow @Final private LivingEntity mob;

    // Both loaders reach the tracker after cancellation, blocking, armor and absorption have been applied.
    @Inject(method = "recordDamage", at = @At("TAIL"))
    private void tianshu$onDamage(DamageSource source, float amount, CallbackInfo callback) {
        if (mob instanceof ServerPlayer player && amount > 0.0F) {
            PlayerFacts.damaged(player, source, amount);
        }
    }
}
