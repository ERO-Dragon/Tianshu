package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * The durable player behind a {@code human} body.
 *
 * <p>Different from {@link ActionPlayerFactory} in what the player <em>is</em>: that one is a call context built for one
 * vanilla API and thrown away, while this one is an identity — it joins the player list, owns a {@code playerdata}
 * file, can be driven for minutes and survives a restart. Both exist because a body needs a player for two unrelated
 * reasons: to call an API that insists on one, and to actually be someone.</p>
 *
 * <p>The local connection acknowledges teleports and discards outbound data. No client drives this player.</p>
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
        return join(bodies, profile(UUID.randomUUID()), level, at, new Vec2(yaw, pitch), Optional.empty());
    }

    /** A returning player owns its inventory and pose. Read both from the same playerdata snapshot. */
    static ServerPlayer restore(BodyRegistry bodies, UUID id, ServerLevel level, Vec3 at) {
        MinecraftServer server = bodies.server();
        GameProfile profile = profile(id);
        var problems = new ProblemReporter.Collector();
        try {
            var tag = server.getPlayerList().loadPlayerData(new NameAndId(profile))
                    .orElseThrow(() -> BodyFailure.SPAWN_FAILED.exception("body.playerdata.missing id=" + id));
            ValueInput input = TagValueInput.create(problems, server.registryAccess(), tag);
            if (input.read(Entity.TAG_UUID, UUIDUtil.CODEC).filter(id::equals).isEmpty()) {
                throw BodyFailure.SPAWN_FAILED.exception("body.playerdata.uuid_mismatch id=" + id);
            }
            var saved = input.read(ServerPlayer.SavedPosition.MAP_CODEC).orElse(ServerPlayer.SavedPosition.EMPTY);
            ServerLevel destination = server.getLevel(saved.dimension().orElse(level.dimension()));
            if (destination == null) {
                throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
            }
            return join(bodies, profile, destination, saved.position().orElse(at),
                    saved.rotation().orElse(Vec2.ZERO), Optional.of(input));
        } finally {
            if (problems.hasAnyProblems()) {
                LogSink.SYSTEM.warn("body.playerdata.read id=" + id + " " + problems.getReport());
            }
        }
    }

    private static ServerPlayer join(BodyRegistry bodies, GameProfile profile, ServerLevel level, Vec3 at,
                                     Vec2 rotation, Optional<ValueInput> saved) {
        MinecraftServer server = bodies.server();
        if (!server.isSameThread()) {
            throw new IllegalStateException("a body must join on the server thread");
        }
        var players = server.getPlayerList();
        UUID id = profile.id();
        if (players.getPlayer(id) != null || players.getPlayerByName(profile.name()) != null) {
            throw BodyFailure.SPAWN_FAILED.exception("profile already in use: " + profile.name());
        }
        var connection = new SilentConnection(server);
        BodyPlayer player = null;
        try {
            player = new BodyPlayer(bodies, level, profile);
            if (saved.isPresent()) {
                player.load(saved.get());
            }
            bodies.onPlayerLoading(player);
            // Login listeners and chunk tracking must see the final position from the start.
            player.snapTo(at, rotation.x, rotation.y);
            players.placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
            if (players.getPlayer(id) != player || player.isRemoved() || player.level().getEntity(id) != player) {
                throw BodyFailure.SPAWN_FAILED.exception();
            }
            if (saved.isPresent()) {
                player.loadAndSpawnEnderPearls(saved.get());
                player.loadAndSpawnParentVehicle(saved.get());
            }
            // The silent client acknowledges loading through the same public handler on both loaders.
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            return player;
        } catch (RuntimeException | Error failure) {
            try {
                rollbackLogin(players, id, player, connection);
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void rollbackLogin(PlayerList players, UUID id, BodyPlayer player, SilentConnection connection) {
        if (player != null && players.getPlayer(id) == player) {
            release(players, id);
            return;
        }
        try {
            ((PlayerLoginCache) players).tianshu$discardUnregisteredPlayer(id);
        } finally {
            connection.carrier.finishAndReleaseAll();
        }
    }

    /** A logout hook can fail after the body detaches but before vanilla removes the player. */
    static void release(PlayerList players, UUID id) {
        if (!(players.getPlayer(id) instanceof BodyPlayer player)) {
            return;
        }
        player.connection.disconnect(Component.empty());
        if (players.getPlayer(id) == player) {
            throw new IllegalStateException("body player still registered after disconnect: " + id);
        }
    }

    /** Notify the owning registry when this login ends. */
    private static final class BodyPlayer extends ServerPlayer {
        private final BodyRegistry bodies;

        BodyPlayer(BodyRegistry bodies, ServerLevel level, GameProfile profile) {
            super(bodies.server(), level, profile, ClientInformation.createDefault());
            this.bodies = bodies;
        }

        @Override
        public void disconnect() {
            super.disconnect();
            bodies.disconnected(this);
        }
    }

    /** A local write completes immediately. Vanilla disconnects in the send completion listener. */
    private static final class SilentConnection extends Connection {

        private final MinecraftServer server;
        private final EmbeddedChannel carrier;

        SilentConnection(MinecraftServer server) {
            super(PacketFlow.SERVERBOUND);
            this.server = server;
            carrier = new EmbeddedChannel(this);
            carrier.closeFuture().addListener(ignored -> carrier.releaseOutbound());
        }

        /**
         * Embedded connections have no server tick to finish a kick. Only the server thread may close the
         * channel and remove the player. A closed channel means this is an inactive notification or a later kick.
         * On shutdown vanilla closes the channel itself and calls handleDisconnectionOnShutdown.
         */
        @Override
        public void disconnect(DisconnectionDetails details) {
            if (!server.isSameThread()) {
                if (!server.isStopped()) {
                    server.schedule(server.wrapRunnable(() -> disconnect(details)));
                }
                return;
            }
            if (isConnected()) {
                super.disconnect(details);
                handleDisconnection();
            }
        }

        @Override
        public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerPositionPacket position
                    && getPacketListener() instanceof ServerGamePacketListenerImpl game) {
                acknowledgeAfterSend(game, position);
            }
            if (listener != null) {
                // Complete the local write directly. Netty's addListener logs and consumes listener exceptions,
                // which would turn a failed logout into a successful release.
                try {
                    listener.operationComplete(carrier.newSucceededFuture());
                } catch (RuntimeException failure) {
                    throw failure;
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            }
        }

        /**
         * Queues the acknowledgement for the server's own queue instead of writing it from inside {@code send}.
         *
         * <p>Answering here would re-enter the listener while it is still writing: 26.3's acknowledgement runs the
         * movement path, a rejected movement answers with another position packet, and that write lands inside the
         * send of the first one — the same cycle again, without ever leaving the stack. Handing the answer to the
         * server's queue breaks the nesting without changing what the server is told. The answers keep their order,
         * so a burst of teleports still ends with the newest one acknowledged last.</p>
         */
        private static void acknowledgeAfterSend(ServerGamePacketListenerImpl game, ClientboundPlayerPositionPacket packet) {
            MinecraftServer server = game.player.level().getServer();
            if (server == null) {
                return;
            }
            server.execute(() -> acknowledgeTeleport(game, packet));
        }

        /**
         * Answers a position packet the way a client would, so the server stops waiting for the body to
         * acknowledge it.
         *
         * <p>26.3's acknowledgement carries the position it accepts <em>and runs the movement validator on it</em>.
         * A body has no client: it sends no move packets, and the validator's reference point
         * ({@code firstGood}) is only re-based by one of those. Every teleport would therefore read as "moved too
         * quickly", the server would put the body back with another position packet, the answer to that correction
         * would trip the same check, and the body would never arrive anywhere.</p>
         *
         * <p>Re-basing first is what makes the acknowledgement describe what actually happened — the server moved
         * the body and the body has not moved since — which is the one reading the validator accepts. The position
         * answered is the body's own, not the packet's: a packet may carry relative coordinates, and the body has
         * already had them applied by the time this runs.</p>
         */
        private static void acknowledgeTeleport(ServerGamePacketListenerImpl game, ClientboundPlayerPositionPacket packet) {
            ServerPlayer body = game.player;
            MinecraftServer server = body == null ? null : body.level().getServer();
            if (body == null || server == null || game.player != body
                    || server.getPlayerList().getPlayer(body.getUUID()) != body) {
                // The body left between the packet and its answer — a recalled or kicked one is released within the
                // same tick. Acknowledging then walks the chunk bookkeeping of a player that is no longer in any
                // level, which is exactly where the distance manager assumes every player it is handed was
                // registered. Nothing is waiting for the answer any more, so it is dropped.
                return;
            }
            game.resetPosition();
            game.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(
                    packet.id(), body.getX(), body.getY(), body.getZ(), body.getYRot(), body.getXRot()));
        }
    }
}
