package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.game.WorldLocatePort;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.client.tool.BuiltinServerTools;
import com.rheinmetal.tianshu.api.tool.ServerToolDispatch;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCatalogPushRegistry;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.mc.host.ServerTicks;
import com.rheinmetal.tianshu.mc.network.GameFact;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import com.rheinmetal.tianshu.mc.network.ToolCallResultPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Owns registrations, tick callbacks, body state and catalogue subscriptions for one server session.
 * Loaders report login and channel changes. Only an active tool channel needs a subscription.
 */
public final class ServerToolSession {
    private static final int OPERATOR_PERMISSION_LEVEL = 2;

    private MinecraftServer server;

    private ServerCatalogueChannel catalogue;

    /** Identity distinguishes a fresh subscription from queued pushes for a previous one. */
    private record CatalogueSubscription(ServerGamePacketListenerImpl connection) { }

    private final Map<UUID, CatalogueSubscription> subscriptions = new HashMap<>();

    private ServerRegistrations registrations;

    private WorldLocateSource locate;
    private WorldEventSession worldEvents;
    private ServerTicks ticks;

    public void start(MinecraftServer server, ServerCatalogueChannel catalogue,
                      BiConsumer<ServerPlayer, GameFact> sendFact, Consumer<ServerRegistrations> install) {
        release();
        this.server = Objects.requireNonNull(server, "server");
        this.catalogue = Objects.requireNonNull(catalogue, "catalogue");
        registrations = new ServerRegistrations();
        // One scheduler per server session: closing it stops this session's queued work, and a world opened later
        // in the same process gets a live one instead of the closed leftover.
        ticks = new ServerTicks();
        try {
            ServerRegistrations current = registrations;
            registrations.port(ServerTickPort.class, ticks);
            worldEvents = WorldEventSession.openServer((recipient, event) -> {
                GameFact fact = GameFact.fromEvent(event);
                server.execute(() -> {
                    if (registrations == current) {
                        ServerPlayer player = server.getPlayerList().getPlayer(recipient);
                        if (player != null) sendFact.accept(player, fact);
                    }
                });
            });
            locate = new WorldLocateSource(server);
            registrations.port(WorldLocatePort.class, locate);
            BuiltinServerTools.forEach(registrations::tool);
            install.accept(registrations);
        } catch (RuntimeException | Error failure) {
            release();
            throw failure;
        }
    }

    /** Reconcile a login or channel change on the server thread. A respawn keeps the connection. */
    public void syncCatalogue(ServerPlayer player) {
        if (player == null || player.connection == null || catalogue == null || server == null) {
            return;
        }
        UUID id = player.getUUID();
        var connection = player.connection;
        if (server.getPlayerList().getPlayer(id) != player) {
            return;
        }
        if (!ServerCatalogueChannel.hasClient(player) || !catalogue.ready(player)) {
            if (subscriptions.remove(id) != null) {
                ToolCatalogPushRegistry.unregister(id.toString());
            }
            return;
        }
        CatalogueSubscription previousSubscription = subscriptions.get(id);
        if (previousSubscription != null && previousSubscription.connection() == connection) {
            return;
        }
        CatalogueSubscription subscription = new CatalogueSubscription(connection);
        subscriptions.put(id, subscription);
        MinecraftServer owner = server;
        // Refreshes run off-thread. Resolve the current player and permissions only when sending.
        ToolCatalogPushRegistry.register(id.toString(), views -> withPlayer(owner, connection, current -> {
            if (subscriptions.get(id) == subscription && catalogue.ready(current)) {
                boolean operator = current.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
                catalogue.send(current, views.forPlayer(operator));
            }
        }));
    }

    /** Dispatch on the server thread and answer only the connection that made this request. */
    public void respond(ServerPlayer player, ToolCallRequestPacket packet,
                        BiConsumer<ServerPlayer, ToolCallResultPacket> send) {
        MinecraftServer owner = server;
        if (owner == null || !ServerCatalogueChannel.hasClient(player)
                || owner.getPlayerList().getPlayer(player.getUUID()) != player) {
            return;
        }
        var connection = player.connection;
        var caller = ToolRequestCaller.of(packet, player);
        // Dispatch returns a reply for tool failures. Disconnecting cancels the future without a reply.
        ServerToolDispatch.respond(caller, packet.requestId(), packet.toolId(), packet.argsJson())
                .thenAccept(reply -> withPlayer(owner, connection, current ->
                        send.accept(current, new ToolCallResultPacket(reply.requestId(), reply.ok(),
                                reply.valueJson(), reply.errorCode(), reply.message()))));
    }

    /** Respawning replaces the player object. Reconnecting replaces the listener as well. */
    private void withPlayer(MinecraftServer owner, ServerGamePacketListenerImpl connection,
                            Consumer<ServerPlayer> deliver) {
        owner.execute(() -> {
            if (server != owner || !connection.isAcceptingMessages()) {
                return;
            }
            ServerPlayer current = connection.getPlayer();
            if (current.connection == connection && owner.getPlayerList().getPlayer(current.getUUID()) == current) {
                deliver.accept(current);
            }
        });
    }

    /** A delayed disconnect may arrive after the same player has reconnected. */
    public void onPlayerLogout(ServerPlayer player) {
        if (player == null || server == null) {
            return;
        }
        UUID id = player.getUUID();
        ServerPlayer current = server.getPlayerList().getPlayer(id);
        if (current != null && current.connection != player.connection) {
            return;
        }
        subscriptions.remove(id);
        ServerToolDispatch.disconnected(id.toString());
        ToolCatalogPushRegistry.unregister(id.toString());
        // The throttle is keyed by (tool, caller); without this every player who ever called a tool keeps a bucket
        // for the life of the process.
        TianshuTools.clearRateLimits(id.toString());
    }

    public void tick() {
        if (ticks != null) {
            ticks.fire();
        }
        if (locate != null) {
            locate.tick();
        }
    }

    /** The scheduler owned by this server session. */
    public ServerTickPort tickPort() {
        if (ticks == null) {
            throw new IllegalStateException("server tick port needs a running server session");
        }
        return ticks;
    }

    /** Schedules loader-owned delayed work on this session, if one is active. */
    public Runnable onNextTick(Runnable task) {
        ServerTicks current = ticks;
        return current == null ? () -> { } : current.onNextTick(task);
    }

    public void stop(MinecraftServer server) {
        try {
            BodyRuntime.current().ifPresent(bodies -> bodies.persistence().save(server, bodies));
        } finally {
            release();
        }
    }

    private void release() {
        subscriptions.clear();
        ServerTicks previousTicks = ticks;
        ticks = null;
        if (previousTicks != null) {
            previousTicks.close();
        }
        server = null;
        catalogue = null;
        if (registrations != null) {
            if (worldEvents != null) {
                worldEvents.close();
                worldEvents = null;
            }
            ServerToolDispatch.clear();
            if (locate != null) {
                locate.close();
                locate = null;
            }
            registrations.close();
            registrations = null;
            ToolCatalogPushRegistry.clear();
            BodyRuntime.stop();
        }
    }
}
