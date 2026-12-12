package com.rheinmetal.tianshu.mc.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.mc.host.AppearanceDrawHook;
import com.rheinmetal.tianshu.mc.host.EntityRenderStateAccess;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets a content mod draw a body in place of the carrier's own renderer.
 *
 * <p>One hook covers every built-in carrier that is a living entity: a declared body and the simulated player all reach
 * the screen through this method, so the appearance rule lives in one place instead of three renderers.</p>
 *
 * <p>1.21.2 gave drawing a state instead of an entity, so the pair is remembered while the state is extracted (see
 * {@link EntityRenderStateMixin}) and read back here. It only asks {@link AppearanceDrawHook}; whether to draw, and what
 * happens when the drawing fails, is decided there.</p>
 */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void tianshu$rememberEntity(Entity entity, EntityRenderState state, float partialTick,
                                        CallbackInfo callbackInfo) {
        if (state instanceof EntityRenderStateAccess access) {
            access.tianshu$remember(entity, partialTick);
        }
    }

    @Inject(
            method = "render(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/"
                    + "PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void tianshu$drawBoundAppearance(EntityRenderState state, PoseStack poseStack, MultiBufferSource buffers,
                                             int packedLight, CallbackInfo callbackInfo) {
        if (!(state instanceof LivingEntityRenderState) || !(state instanceof EntityRenderStateAccess access)) {
            return;
        }
        if (access.tianshu$entity() instanceof LivingEntity entity
                && AppearanceDrawHook.tryDraw(entity, access.tianshu$partialTick(), poseStack, buffers, packedLight)) {
            callbackInfo.cancel();
        }
    }
}