package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The two ways this loader can put a shared packet on the wire.
 *
 * <p>Every send site wants the same three things: the payload wrapper, the server-thread hop NeoForge requires before
 * touching a player's connection, and the "does this client accept the channel" question answered before the send.
 * Keeping that in one place is what stops one call site from forgetting the third and throwing inside a server tick.</p>
 */
public final class NeoForgeChannel {

    private NeoForgeChannel() {
    }

    /** To one player, on the server thread, and only when that client announced the channel. */
    public static void sendToPlayer(ServerPlayer player, Packet packet) {
        if (player == null || packet == null) {
            return;
        }
        var server = player.level().getServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            if (PlayerChannels.canReceive(player, packet)) {
                PacketDistributor.PLAYER.with(player).send(new TianshuPayload(packet));
            }
        });
    }

    /** To the server this client is connected to; callers are already on the client thread. */
    public static void sendToServer(Packet packet) {
        if (packet == null) {
            return;
        }
        PacketDistributor.SERVER.noArg().send(new TianshuPayload(packet));
    }
}
