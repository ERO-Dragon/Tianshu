package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.mc.host.PlayerBodyLogin;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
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
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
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
    private static final int LOGIN_CHUNK_RADIUS = 0;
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
        return login(bodies, profile(UUID.randomUUID()), level, at, new Vec2(yaw, pitch), Optional.empty());
    }

    /** A returning body restores its player data and saved position from the same snapshot. */
    static ServerPlayer restore(BodyRegistry bodies, UUID id, ServerLevel level, Vec3 at) {
        MinecraftServer server = bodies.server();
        if (!server.isSameThread()) {
            throw new IllegalStateException("a body must join on the server thread");
        }
        GameProfile profile = profile(id);
        ProblemReporter.Collector problems = new ProblemReporter.Collector();
        try {
            CompoundTag tag = server.getPlayerList().loadPlayerData(new NameAndId(profile))
                    .orElseThrow(() -> BodyFailure.SPAWN_FAILED.exception("body.playerdata.missing id=" + id));
            ValueInput data = TagValueInput.create(problems, server.registryAccess(), tag);
            if (data.read(Entity.TAG_UUID, UUIDUtil.CODEC).filter(id::equals).isEmpty()) {
                throw BodyFailure.SPAWN_FAILED.exception("body.playerdata.uuid_mismatch id=" + id);
            }
            ServerPlayer.SavedPosition saved = data.read(ServerPlayer.SavedPosition.MAP_CODEC)
                    .orElse(ServerPlayer.SavedPosition.EMPTY);
            ServerLevel destination = server.getLevel(saved.dimension().orElse(level.dimension()));
            if (destination == null) {
                throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
            }
            return login(bodies, profile, destination, saved.position().orElse(at),
                    saved.rotation().orElse(Vec2.ZERO), Optional.of(data));
        } finally {
            if (!problems.isEmpty()) {
                LogSink.SYSTEM.warn("body.playerdata.read id=" + id + " " + problems.getReport());
            }
        }
    }

    private static ServerPlayer login(BodyRegistry bodies, GameProfile profile, ServerLevel level, Vec3 position,
                                      Vec2 rotation, Optional<ValueInput> playerData) {
        MinecraftServer server = bodies.server();
        if (!server.isSameThread()) {
            throw new IllegalStateException("a body must join on the server thread");
        }
        prepareSpawnChunks(server, level, position);
        // Check new bodies against loaded blocks before any player or login cache is created.
        Vec3 at = playerData.isPresent() ? position
                : BodyRegistry.spawnPosition(level, position, EntityTypes.PLAYER.getDimensions());
        var players = server.getPlayerList();
        UUID id = profile.id();
        if (players.getPlayer(id) != null || players.getPlayerByName(profile.name()) != null) {
            throw BodyFailure.SPAWN_FAILED.exception("profile already in use: " + profile.name());
        }
        var connection = new SilentConnection(server);
        BodyPlayer player = null;
        try {
            BodyPlayer joining = new BodyPlayer(bodies, level, profile);
            player = joining;
            playerData.ifPresent(joining::load);
            bodies.playerBodyLogin().afterPlayerDataLoaded(joining, players, playerData);
            // Login listeners and chunk tracking must see the final position from the start.
            joining.snapTo(at, rotation.x, rotation.y);
            placePlayer(server, connection, joining);
            if (players.getPlayer(id) != joining || joining.isRemoved() || joining.level().getEntity(id) != joining) {
                throw BodyFailure.SPAWN_FAILED.exception();
            }
            // Vanilla positions a joining player from its saved data or the world spawn, which can be far from where
            // the caller asked the body to stand; comparing the level alone cannot see a spawn in the same level.
            if (needsPlacement(joining, level, at)) {
                if (!joining.teleportTo(level, at.x, at.y, at.z, Set.of(), rotation.x, rotation.y, true)) {
                    throw BodyFailure.SPAWN_FAILED.exception();
                }
            }
            playerData.ifPresent(data -> {
                joining.loadAndSpawnEnderPearls(data);
                joining.loadAndSpawnParentVehicle(data);
            });
            joining.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            return joining;
        } catch (RuntimeException | Error failure) {
            try {
                if (player != null && players.getPlayer(id) == player) {
                    release(players, id);
                } else {
                    ((PlayerLoginCache) players).tianshu$discardUnregisteredPlayer(id);
                }
            } catch (RuntimeException | Error cleanup) {
                if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            } finally {
                try {
                    connection.carrier.finishAndReleaseAll();
                } catch (RuntimeException | Error cleanup) {
                    if (failure != cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
            throw failure;
        }
    }

    private static void prepareSpawnChunks(MinecraftServer server, ServerLevel level, Vec3 position) {
        ChunkPos center = ChunkPos.containing(BlockPos.containing(position));
        // A body has no client to receive the surrounding login view. Its own chunk must be ready before placement,
        // while the player list can bring any further tracking chunks in through the normal server tick flow.
        var loaded = level.getChunkSource().addTicketAndLoadWithRadius(TicketType.PLAYER_SPAWN, center, LOGIN_CHUNK_RADIUS);
        server.managedBlock(loaded::isDone);
        loaded.join();
        level.waitForEntities(center, LOGIN_CHUNK_RADIUS);
    }

    /**
     * Vanilla waits for entity loads in the nine login chunks. When a tick is out of time the server
     * only pumps those queues inside a server task. Enter that scope inline, even for a tick callback.
     */
    private static void placePlayer(MinecraftServer server, SilentConnection connection, BodyPlayer player) {
        var cookie = CommonListenerCookie.createInitial(player.getGameProfile(), false);
        try {
            // 26.1 keeps the task runner protected, so enter the scope through the public entry point: on the server
            // thread this runs the placement inline, which is what the old doRunTask wrap achieved.
            server.executeBlocking(() -> server.getPlayerList().placeNewPlayer(connection, player, cookie));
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

    /** True when the body did not end up where the caller asked it to stand. */
    private static boolean needsPlacement(ServerPlayer player, ServerLevel level, Vec3 at) {
        return player.level() != level || player.position().distanceToSqr(at) > 1.0E-4;
    }

    /** Close the connection through the same listener that handles a kick and saves the player. */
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
        protected void actuallyHurt(ServerLevel level, DamageSource source, float amount) {
            float previousHealth = getHealth();
            super.actuallyHurt(level, source, amount);
            BodyEvents.damaged(this, source, previousHealth);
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
         * Keeps the close on the server thread, and closes once.
         *
         * <p>26.3 removes the player synchronously while the channel closes, so the base implementation is enough on
         * the server thread. A body's connection can also be closed from a login or reload thread, though, and the
         * player list is owned by the server thread: that call is handed over instead of being run there. A channel
         * that is already closed — a second kick, or the channel's own inactive callback — is not closed again.</p>
         */
        @Override
        public void disconnect(DisconnectionDetails details) {
            if (!server.isSameThread()) {
                if (!server.isStopped()) {
                    server.execute(() -> disconnect(details));
                }
                return;
            }
            if (isConnected()) {
                super.disconnect(details);
            }
        }

        @Override
        public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerPositionPacket position
                    && getPacketListener() instanceof ServerGamePacketListenerImpl game) {
                acknowledgeAfterSend(game, position);
            }
            if (listener != null) {
                // Netty's addListener would log and swallow exceptions from the logout callback.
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
                // level, which is exactly where the distance manager assumes every player it was handed was
                // registered. Nothing is waiting for the answer any more, so it is dropped.
                return;
            }
            game.resetPosition();
            // This line's acknowledgement names the packet; the position it accepted is already the body's own.
            game.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(packet.id()));
        }
    }
}
