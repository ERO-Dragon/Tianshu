package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;
import net.minecraft.server.players.PlayerList;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.core.UUIDUtil;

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

    static ServerPlayer spawn(BodyRegistry bodies, ServerLevel level, Vec3 at, float yaw, float pitch) {
        return join(bodies, UUID.randomUUID(), level, at, yaw, pitch, false);
    }

    static ServerPlayer restore(BodyRegistry bodies, UUID id, ServerLevel level, Vec3 at) {
        return join(bodies, id, level, at, 0, 0, true);
    }

    /** Inspect the data vanilla already read before it registers the login or writes a new save. */
    public static void validateLogin(ServerPlayer player, ValueInput data) {
        if (!(player instanceof BodyPlayer body)) {
            return;
        }
        if (body.restoring != (data != null)) {
            throw BodyFailure.SPAWN_FAILED.exception();
        }
        UUID expected = body.getGameProfile().getId();
        if (data != null && data.read("UUID", UUIDUtil.CODEC).filter(expected::equals).isEmpty()) {
            throw BodyFailure.SPAWN_FAILED.exception();
        }
    }

    private static ServerPlayer join(BodyRegistry bodies, UUID id, ServerLevel level, Vec3 at,
                                     float yaw, float pitch, boolean restoring) {
        MinecraftServer server = bodies.server();
        if (!server.isSameThread()) {
            throw new IllegalStateException("a body must join on the server thread");
        }
        GameProfile profile = profile(id);
        PlayerList players = server.getPlayerList();
        if (players.getPlayer(id) != null || players.getPlayerByName(profile.getName()) != null) {
            throw BodyFailure.SPAWN_FAILED.exception("profile already in use: " + profile.getName());
        }
        BodyPlayer player;
        try {
            player = new BodyPlayer(bodies, level, profile, restoring);
        } catch (RuntimeException | Error failure) {
            try {
                ((PlayerLoginCache) players).tianshu$discardUnregisteredPlayer(id);
            } catch (RuntimeException | Error cleanup) {
                if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        var connection = new SilentConnection();
        try {
            placePlayer(server, connection, player);
            requireRegistered(players, player, player.level());
            // Vanilla places first logins at world spawn. Keep the saved position on recall.
            if (!restoring) {
                if (!player.teleportTo(level, at.x, at.y, at.z, Set.of(), yaw, pitch, true)) {
                    throw BodyFailure.SPAWN_FAILED.exception();
                }
                requireRegistered(players, player, level);
            }
            player.setClientLoaded(true);
            return player;
        } catch (RuntimeException | Error failure) {
            try {
                if (players.getPlayer(id) == player) {
                    release(players, id);
                } else {
                    connection.carrier.finishAndReleaseAll();
                    ((PlayerLoginCache) players).tianshu$discardUnregisteredPlayer(id);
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

    /** A login or dimension change can be cancelled by another mod. */
    private static void requireRegistered(PlayerList players, ServerPlayer player, ServerLevel level) {
        UUID id = player.getUUID();
        if (players.getPlayer(id) != player || player.isRemoved()
                || player.level() != level || level.getEntity(id) != player) {
            throw BodyFailure.SPAWN_FAILED.exception();
        }
    }

    /** Removes a body the way a disconnect does, so the player writes its own save instead of vanishing. */
    static void release(PlayerList players, UUID id) {
        if (!(players.getPlayer(id) instanceof BodyPlayer player)) {
            return;
        }
        player.connection.disconnect(Component.empty());
        if (players.getPlayer(id) == player) {
            throw new IllegalStateException("body player still registered after disconnect: " + id);
        }
    }

    private static final class BodyPlayer extends ServerPlayer {
        private final BodyRegistry bodies;
        private final boolean restoring;

        BodyPlayer(BodyRegistry bodies, ServerLevel level, GameProfile profile, boolean restoring) {
            super(bodies.server(), level, profile, ClientInformation.createDefault());
            this.bodies = bodies;
            this.restoring = restoring;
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
            // Vanilla ends dimension-change invulnerability when the client accepts the pending teleport.
            if (packet instanceof ClientboundPlayerPositionPacket position
                    && getPacketListener() instanceof ServerGamePacketListenerImpl game) {
                game.player.level().getServer().execute(() -> {
                    if (isConnected() && getPacketListener() == game) {
                        game.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(position.id()));
                    }
                });
            }
            if (listener != null) {
                carrier.newSucceededFuture().addListener(listener);
            }
        }
    }
}
