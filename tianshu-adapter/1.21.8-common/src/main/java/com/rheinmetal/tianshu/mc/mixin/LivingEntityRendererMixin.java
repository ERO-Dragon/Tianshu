package com.rheinmetal.tianshu.mc.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.mc.host.AppearanceDrawHook;
import com.rheinmetal.tianshu.mc.host.BodyRenderState;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Intercept before the carrier model and its layers draw. EntityRenderer.render runs after them. */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;"
            + "Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V", at = @At("TAIL"))
    private void tianshu$extractBody(LivingEntity entity, LivingEntityRenderState state, float partialTick,
                                     CallbackInfo callback) {
        ((BodyRenderState) state).tianshu$extractBody(entity, partialTick);
    }

    @Inject(method = "render(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true)
    private void tianshu$drawAppearance(LivingEntityRenderState state, PoseStack poseStack, MultiBufferSource buffers,
                                        int packedLight, CallbackInfo callback) {
        BodyRenderState access = (BodyRenderState) state;
        LivingEntity body = access.tianshu$body();
        if (body != null && AppearanceDrawHook.tryDraw(body, access.tianshu$partialTick(), poseStack, buffers, packedLight)) {
            callback.cancel();
        }
    }
}
