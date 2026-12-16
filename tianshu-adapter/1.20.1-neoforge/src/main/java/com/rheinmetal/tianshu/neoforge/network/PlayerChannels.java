package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;

/** Forge 47 negotiates one optional channel for the whole set of messages. */
public final class PlayerChannels {

    private PlayerChannels() {
    }

    static boolean connected(Connection connection) {
        return connection != null && connection.isConnected() && TianshuNetwork.channel().isRemotePresent(connection);
    }

    /** Tracking can start during respawn, just before vanilla updates the player list. */
    static boolean announced(ServerPlayer player) {
        return player != null && !(player instanceof FakePlayer) && !PlayerBodies.isBody(player)
                && player.connection != null && connected(player.connection.connection);
    }

    /** A queued send must still belong to the live player on this connection. */
    public static boolean canReceive(ServerPlayer player) {
        return announced(player) && player.connection.getPlayer() == player
                && player.server.getPlayerList().getPlayer(player.getUUID()) == player;
    }
}
