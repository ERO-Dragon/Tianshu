package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The durable player behind a {@code human} body.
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

    private static final String NAME_PREFIX = "t_";
    private static final java.util.regex.Pattern AGENT_NAME =
            java.util.regex.Pattern.compile(NAME_PREFIX + "[0-9a-f]{12}");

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
        return NAME_PREFIX + bodyId.toString().replace("-", "").substring(0, 12);
    }

    /**
     * Whether a login name is one a body could carry.
     *
     * <p>The client sees a player join and has to decide, before any server round trip, whether it is a body whose look
     * the platform might be asked about. The name is derived from the body id, so it answers that locally — and it is
     * the same rule on both sides instead of two lists to keep in step.</p>
     */
    public static boolean isAgentName(String name) {
        return name != null && name.startsWith(NAME_PREFIX) && AGENT_NAME.matcher(name).matches();
    }

    /** A human body joins the player list with a silent connection and has no client. */
    public static boolean isBody(net.minecraft.world.entity.Entity entity) {
        return entity instanceof BodyPlayer;
    }

    /** The login path for a new body, a server restart and an explicit recall. */
    static ServerPlayer join(BodyRegistry bodies, UUID id, ServerLevel level, Vec3 at, float yaw, float pitch) {
        MinecraftServer server = bodies.server();
        if (!server.isSameThread()) {
            throw new IllegalStateException("a body must join on the server thread");
        }
        var players = server.getPlayerList();
        GameProfile profile = profile(id);
        if (players.getPlayer(id) != null || players.getPlayerByName(profile.name()) != null) {
            throw BodyFailure.SPAWN_FAILED.exception("profile already in use: " + profile.name());
        }
        var player = new BodyPlayer(bodies, level, profile);
        var connection = new SilentConnection();
        try {
            placePlayer(server, connection, player);
            if (players.getPlayer(id) != player || player.isRemoved()) {
                throw BodyFailure.SPAWN_FAILED.exception();
            }
            // 1.21.8 places first logins at world spawn. Apply the requested position only after login,
            // leaving a returning player's saved dimension, position and rotation to playerdata.
            if (!player.restored) {
                if (!player.teleportTo(level, at.x, at.y, at.z, Set.of(), yaw, pitch, true)) {
                    throw BodyFailure.SPAWN_FAILED.exception();
                }
                player.hasChangedDimension();
            }
            // 1.21.11 moved "the client is here" off the player and onto its connection, where the real client's
            // ServerboundPlayerLoadedPacket sets it. A body has no client sending that packet, so the packet is
            // delivered here: the server then treats the body as live instead of leaving it waiting for a client.
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            return player;
        } catch (RuntimeException | Error failure) {
            try {
                if (players.getPlayer(id) == player) {
                    release(player);
                } else {
                    connection.carrier.finishAndReleaseAll();
                }
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * Vanilla waits for entity loads in the nine login chunks. When a tick is out of time the server
     * only pumps those queues inside a server task. Enter that scope inline, even for a tick callback.
     */
    private static void placePlayer(MinecraftServer server, SilentConnection connection, BodyPlayer player) {
        ReentrantBlockableEventLoop<TickTask> tasks = server;
        var cookie = CommonListenerCookie.createInitial(player.getGameProfile(), false);
        try {
            CompletableFuture.runAsync(() -> server.getPlayerList().placeNewPlayer(connection, player, cookie),
                    task -> tasks.doRunTask(server.wrapRunnable(task))).join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw failure;
        }
    }

    /** Close the connection through the same listener that handles a kick and saves the player. */
    static void release(ServerPlayer player) {
        player.connection.disconnect(Component.empty());
    }

    /** Track the actual playerdata read and the end of this specific login. */
    private static final class BodyPlayer extends ServerPlayer {
        private final BodyRegistry bodies;
        private boolean restored;

        BodyPlayer(BodyRegistry bodies, ServerLevel level, GameProfile profile) {
            super(bodies.server(), level, profile, ClientInformation.createDefault());
            this.bodies = bodies;
        }

        @Override
        protected void readAdditionalSaveData(ValueInput input) {
            super.readAdditionalSaveData(input);
            restored = true;
        }

        @Override
        public void disconnect() {
            super.disconnect();
            bodies.disconnected(this);
        }
    }

    /** A local write completes immediately. Vanilla disconnects in the send completion listener. */
    private static final class SilentConnection extends Connection {

        private final EmbeddedChannel carrier;

        SilentConnection() {
            super(PacketFlow.SERVERBOUND);
            carrier = new EmbeddedChannel(this);
            carrier.closeFuture().addListener(ignored -> carrier.releaseOutbound());
        }

        @Override
        public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (listener != null) {
                carrier.newSucceededFuture().addListener(listener);
            }
        }
    }
}
