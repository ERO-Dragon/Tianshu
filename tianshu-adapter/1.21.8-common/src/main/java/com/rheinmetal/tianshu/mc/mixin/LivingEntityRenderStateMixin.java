package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.body.WalkerBody;
import com.rheinmetal.tianshu.mc.host.BodyRenderState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.UUID;

@Mixin(LivingEntityRenderState.class)
public abstract class LivingEntityRenderStateMixin implements BodyRenderState {
    @Unique private int tianshu$bodyId;
    @Unique private UUID tianshu$bodyUuid;
    @Unique private float tianshu$partialTick;

    @Override
    public void tianshu$extractBody(LivingEntity entity, float partialTick) {
        if (entity instanceof WalkerBody || entity instanceof Player player
                && PlayerBodies.isAgentName(player.getGameProfile().getName())) {
            tianshu$bodyId = entity.getId();
            tianshu$bodyUuid = entity.getUUID();
            tianshu$partialTick = partialTick;
        } else {
            tianshu$bodyUuid = null;
        }
    }

    @Override
    public LivingEntity tianshu$body() {
        if (tianshu$bodyUuid == null) {
            return null;
        }
        var level = Minecraft.getInstance().level;
        if (level != null && level.getEntity(tianshu$bodyId) instanceof LivingEntity body
                && tianshu$bodyUuid.equals(body.getUUID())) {
            return body;
        }
        return null;
    }

    @Override
    public float tianshu$partialTick() {
        return tianshu$partialTick;
    }
}
