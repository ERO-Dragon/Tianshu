package com.rheinmetal.tianshu.mc.mixin;

import net.minecraft.world.entity.Entity;

/**
 * What a render state remembers about the entity it was extracted from.
 *
 * <p>Only what a draw-time decision needs: the entity itself and the partial tick the state was built for. Vanilla
 * keeps neither, because vanilla never renders "someone else" in place of an entity.</p>
 */
public interface EntityRenderStateAccess {

    void tianshu$remember(Entity entity, float partialTick);

    Entity tianshu$entity();

    float tianshu$partialTick();
}