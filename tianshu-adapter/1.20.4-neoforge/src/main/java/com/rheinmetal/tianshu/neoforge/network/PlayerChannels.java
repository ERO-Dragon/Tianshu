package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Synthetic players have no client to negotiate with. Query the registry only for live play connections. */
public final class PlayerChannels {

    private PlayerChannels() {
    }

    /** True only when {@code player} has a real connection that announced {@code packet}'s channel. */
    public static boolean canReceive(ServerPlayer player, Packet packet) {
        return packet != null && canReceive(player, packet.id());
    }

    /** True only when {@code player} has a real connection that announced the channel {@code payloadId}. */
    public static boolean canReceive(ServerPlayer player, ResourceLocation payloadId) {
        if (player == null || player instanceof FakePlayer || PlayerBodies.isBody(player) || payloadId == null) {
            return false;
        }
        var connection = player.connection;
        return connection != null && connection.isAcceptingMessages()
                && NetworkRegistry.getInstance().isConnected(connection, payloadId);
    }
}
