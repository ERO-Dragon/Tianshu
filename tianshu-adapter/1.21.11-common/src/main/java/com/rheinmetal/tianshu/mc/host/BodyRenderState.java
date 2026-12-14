package com.rheinmetal.tianshu.mc.host;

import net.minecraft.world.entity.LivingEntity;

/** The carrier identity extracted with a living render state. The state can outlive the level. */
public interface BodyRenderState {
    void tianshu$extractBody(LivingEntity entity, float partialTick);

    LivingEntity tianshu$body();

    float tianshu$partialTick();
}
