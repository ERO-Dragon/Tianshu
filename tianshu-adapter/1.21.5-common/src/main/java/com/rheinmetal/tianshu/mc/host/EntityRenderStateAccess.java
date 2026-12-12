package com.rheinmetal.tianshu.mc.host;

import net.minecraft.world.entity.Entity;

/**
 * What a render state remembers about the entity it was extracted from.
 *
 * <p>Only what a draw-time decision needs: the entity itself and the partial tick the state was built for. Vanilla keeps
 * neither, because vanilla never renders "someone else" in place of an entity.</p>
 *
 * <p>It lives here rather than beside the mixins: a mixin config owns its package, and a class in that package cannot be
 * referenced directly at runtime — only mixed into a target. This is a plain contract that the injected state implements
 * and the render hook reads.</p>
 */
public interface EntityRenderStateAccess {

    void tianshu$remember(Entity entity, float partialTick);

    Entity tianshu$entity();

    float tianshu$partialTick();
}