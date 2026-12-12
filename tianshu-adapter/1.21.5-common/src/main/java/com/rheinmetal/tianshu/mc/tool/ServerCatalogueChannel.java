package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import net.minecraft.server.MinecraftServer;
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

    /**
     * Whether this player can be sent a catalogue right now.
     *
     * <p>The channel handshake only exists between two processes. An integrated server hosts the client in the same
     * process, so nothing performs that handshake with it and the announcement never arrives — while the peer is, in
     * fact, this mod's client and takes the packet fine. Treating it as reachable is not an exception to the rule, it
     * is the rule stated for the one topology that has no handshake: without it a single-player session never gets a
     * catalogue, and every server-side tool answers {@code UNSUPPORTED_SIDE} until the world is left.</p>
     */
    default boolean ready(ServerPlayer player) {
        if (announced(player)) {
            return true;
        }
        MinecraftServer server = player.level().getServer();
        return server != null && !server.isDedicatedServer();
    }

    /** Sends one catalogue. Implementations move the work to the server thread themselves. */
    void send(ServerPlayer player, List<ToolCatalogEntry> tools);
}
