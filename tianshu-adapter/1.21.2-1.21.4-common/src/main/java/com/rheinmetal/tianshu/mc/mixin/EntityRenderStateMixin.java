package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.host.EntityRenderStateAccess;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Carries the entity and its partial tick from extraction to drawing.
 *
 * <p>1.21.2 split rendering in two: a renderer extracts a state once, and draws from that state. The state is the only
 * thing the draw call receives, and it deliberately holds numbers rather than entities — which is fine for vanilla and a
 * problem for a hook that decides per entity whether a content mod draws instead. This adds the pair back to the state
 * for the tick it lives, so the decision can still be made at draw time.</p>
 */
@Mixin(EntityRenderState.class)
public abstract class EntityRenderStateMixin implements EntityRenderStateAccess {

    @Unique
    private Entity tianshu$entity;

    @Unique
    private float tianshu$partialTick;

    @Override
    public void tianshu$remember(Entity entity, float partialTick) {
        this.tianshu$entity = entity;
        this.tianshu$partialTick = partialTick;
    }

    @Override
    public Entity tianshu$entity() {
        return tianshu$entity;
    }

    @Override
    public float tianshu$partialTick() {
        return tianshu$partialTick;
    }
}