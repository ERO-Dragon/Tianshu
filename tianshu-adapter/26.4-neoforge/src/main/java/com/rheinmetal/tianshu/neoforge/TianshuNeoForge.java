package com.rheinmetal.tianshu.neoforge;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.EntityTypeDeclarations;
import com.rheinmetal.tianshu.api.entity.EntityTypeSpec;
import com.rheinmetal.tianshu.api.entity.EntityTypes;
import com.rheinmetal.tianshu.api.assembly.ClientKeyBindings;
import com.rheinmetal.tianshu.api.assembly.LocalPlayerIdentity;
import com.rheinmetal.tianshu.api.assembly.InstalledModIds;
import com.rheinmetal.tianshu.api.assembly.InstalledMods;
import com.rheinmetal.tianshu.api.assembly.ModResources;
import com.rheinmetal.tianshu.mc.resource.ModResourceFiles;
import com.rheinmetal.tianshu.api.assembly.KeyBindings;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.mc.body.BodyCarriers;
import com.rheinmetal.tianshu.mc.body.WalkerBody;
import com.rheinmetal.tianshu.neoforge.body.BodyWalkerRenderer;
import com.rheinmetal.tianshu.neoforge.bootstrap.NeoForgeClientBootstrap;
import com.rheinmetal.tianshu.neoforge.config.ClientConfig;
import com.rheinmetal.tianshu.neoforge.event.NeoForgeBossEventWatch;
import com.rheinmetal.tianshu.neoforge.event.NeoForgeClientFactWatch;
import com.rheinmetal.tianshu.mc.host.ClientPlayerIdentity;

import com.rheinmetal.tianshu.neoforge.network.TianshuNetwork;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import com.rheinmetal.tianshu.client.tool.ToolCallClient;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import com.rheinmetal.tianshu.neoforge.server.GameFactCollector;
import com.rheinmetal.tianshu.mc.ui.VanillaKeyBindings;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;

/**
 * The mod entry point, loaded on both sides.
 *
 * <p>Tianshu is a client product with an optional server component: the kernel, the modules and the assistant all
 * run on the client, and a dedicated server only contributes authoritative facts. This class therefore builds the
 * client subsystem <em>only</em> when the client side is present — a server must be able to load this jar without
 * touching a single client class.</p>
 */
@Mod(TianshuNeoForge.MOD_ID)
public final class TianshuNeoForge {
    public static final String MOD_ID = "tianshu_ferry";

    /** {@code null} on a dedicated server: every client subsystem is constructed only on the client. */
    private final NeoForgeClientBootstrap clientBootstrap;

    /**
     * Reads every installed mod's {@code META-INF/tianshu/body_types.json} into the platform's declaration list.
     *
     * <p>This is the registration window's only chance: entity types cannot be added afterwards, and a module is not
     * required to write loader code — a file in its jar is enough. A missing file is normal (the module declares no
     * types); a malformed one is reported rather than dropped, because a silently ignored declaration means the type
     * never exists and the symptom appears much later as "the body did not spawn".</p>
     */
    /**
     * Hands the game-side test bodies to the loader.
     *
     * <p>1.21.5 has no {@code @GameTest} to scan for: a test body reaches the game through {@code TestFunctionLoader},
     * and that loader must be registered before the test registries are built. The class that does it lives in the
     * {@code gametest} source set, which is only on the classpath of a gametest run, so it is reached by name — a
     * missing class means this is an ordinary run and simply nothing is registered.</p>
     */
    private static void installGameTestBodies(net.neoforged.bus.api.IEventBus modEventBus) {
        // Only the gametest server takes test entries. TEST_INSTANCE is one of the registries Minecraft sends to a
        // joining client, and a code-registered instance has no data shape to send: registering one in an ordinary
        // run made the world's registry pack fail with a ClassCastException, and the join hung at 100%.
        if (!net.neoforged.neoforge.server.loading.ServerModLoader.isGameTestServer()) {
            return;
        }
        modEventBus.addListener((net.neoforged.neoforge.event.RegisterGameTestsEvent event) -> {
            try {
                Class<?> bodies = Class.forName("com.rheinmetal.tianshu.neoforge.gametest.TianshuTestFunctions");
                bodies.getMethod("register", net.neoforged.neoforge.event.RegisterGameTestsEvent.class).invoke(null, event);
            } catch (ClassNotFoundException ordinaryRun) {
                // The tests are not on this classpath, which is the normal case outside a gametest run.
            } catch (ReflectiveOperationException broken) {
                // The class is on the classpath, so this is our wiring and not an ordinary run: say so loudly
                // rather than letting a suite report "no tests" and look like a pass.
                throw new IllegalStateException("the gametest bodies could not be installed", broken);
            }
        });
    }
    private static void collectDeclaredBodyTypes() {
        for (net.neoforged.neoforgespi.language.IModInfo info : net.neoforged.fml.ModList.get().getMods()) {
            try {
                java.nio.file.Path path = info.getOwningFile().getFile().getContents()
                        .findFile(EntityTypeDeclarations.RESOURCE_PATH)
                        .map(java.nio.file.Path::of)
                        .orElse(null);
                if (path == null || !java.nio.file.Files.isRegularFile(path)) {
                    continue;
                }
                String json = java.nio.file.Files.readString(path, java.nio.charset.StandardCharsets.UTF_8);
                for (EntityTypeSpec spec
                        : EntityTypeDeclarations.parse(info.getModId(), json)) {
                    EntityTypes.declare(spec);
                }
            } catch (RuntimeException | java.io.IOException failure) {
                LogSink.SYSTEM.warn("body.type_declarations.invalid mod=" + info.getModId(), failure);
            }
        }
    }

    public TianshuNeoForge(IEventBus modEventBus, ModContainer modContainer) {
        installGameTestBodies(modEventBus);
        collectDeclaredBodyTypes();
        // Declared entity types must exist before the loader's registration pass; draining here is the last moment at
        // which the adapter still owns that window.
        var registers = new java.util.LinkedHashMap<String, DeferredRegister<EntityType<?>>>();
        var carriers = new java.util.LinkedHashMap<EntityTypeSpec,
                DeferredHolder<EntityType<?>, EntityType<WalkerBody>>>();
        for (var spec : BodyCarriers.registrationTypes(EntityTypes.drainForRegistration())) {
            var register = registers.computeIfAbsent(spec.modId(), namespace -> DeferredRegister.create(Registries.ENTITY_TYPE, namespace));
            carriers.put(spec, register.register(spec.name(), () -> BodyCarriers.createType(spec)));
        }
        registers.values().forEach(register -> register.register(modEventBus));
        modEventBus.addListener((EntityAttributeCreationEvent event) -> {
            carriers.forEach((spec, holder) -> BodyCarriers.track(spec, holder.get()));
            for (var type : BodyCarriers.types()) {
                event.put(type, WalkerBody.createAttributes().build());
            }
        });
        // Modules are platform-free: when they integrate with an optional partner, the only sane answer to
        // "is it there?" has to come from here. Registered before any module assembles, on both sides.
        TianshuRuntimePorts.register(InstalledMods.class,
                modId -> modId != null && !modId.isBlank() && ModList.get().isLoaded(modId));
        // A module that reads partner content (guides, data files) cannot open a jar itself: it enumerates the
        // mods and asks for resource paths through this port. Nothing here knows what the content means.
        TianshuRuntimePorts.register(InstalledModIds.class,
                () -> ModList.get().getMods().stream()
                        .map(net.neoforged.neoforgespi.language.IModInfo::getModId)
                        .distinct()
                        .toList());
        TianshuRuntimePorts.register(ModResources.class, ModResourceFiles.over((modId, path) -> {
            var info = ModList.get().getModFileById(modId);
            return info == null ? null
                    : info.getFile().getContents().findFile(path).map(java.nio.file.Path::of).orElse(null);
        }));
        // The one network channel is registered on both sides: whoever hosts the server component still has to know
        // how a fact is shaped, and a client has to know how to receive it.
        // The tool channel's client half; the action channel is gone - actions are server tools now.



        // The tool channel's client half. It is registered once; "available" turns on only after the server's
        // catalog arrives, so a server without the component never advertises server tools.
        ToolCallClient toolCalls = new ToolCallClient((requestId, toolId, argsJson, callerModule) ->
                net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(
                        new ToolCallRequestPacket(requestId, toolId, argsJson, callerModule)));
        TianshuRuntimePorts.register(ToolTransport.class, toolCalls);
        modEventBus.addListener((net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent registerPayloads) ->
                TianshuNetwork.register(registerPayloads, toolCalls));
        // Server-side action switches: independent of the client config, off by default. The side that registers those
        // tools applies them, including on a reload — this class is created on clients too, and a client that merely
        // loaded the server's config file must not try to flip a switch for a tool it does not have.
        // 26.3's loader no longer has a SERVER config type. SYNCED keeps these settings server-owned and sends the
        // server's values to connecting clients. A config's default file name follows its type, so the name is given
        // here instead: `tianshu_ferry-server.toml` is simply this project's file, not a name carried over from an
        // earlier release — there is no released version to migrate from. A missing file starts from the defaults.
        modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.SYNCED,
                com.rheinmetal.tianshu.neoforge.config.ServerActionConfig.SPEC,
                "tianshu_ferry-server.toml");
        // The collector is registered on both distributions: in single player the integrated server lives in this
        // same process, and "single player takes the same packet path" is a stated requirement. Its listeners only
        // act on {@code ServerPlayer}, so on a client connected to a remote server they simply never fire.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) -> {
            var session = WorldEventSession.current(event.getLevel().isClientSide() ? ToolSide.CLIENT : ToolSide.SERVER);
            if (session != null && session.hasSubscribers()) session.entityUnloaded(event.getEntity().getStringUUID());
            if (event.getLevel().isClientSide()) {
                // Entity ids are reused: a cached appearance that outlives its entity shows up on whoever gets the id next.
                com.rheinmetal.tianshu.mc.host.ClientAppearances.forget(event.getEntity().getId());
            }
        });

        GameFactCollector serverCollector = GameFactCollector.INSTANCE;
        serverCollector.register(NeoForge.EVENT_BUS);
        com.rheinmetal.tianshu.neoforge.server.ServerToolHandler.register(NeoForge.EVENT_BUS, modEventBus, serverCollector);
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            NeoForge.EVENT_BUS.addListener(
                    (net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) -> {
                        toolCalls.onDisconnect();
                        // The next world has its own entity ids; nothing cached here may leak into it.
                        com.rheinmetal.tianshu.mc.host.ClientAppearances.clear();
                    });
            // 26.4 states entity renderers as a client registry keyed by the entity type's own id. That registry is
            // frozen long before the client-registry init event fires, so the providers go in through the same
            // deferred registration pass every other registry uses: a register for the client registry, fired by
            // ClientRegistryManager while it has the registry unfrozen. The dependent flavour keeps the renderer's
            // key equal to its entity type's, which is what the loader's bake check requires.
            var renderers = new java.util.LinkedHashMap<
                    String, net.neoforged.neoforge.client.registries.DependentDeferredRegister.EntityRenderers>();
            carriers.forEach((spec, holder) -> renderers
                    .computeIfAbsent(spec.modId(),
                            net.neoforged.neoforge.client.registries.DependentDeferredRegister::createEntityRenderers)
                    .registerRenderer(holder, BodyWalkerRenderer.provider()));
            renderers.values().forEach(register -> register.register(modEventBus));
            clientBootstrap = new NeoForgeClientBootstrap();
            // A module's settings row may want to send the player to the controls screen; the binding is a
            // Minecraft object, so opening that screen is a platform job offered through a port.
            TianshuRuntimePorts.register(ClientKeyBindings.class, new VanillaKeyBindings());
            TianshuRuntimePorts.register(LocalPlayerIdentity.class, new ClientPlayerIdentity());
            // A module that wants a key declares it here while its jar loads; the platform registers it in the
            // key-mapping event later, so the module never touches a KeyMapping.
            TianshuRuntimePorts.register(KeyBindings.class, clientBootstrap.keyBindings());
            modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, ClientConfig.SPEC);
            modEventBus.addListener(clientBootstrap::registerKeyMappings);
            modEventBus.addListener(clientBootstrap::registerReloadListeners);
            // Shader declarations are recorded while the client starts: 1.21.5 has no shader registration event left.
            clientBootstrap.registerShaders();
            // The HUD is a layer, hung above the chat layer: a HUD-wide event cannot say where a marker anchored over
            // the chat box belongs, and this line draws its HUD from a layer rather than a render event.
            // 26.4 calls the layers "hud layers" and draws them with one argument; the anchor is the same chat layer.
            modEventBus.addListener((net.neoforged.neoforge.client.event.RegisterHudLayersEvent event) ->
                    event.registerAbove(net.neoforged.neoforge.client.gui.VanillaHudLayers.CHAT,
                            net.minecraft.resources.Identifier.fromNamespaceAndPath("tianshu", "hud_layers"),
                            graphics -> {
                                java.util.function.Consumer<net.minecraft.client.gui.GuiGraphicsExtractor> renderer =
                                        com.rheinmetal.tianshu.neoforge.event.HudLayerBridge.renderer;
                                if (renderer != null) {
                                    renderer.accept(graphics);
                                }
                            }));
            modEventBus.addListener(this::clientSetup);
            // A boss bar is the player's own signal that a fight started; the client is where it is visible.
            NeoForgeBossEventWatch.register(NeoForge.EVENT_BUS);
            // Facts the client observes exactly on its own: level rebuilds and opening a container.
            new NeoForgeClientFactWatch().register(NeoForge.EVENT_BUS);
        } else {
            clientBootstrap = null;
        }
        NeoForge.EVENT_BUS.addListener(this::gameShuttingDown);
    }

    private void clientSetup(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) {
        event.enqueueWork(clientBootstrap::start);
    }

    private void gameShuttingDown(GameShuttingDownEvent event) {
        if (clientBootstrap != null) {
            clientBootstrap.shutdown();
        }
    }
}
