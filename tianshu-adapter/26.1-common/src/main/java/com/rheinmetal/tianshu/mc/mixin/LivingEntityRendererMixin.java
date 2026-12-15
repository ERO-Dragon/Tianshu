package com.rheinmetal.tianshu.mc.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.mc.host.AppearanceDrawHook;
import com.rheinmetal.tianshu.mc.host.BodyRenderState;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercept before the carrier model and its layers submit. The name tag is submitted further down the same call, so
 * cancelling here drops it exactly as cancelling the pre-21.10 {@code render} did.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;"
            + "Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V", at = @At("TAIL"))
    private void tianshu$extractBody(LivingEntity entity, LivingEntityRenderState state, float partialTick,
                                     CallbackInfo callback) {
        ((BodyRenderState) state).tianshu$extractBody(entity, partialTick);
    }

    /**
     * 1.21.10 renamed the entity drawing pass from {@code render} to {@code submit} and replaced the immediate-mode
     * {@code MultiBufferSource} with a {@code SubmitNodeCollector}: a renderer now describes what to draw and the frame
     * draws it later. The hook keeps its shape — ask the declared appearance first, hand it the frame, and cancel the
     * carrier's own drawing when it answered.
     */
    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;"
            + "Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At("HEAD"), cancellable = true)
    private void tianshu$drawAppearance(LivingEntityRenderState state, PoseStack poseStack,
                                        SubmitNodeCollector collector, CameraRenderState cameraState,
                                        CallbackInfo callback) {
        BodyRenderState access = (BodyRenderState) state;
        LivingEntity body = access.tianshu$body();
        // The light the old {@code render} took as a parameter now lives on the state; it is the same packed value.
        if (body != null && AppearanceDrawHook.tryDraw(body, access.tianshu$partialTick(), poseStack, collector,
                state.lightCoords)) {
            callback.cancel();
        }
    }
}
