package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * Whether a player is a client anyone can send a packet to.
 *
 * <p>Not every {@link ServerPlayer} has someone on the other end. A body is a {@link FakePlayer}: it exists so the
 * server's own player rules apply to what it does, and it has no connection. Negotiation is per connection here, so the
 * honest question is "did this connection agree on this channel", which this era answers through its registry rather
 * than on the listener itself.</p>
 *
 * <p>The question is asked here once, and the shape of the answer is "no client, nothing to send", which is what the
 * callers already meant by it.</p>
 */
public final class PlayerChannels {

    private PlayerChannels() {
    }

    /** True only when {@code player} has a real connection that announced {@code packet}'s channel. */
    public static boolean canReceive(ServerPlayer player, Packet packet) {
        return packet != null && canReceive(player, packet.id());
    }

    /** True only when {@code player} has a real connection that announced the channel {@code payloadId}. */
    public static boolean canReceive(ServerPlayer player, ResourceLocation payloadId) {
        if (player == null || payloadId == null || player.connection == null) {
            return false;
        }
        if (player instanceof FakePlayer) {
            // A server-side actor: the listener exists, the channel behind it does not.
            return false;
        }
        try {
            return NetworkRegistry.getInstance().isConnected(player.connection, payloadId);
        } catch (RuntimeException noNegotiationState) {
            // Negotiation is stored on the Netty channel's payload-setup attribute, and a body plays through a
            // synthetic connection that has no channel at all: this line's query reads the attribute and throws
            // instead of answering. "This client cannot receive it" is the honest answer, and it is the one every
            // caller acts on — sending into such a connection would fail one layer later anyway.
            return false;
        }
    }
}
