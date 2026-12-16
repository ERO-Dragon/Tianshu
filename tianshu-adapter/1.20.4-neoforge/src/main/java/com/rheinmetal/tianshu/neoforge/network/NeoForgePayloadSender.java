package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * NeoForge's half of appearance delivery.
 *
 * <p>Both questions are asked of the framework before sending: can this player's client take the packet at all, and
 * which players are tracking the entity. A vanilla client answers "no channel" and keeps its default look instead of
 * turning a routine broadcast into an exception inside the server tick.</p>
 */
public final class NeoForgePayloadSender implements PlayerPayloadSender {

    @Override
    public void send(ServerPlayer player, Packet payload) {
        NeoForgeChannel.sendToPlayer(player, payload);
    }

    @Override
    public void toTracking(Entity carrier, Packet payload) {
        var server = carrier.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            // Sent one player at a time so each can be asked whether its client accepts the packet at all; a vanilla
            // client on the same server must not turn a routine appearance push into an exception.
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                if (viewer.level() != carrier.level()) {
                    continue;
                }
                if (viewer.distanceToSqr(carrier) > 512.0D * 512.0D) {
                    continue;
                }
                NeoForgeChannel.sendToPlayer(viewer, payload);
            }
        });
    }
}
