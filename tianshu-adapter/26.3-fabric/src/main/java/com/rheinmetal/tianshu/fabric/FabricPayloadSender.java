package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Fabric's half of appearance delivery: the same two questions, answered with Fabric's own APIs. */
public final class FabricPayloadSender implements PlayerPayloadSender {

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        var server = player.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            if (ServerPlayNetworking.canSend(player, payload.type())) {
                ServerPlayNetworking.send(player, payload);
            }
        });
    }

    @Override
    public void toTracking(Entity carrier, CustomPacketPayload payload) {
        var server = carrier.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            for (ServerPlayer viewer : PlayerLookup.tracking(carrier)) {
                if (ServerPlayNetworking.canSend(viewer, payload.type())) {
                    ServerPlayNetworking.send(viewer, payload);
                }
            }
        });
    }
}