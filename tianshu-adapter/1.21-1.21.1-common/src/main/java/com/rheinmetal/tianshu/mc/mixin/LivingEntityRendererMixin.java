package com.rheinmetal.tianshu.mc.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.mc.host.AppearanceDrawHook;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets a content mod draw a body in place of the carrier's own renderer.
 *
 * <p>One hook covers every built-in carrier that is a living entity: the armour stand, the walker and the simulated
 * player all reach the screen through this method, so the appearance rule lives in one place instead of three
 * renderers.</p>
 *
 * <p>It only asks {@link AppearanceDrawHook}; whether to draw, and what happens when the drawing fails, is decided
 * there.</p>
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin<T extends LivingEntity> {

    @Inject(
            method = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void tianshu$drawBoundAppearance(T entity, float entityYaw, float partialTick, PoseStack poseStack,
                                             MultiBufferSource buffers, int packedLight, CallbackInfo callbackInfo) {
        if (AppearanceDrawHook.tryDraw(entity, partialTick, poseStack, buffers, packedLight)) {
            callbackInfo.cancel();
        }
    }
}