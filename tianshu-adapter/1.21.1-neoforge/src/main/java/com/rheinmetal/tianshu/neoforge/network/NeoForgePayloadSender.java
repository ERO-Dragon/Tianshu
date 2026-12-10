package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * NeoForge's half of appearance delivery.
 *
 * <p>Both questions are asked of the framework before sending: can this player's client take the payload at all, and
 * which players are tracking the entity. A vanilla client answers "no channel" and keeps its default look instead of
 * turning a routine broadcast into an exception inside the server tick.</p>
 */
public final class NeoForgePayloadSender implements PlayerPayloadSender {

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        var server = player.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            if (PlayerChannels.canReceive(player, payload.type())) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        });
    }

    @Override
    public void toTracking(Entity carrier, CustomPacketPayload payload) {
        var server = carrier.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> PacketDistributor.sendToPlayersTrackingEntity(carrier, payload));
    }
}