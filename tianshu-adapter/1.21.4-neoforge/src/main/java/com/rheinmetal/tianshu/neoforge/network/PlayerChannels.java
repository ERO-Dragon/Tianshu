package com.rheinmetal.tianshu.neoforge.network;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Whether a player is a client anyone can send a packet to.
 *
 * <p>Not every {@link ServerPlayer} has someone on the other end. A body is a {@link FakePlayer}: it exists so the
 * server's own player rules apply to what it does, and it has no connection. NeoForge answers "does this listener have
 * this channel" by reading the connection's Netty channel, and a channel-less listener makes that answer throw rather
 * than say no — so a fact collector broadcasting on a block place died inside the event, and the placement that caused
 * it was reported as a failure of the placement.</p>
 *
 * <p>The question is asked here once, and the shape of the answer is "no client, nothing to send", which is what the
 * callers already meant by it.</p>
 */
public final class PlayerChannels {

    private PlayerChannels() {
    }

    /** True only when {@code player} has a real connection that announced {@code type}. */
    public static boolean canReceive(ServerPlayer player, CustomPacketPayload.Type<?> type) {
        if (player == null || player.connection == null) {
            return false;
        }
        if (player instanceof FakePlayer) {
            // A server-side actor: the listener exists, the channel behind it does not.
            return false;
        }
        return player.connection.hasChannel(type);
    }
}