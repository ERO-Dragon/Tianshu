package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.network.Wire;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Fabric's half of appearance delivery: the same two questions, answered with Fabric's own channel API. */
public final class FabricPayloadSender implements PlayerPayloadSender {

    @Override
    public void send(ServerPlayer player, Packet packet) {
        var server = player.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            if (ServerPlayNetworking.canSend(player, packet.id())) {
                ServerPlayNetworking.send(player, packet.id(), Wire.buffer(packet));
            }
        });
    }

    @Override
    public void toTracking(Entity carrier, Packet packet) {
        var server = carrier.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            for (ServerPlayer viewer : PlayerLookup.tracking(carrier)) {
                if (ServerPlayNetworking.canSend(viewer, packet.id())) {
                    ServerPlayNetworking.send(viewer, packet.id(), Wire.buffer(packet));
                }
            }
        });
    }
}
