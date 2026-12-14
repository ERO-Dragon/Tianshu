package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import io.netty.channel.local.LocalAddress;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/**
 * How a loader puts one catalogue into one player's client.
 *
 * <p>Split from the session on purpose: <em>when</em> a catalogue can be sent is the same question on every loader,
 * while <em>how</em> is one line per loader. The session owns the first half so a loader cannot answer it differently
 * — the two used to: one listened for channels announced after JOIN, the other only checked at JOIN and silently never
 * sent anything to a client whose channel arrived a tick later.</p>
 */
public interface ServerCatalogueChannel {

    /**
     * The loader's own answer to "has this peer announced the catalogue channel", i.e. the play-channel handshake.
     *
     * <p>Loaders differ in how they expose it; none of them may decide on its own that a peer which announced nothing
     * is unreachable, because {@link #ready(ServerPlayer)} is where that question is settled.</p>
     */
    boolean announced(ServerPlayer player);

    /** Human bodies enter the player list but can never negotiate a channel. */
    static boolean hasClient(ServerPlayer player) {
        return player != null && player.connection != null && !PlayerBodies.isBody(player);
    }

    /** Only the in-process client can skip negotiation. LAN guests still use a network connection. */
    default boolean ready(ServerPlayer player) {
        return hasClient(player) && (player.connection.getRemoteAddress() instanceof LocalAddress || announced(player));
    }

    /** The session resolves the current player and checks readiness on the server thread before sending. */
    void send(ServerPlayer player, List<ToolCatalogEntry> tools);
}
