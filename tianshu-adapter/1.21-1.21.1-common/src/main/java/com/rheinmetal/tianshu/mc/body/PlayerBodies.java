package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;

import java.util.UUID;

/**
 * The durable player behind a {@code player} body.
 *
 * <p>Different from {@link ActionPlayerFactory} in what the player <em>is</em>: that one is a call context built for one
 * vanilla API and thrown away, while this one is an identity — it joins the player list, owns a {@code playerdata}
 * file, can be driven for minutes and survives a restart. Both exist because a body needs a player for two unrelated
 * reasons: to call an API that insists on one, and to actually be someone.</p>
 *
 * <p>Nobody is behind the socket: the connection drops every packet instead of buffering them for a client that will
 * never arrive. Everything the player does is driven server-side.</p>
 */
public final class PlayerBodies {

    private PlayerBodies() {
    }

    /**
     * The profile a body id always maps to.
     *
     * <p>Derived rather than stored: the same body id yields the same login name in every session, so no second record
     * has to be kept in step with the first, and two bodies cannot collide.</p>
     */
    static GameProfile profile(UUID bodyId) {
        return new GameProfile(bodyId, name(bodyId));
    }

    /**
     * A name vanilla accepts — {@code [a-zA-Z0-9_]{3,16}} — with the id's own bytes in it so it is unique per body.
     */
    static String name(UUID bodyId) {
        return "t_" + bodyId.toString().replace("-", "").substring(0, 12);
    }

    private static final java.util.regex.Pattern AGENT_NAME =
            java.util.regex.Pattern.compile("t_[0-9a-f]{12}");

    /**
     * Whether a login name is one a body could carry.
     *
     * <p>The client sees a player join and has to decide, before any server round trip, whether it is a body whose look
     * the platform might be asked about. The name is derived from the body id, so it answers that locally — and it is
     * the same rule on both sides instead of two lists to keep in step.</p>
     */
    public static boolean isAgentName(String name) {
        return name != null && AGENT_NAME.matcher(name).matches();
    }

    /** A player that has not joined yet, so the caller can position it before the server announces it. */
    static ServerPlayer create(MinecraftServer server, ServerLevel level, GameProfile profile) {
        return new ServerPlayer(server, level, profile, ClientInformation.createDefault());
    }

    /**
     * Adds the player to the server: the player list owns the entity from here, which also means the level already has
     * it — adding the entity a second time would duplicate it.
     */
    static void join(MinecraftServer server, ServerPlayer player) {
        // Vanilla logs a real player out when a second player joins under the same name. A body must never take a
        // live player's session away, so a taken name is a refusal, not a kick.
        String name = player.getGameProfile().getName();
        if (server.getPlayerList().getPlayerByName(name) != null) {
            throw com.rheinmetal.tianshu.api.entity.BodyFailure.SPAWN_FAILED
                    .exception("profile name already in use: " + name);
        }
        server.getPlayerList().placeNewPlayer(new SilentConnection(), player,
                new CommonListenerCookie(player.getGameProfile(), 0, ClientInformation.createDefault(), false));
    }

    /** Removes a body the way a logout does: the player leaves the list and writes its save, instead of being lifted out. */
    static void release(PlayerList players, UUID id) {
        if (!(players.getPlayer(id) instanceof ServerPlayer player)) {
            return;
        }
        player.connection.disconnect(Component.empty());
        if (players.getPlayer(id) == player) {
            throw new IllegalStateException("body player still registered after disconnect: " + id);
        }
    }

    /**
     * Brings a body's player back where it stopped.
     *
     * <p>A player body is not held by a chunk — it leaves the world whenever it leaves the player list, whether that was
     * a kick, an operator removing it or a restart. One path puts it back, so "offline" means the same thing however it
     * happened.</p>
     */
    static ServerPlayer respawn(MinecraftServer server, UUID bodyId, ServerLevel level,
                                net.minecraft.world.phys.Vec3 position) {
        ServerPlayer player = create(server, level, profile(bodyId));
        player.moveTo(position.x, position.y, position.z, player.getYRot(), player.getXRot());
        join(server, player);
        return player;
    }


    /** A one-way socket: the body has no client, so outbound packets are dropped here and nowhere else. */
    private static final class SilentConnection extends Connection {

        /**
         * Kept so the connection has a channel at all.
         *
         * <p>Every vanilla send path dereferences {@code Connection.channel}, and a connection built without one dies
         * there — the player list closes the connection before the body exists. An embedded channel is a real channel
         * that carries no traffic, which is exactly what a body with nobody behind it needs.</p>
         */
        private final io.netty.channel.embedded.EmbeddedChannel carrier;

        SilentConnection() {
            super(PacketFlow.SERVERBOUND);
            this.carrier = new io.netty.channel.embedded.EmbeddedChannel(this);
        }

        @Override
        public void send(Packet<?> packet) {
            // No client: dropping is the whole behaviour.
        }

        @Override
        public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
            // Nothing leaves, but the write itself succeeds: vanilla finishes a kick in this listener, and dropping the
            // listener would leave the logout half-done — the body would stay in the player list.
            if (listener != null) {
                listener.onSuccess();
            }
        }
    }
}
