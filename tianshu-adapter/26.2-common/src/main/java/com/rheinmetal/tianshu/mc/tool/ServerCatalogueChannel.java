package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import io.netty.channel.local.LocalAddress;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** Catalogue transport and channel negotiation for one loader. */
public interface ServerCatalogueChannel {

    /** Whether the peer announced the catalogue channel. */
    boolean announced(ServerPlayer player);

    /** Human bodies enter the player list but can never negotiate a channel. */
    static boolean hasClient(ServerPlayer player) {
        return player != null && player.connection != null && !PlayerBodies.isBody(player)
                && player.connection.isAcceptingMessages();
    }

    /** Only the in-process client can skip negotiation. LAN guests still use a network connection. */
    default boolean ready(ServerPlayer player) {
        return hasClient(player) && (player.connection.getRemoteAddress() instanceof LocalAddress || announced(player));
    }

    /** The session resolves the current player and checks readiness on the server thread before sending. */
    void send(ServerPlayer player, List<ToolCatalogEntry> tools);
}
