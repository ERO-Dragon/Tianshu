package com.rheinmetal.tianshu.neoforge.server;

import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.mc.tool.ServerToolSession;
import com.rheinmetal.tianshu.api.entity.EntityActionPort;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.EntityItemUsePort;
import com.rheinmetal.tianshu.api.entity.EntityUsePort;
import com.rheinmetal.tianshu.api.entity.EntityItemPort;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.assembly.PlayerAuthority;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.game.BlockInspectPort;
import com.rheinmetal.tianshu.api.game.EntityInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.BlockMachinePort;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.CraftPort;
import com.rheinmetal.tianshu.api.game.LootQueryPort;
import com.rheinmetal.tianshu.api.game.RecipeAvailabilityPort;
import com.rheinmetal.tianshu.api.game.RecipeQueryPort;
import com.rheinmetal.tianshu.api.game.WorldInfoPort;
import com.rheinmetal.tianshu.api.tool.ServerAutonomyCeiling;
import com.rheinmetal.tianshu.api.tool.ServerBodyAutonomyCeiling;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.server.ServerActionExecutionPort;
import com.rheinmetal.tianshu.api.tool.ToolCatalogPushRegistry;
import com.rheinmetal.tianshu.neoforge.network.NeoForgeChannel;
import com.rheinmetal.tianshu.neoforge.network.NeoForgePayloadSender;
import com.rheinmetal.tianshu.neoforge.config.ServerActionConfig;
import net.minecraftforge.common.util.FakePlayer;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.common.MinecraftForge;
import com.rheinmetal.tianshu.mc.tool.WorldInfoSource;
import com.rheinmetal.tianshu.mc.tool.ActorStatusSource;
import com.rheinmetal.tianshu.mc.tool.CraftAvailableSource;
import com.rheinmetal.tianshu.mc.tool.BlockInspectSource;
import com.rheinmetal.tianshu.mc.tool.EntityInspectSource;
import com.rheinmetal.tianshu.mc.tool.ItemInspectSource;
import com.rheinmetal.tianshu.neoforge.integration.NeoForgeBlockStorageProbe;
import com.rheinmetal.tianshu.mc.host.ServerPlayerAuthority;
import com.rheinmetal.tianshu.mc.tool.BlockInteractSource;
import com.rheinmetal.tianshu.mc.tool.BlockPlaceSource;
import com.rheinmetal.tianshu.mc.tool.BodyQuerySource;
import com.rheinmetal.tianshu.mc.tool.AgentItemSource;
import com.rheinmetal.tianshu.mc.tool.BlockMachineSource;
import com.rheinmetal.tianshu.mc.tool.ContainerTransferSource;
import com.rheinmetal.tianshu.mc.tool.CraftSource;
import com.rheinmetal.tianshu.mc.tool.LootQuerySource;
import com.rheinmetal.tianshu.mc.tool.ServerRecipeQuerySource;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import com.rheinmetal.tianshu.mc.body.BodyCommands;
import com.rheinmetal.tianshu.mc.body.ActionPlayerFactory;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.client.tool.routing.ActionRouter;
import com.rheinmetal.tianshu.client.tool.routing.CraftRouter;
import com.rheinmetal.tianshu.client.tool.routing.ItemInspectRouter;
import com.rheinmetal.tianshu.client.tool.routing.UseItemRouter;
import com.rheinmetal.tianshu.client.tool.routing.EntityUseRouter;
import com.rheinmetal.tianshu.client.tool.routing.InteractRouter;
import com.rheinmetal.tianshu.client.tool.routing.MachineRouter;
import com.rheinmetal.tianshu.client.tool.routing.TransferRouter;
import com.rheinmetal.tianshu.client.tool.routing.ItemRouter;
import com.rheinmetal.tianshu.client.tool.routing.PlaceRouter;
import com.rheinmetal.tianshu.client.tool.routing.QueryRouter;
import com.rheinmetal.tianshu.client.tool.routing.MotionRouter;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;


/**
 * The server half of the tool channel: announces which server-side tools exist and answers calls.
 *
 * <p>It never invents results: every call goes through the same registry and policy checks as a local one, with the
 * caller carrying the requesting player's identity and operator state, so a server tool sees exactly the permission
 * the player has.</p>
 */
public final class ServerToolHandler {

    /** What the current server start installed, so the stop can take exactly that back. */
    private static final ServerToolSession SESSION = new ServerToolSession();

    /** Handles a config reload only while this process is serving, because only then are these tools registered. */
    private static final SwitchReload SWITCH_RELOAD = new SwitchReload();

    private static IEventBus modBus;

    private ServerToolHandler() {
    }

    /** Sends the catalog when a player joins, like the action channel does. */
    public static void register(IEventBus gameBus, IEventBus modBus, GameFactCollector facts) {
        ServerToolHandler.modBus = modBus;
        gameBus.addListener(ServerToolHandler::onPlayerLogin);
        gameBus.addListener(ServerToolHandler::onPlayerLogout);
        var payloads = new NeoForgePayloadSender(gameBus);
        gameBus.addListener((ServerStartingEvent event) -> onServerStarting(event, facts, payloads));
        MinecraftForge.EVENT_BUS.addListener(ServerToolHandler::onLivingDeath);
        gameBus.addListener(ServerToolHandler::onServerStopping);
        gameBus.addListener(ServerToolHandler::onServerStarted);
        gameBus.addListener(ServerToolHandler::onRegisterCommands);
        gameBus.addListener((TickEvent.ServerTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) {
                onServerTick(event);
            }
        });
    }

    /** Installs the server-side tool sources and registers the tools they back. */
    private static void onLivingDeath(LivingDeathEvent event) {
        // NeoForge posts this event on both sides: a client receives "entity died" packets and simulates the death
        // itself. The ledger is a server fact and reads game rules from a server level, so a client-side death is
        // none of its business — casting here crashed the client the first time a mob died in front of it.
        if (event.getEntity().level().isClientSide()) {
            return;
        }
        BodyRuntime.current().ifPresent(bodies -> {
            if (bodies.preventDeath(event.getEntity())) {
                event.setCanceled(true);
            } else if (bodies.tracks(event.getEntity())) {
                // Wait for later cancellation listeners and vanilla's death handling before settling the body.
                SESSION.onNextTick(() -> {
                    if (!event.isCanceled()) {
                        bodies.completeDeath(event.getEntity());
                    }
                });
            }
        });
    }

    private static void onServerStarting(ServerStartingEvent event, GameFactCollector facts, NeoForgePayloadSender payloads) {
        SESSION.start(event.getServer(), new com.rheinmetal.tianshu.neoforge.network.NeoForgeCatalogueChannel(), facts::enqueue,
                registrations -> {
            ActionPlayerFactory actionPlayers = FakePlayer::new;
            // One probe for the whole session: the block side of inspect and transfer must resolve the same store.
            com.rheinmetal.tianshu.mc.tool.BlockStorageProbe blockProbe =
                    new com.rheinmetal.tianshu.neoforge.integration.NeoForgeBlockStorageProbe();
            // The sender registered above: it tracks which viewers negotiated our channel, so a second one here would
            // build an empty viewer table and silently drop every appearance packet.
            BodyRegistry bodies = BodyRuntime.start(event.getServer(), actionPlayers, blockProbe, payloads);
            registrations.port(EntitySpawnPort.class, bodies);
            registrations.port(PlayerAuthority.class, new ServerPlayerAuthority(event.getServer()));
            // The operator's ceiling on server-side tools; read live from the config so a reload takes effect.
            registrations.port(ServerAutonomyCeiling.class, ServerActionConfig::autonomyCeiling);
            registrations.port(ServerBodyAutonomyCeiling.class, ServerActionConfig::permitsTier);
            // The cheat-grade tools are server tools: the server owns their implementation and executes them here.
            registrations.port(ServerActionExecutionPort.class,
                    new NeoForgeActionExecution(event.getServer()));
            // What this server will actually allow, and from which file: the one line that settles "I edited it and
            // nothing changed".
            com.mojang.logging.LogUtils.getLogger().info("tianshu server config: file={} {}",
                    net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().resolve("tianshu_ferry-server.toml"),
                    ServerActionConfig.describe());
            // Only after registration: the advertised state belongs to a tool that exists in this registry.
            com.rheinmetal.tianshu.client.tool.ServerActionTools.applySwitches(
                    action -> { var value = ServerActionConfig.switchFor(action); return value != null && value.get(); });
            SESSION.onNextTick(() -> bodies.persistence().load(event.getServer(), bodies));
            registrations.port(LootQueryPort.class, new LootQuerySource(event.getServer()));
            registrations.port(RecipeQueryPort.class, new ServerRecipeQuerySource(event.getServer()));
            registrations.port(BlockInteractPort.class,
                    new InteractRouter(new BlockInteractSource(event.getServer(), bodies)));
            registrations.port(BlockPlacePort.class,
                    new PlaceRouter(new BlockPlaceSource(event.getServer(), bodies)));
            registrations.port(CraftPort.class, new CraftRouter(new CraftSource(event.getServer())));
            registrations.port(ContainerTransferPort.class,
                    new TransferRouter(new ContainerTransferSource(event.getServer(), blockProbe)));
            registrations.port(BlockMachinePort.class, new MachineRouter(new BlockMachineSource(event.getServer())));
            registrations.port(EntityInspectPort.class, new EntityInspectSource(event.getServer()));
            registrations.port(ItemInspectPort.class,
                    new ItemInspectRouter(new ItemInspectSource(event.getServer())));
            registrations.port(BlockInspectPort.class,
                    new BlockInspectSource(event.getServer(), blockProbe));
            registrations.port(ActorStatusPort.class, new ActorStatusSource(event.getServer()));
            registrations.port(WorldInfoPort.class, new WorldInfoSource(event.getServer()));
            registrations.port(RecipeAvailabilityPort.class, new CraftAvailableSource(event.getServer()));
            registrations.port(EntityMotionPort.class, new MotionRouter());
            registrations.port(EntityActionPort.class, new ActionRouter());
            registrations.port(EntityQueryPort.class,
                    new QueryRouter(new BodyQuerySource(event.getServer(), bodies)));
            registrations.port(EntityItemPort.class, new ItemRouter(new AgentItemSource(event.getServer(), bodies)));
            registrations.port(EntityItemUsePort.class, new UseItemRouter());
            registrations.port(EntityUsePort.class, new EntityUseRouter());
            // Asking to run a command is allowed to anyone; running it needs an operator's one-shot approval, so the
            // tool itself is not operator-only — an operator-only tool could never be asked for in the first place.
            registrations.port(com.rheinmetal.tianshu.api.game.CommandExecutionPort.class,
                    new com.rheinmetal.tianshu.mc.command.CommandExecutionSource(event.getServer(),
                            com.rheinmetal.tianshu.api.game.CommandApprovals.shared(),
                            () -> ServerActionConfig.COMMAND_PERMISSION_LEVEL.get()));
            TianshuTools.setEnabled(com.rheinmetal.tianshu.client.tool.CommandRunTool.ID,
                    ServerActionConfig.COMMAND_RUN.get());
        });
        // Now that the switch has a table to act on, a reload can keep it honest. The listener lives exactly as long as
        // the session: on a client connected to a server the same config file is loaded, and flipping the state of a
        // tool this process never registered is an error, not a no-op.
        if (modBus != null) {
            modBus.register(SWITCH_RELOAD);
        }
    }


    /**
     * Reports declarations that cannot work, once modules have published what they publish.
     *
     * <p>At "started", not at "starting": modules declare their capabilities while they load, and auditing earlier
     * would call every provider "not installed". A session with nothing wrong logs nothing.</p>
     */
    private static void onServerStarted(net.minecraftforge.event.server.ServerStartedEvent event) {
        var logger = com.mojang.logging.LogUtils.getLogger();
        com.rheinmetal.tianshu.api.capability.CapabilityDiagnostics.report(problem -> logger.warn("tianshu: {}", problem));
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        if (modBus != null) {
            modBus.unregister(SWITCH_RELOAD);
        }
        // An approval belongs to the session that asked for it; the next one must not start pre-approved.
        com.rheinmetal.tianshu.api.game.CommandApprovals.shared().clear();
        SESSION.stop(event.getServer());
    }

    /** A switch edited while the server runs changes what the catalogue advertises, or the client keeps a dead tool. */
    public static final class SwitchReload {

        @net.minecraftforge.eventbus.api.SubscribeEvent
        public void onReload(net.minecraftforge.fml.event.config.ModConfigEvent.Reloading event) {
            if (event.getConfig().getSpec() != ServerActionConfig.SPEC) {
                return;
            }
            com.rheinmetal.tianshu.client.tool.ServerActionTools.applySwitches(action -> {
                var value = ServerActionConfig.switchFor(action);
                return value != null && value.get();
            });
            TianshuTools.setEnabled(com.rheinmetal.tianshu.client.tool.CommandRunTool.ID,
                    ServerActionConfig.COMMAND_RUN.get());
            ToolCatalogPushRegistry.refresh();
        }
    }


    private static void onServerTick(TickEvent.ServerTickEvent event) {
        SESSION.tick();
        BodyRuntime.current().ifPresent(registry -> {
                // Rebind unloaded carriers before the timer can save a registry that lost them.
                registry.refreshCarriers(event.getServer());
                registry.persistence().tick(event.getServer(), registry);
            });
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        BodyCommands.register(event.getDispatcher());
        // The human half of command.run: only this creates an approval, and it needs permission level 2.
        com.rheinmetal.tianshu.mc.command.TianshuCommandApprovalCommands.register(event.getDispatcher(),
                com.rheinmetal.tianshu.api.game.CommandApprovals.shared());
    }

    private static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SESSION.syncCatalogue(player);
        }
    }

    private static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SESSION.onPlayerLogout(player);
        }
    }

    public static void handle(ServerPlayer player, ToolCallRequestPacket packet) {
        SESSION.respond(player, packet, NeoForgeChannel::sendToPlayer);
    }
}
