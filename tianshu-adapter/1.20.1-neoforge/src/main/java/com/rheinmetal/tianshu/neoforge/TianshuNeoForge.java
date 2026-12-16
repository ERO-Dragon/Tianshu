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
import com.rheinmetal.tianshu.mc.host.BodyWalkerRenderer;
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
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.registries.RegistryObject;
import net.minecraftforge.registries.DeferredRegister;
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
     * The optional server component, present on every distribution.
     *
     * <p>A dedicated server always has it; a client has it because single player runs an integrated server in the
     * same process, and the same packet path has to feed those facts. Listeners only act on {@code ServerPlayer}, so
     * on a client connected to a remote server they simply never fire.</p>
     */
    private final GameFactCollector serverCollector;

    /**
     * Reads every installed mod's {@code META-INF/tianshu/body_types.json} into the platform's declaration list.
     *
     * <p>This is the registration window's only chance: entity types cannot be added afterwards, and a module is not
     * required to write loader code — a file in its jar is enough. A missing file is normal (the module declares no
     * types); a malformed one is reported rather than dropped, because a silently ignored declaration means the type
     * never exists and the symptom appears much later as "the body did not spawn".</p>
     */
    private static void collectDeclaredBodyTypes() {
        for (net.minecraftforge.forgespi.language.IModInfo info : net.minecraftforge.fml.ModList.get().getMods()) {
            try {
                java.nio.file.Path path = info.getOwningFile().getFile()
                        .findResource(EntityTypeDeclarations.RESOURCE_PATH);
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

    public TianshuNeoForge(FMLJavaModLoadingContext context) {
        IEventBus modEventBus = context.getModEventBus();
        ModContainer modContainer = context.getContainer();
        collectDeclaredBodyTypes();
        // Declared entity types must exist before the loader's registration pass; draining here is the last moment at
        // which the adapter still owns that window.
        var registers = new java.util.LinkedHashMap<String, DeferredRegister<EntityType<?>>>();
        var carriers = new java.util.LinkedHashMap<EntityTypeSpec,
                RegistryObject<EntityType<WalkerBody>>>();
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
                        .map(net.minecraftforge.forgespi.language.IModInfo::getModId)
                        .distinct()
                        .toList());
        TianshuRuntimePorts.register(ModResources.class, ModResourceFiles.over((modId, path) -> {
            var info = ModList.get().getModFileById(modId);
            return info == null ? null : info.getFile().findResource(path);
        }));
        // The one network channel is registered on both sides: whoever hosts the server component still has to know
        // how a fact is shaped, and a client has to know how to receive it.
        // The tool channel's client half; the action channel is gone - actions are server tools now.



        // The tool channel's client half. It is registered once; "available" turns on only after the server's
        // catalog arrives, so a server without the component never advertises server tools.
        ToolCallClient toolCalls = new ToolCallClient((requestId, toolId, argsJson, callerModule) ->
                com.rheinmetal.tianshu.neoforge.network.NeoForgeChannel.sendToServer(
                        new ToolCallRequestPacket(requestId, toolId, argsJson, callerModule)));
        TianshuRuntimePorts.register(ToolTransport.class, toolCalls);
        // This generation has no payload registration event: the channel is built here and locked by the loader once a
        // connection starts negotiating, so adding the messages is the mod constructor's job.
        TianshuNetwork.register(toolCalls);
        // Server-side action switches: independent of the client config, off by default. The side that registers those
        // tools applies them, including on a reload — this class is created on clients too, and a client that merely
        // loaded the server's config file must not try to flip a switch for a tool it does not have.
        // Before 1.20.5 the container has no registerConfig(Type, spec) of its own; the config is built here and added
        // to the container directly, which is the same file and the same reload path without going through the global
        // loading context.
        modContainer.addConfig(new net.minecraftforge.fml.config.ModConfig(
                net.minecraftforge.fml.config.ModConfig.Type.SERVER,
                com.rheinmetal.tianshu.neoforge.config.ServerActionConfig.SPEC, modContainer));
        // The collector is registered on both distributions: in single player the integrated server lives in this
        // same process, and "single player takes the same packet path" is a stated requirement. Its listeners only
        // act on {@code ServerPlayer}, so on a client connected to a remote server they simply never fire.
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.EntityLeaveLevelEvent event) -> {
            var session = WorldEventSession.current(event.getLevel().isClientSide() ? ToolSide.CLIENT : ToolSide.SERVER);
            if (session != null && session.hasSubscribers()) session.entityUnloaded(event.getEntity().getStringUUID());
            if (event.getLevel().isClientSide()) {
                // Entity ids are reused: a cached appearance that outlives its entity shows up on whoever gets the id next.
                com.rheinmetal.tianshu.mc.host.ClientAppearances.forget(event.getEntity().getId());
            }
        });

        serverCollector = new GameFactCollector();
        serverCollector.register(MinecraftForge.EVENT_BUS);
        com.rheinmetal.tianshu.neoforge.server.ServerToolHandler.register(MinecraftForge.EVENT_BUS, modEventBus, serverCollector);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            MinecraftForge.EVENT_BUS.addListener(
                    (net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) -> {
                        toolCalls.onDisconnect();
                        // The next world has its own entity ids; nothing cached here may leak into it.
                        com.rheinmetal.tianshu.mc.host.ClientAppearances.clear();
                    });
            modEventBus.addListener((net.minecraftforge.client.event.EntityRenderersEvent.RegisterRenderers event) ->
                    BodyCarriers.types().forEach(type -> event.registerEntityRenderer(type, BodyWalkerRenderer.provider())));
            clientBootstrap = new NeoForgeClientBootstrap();
            // A module's settings row may want to send the player to the controls screen; the binding is a
            // Minecraft object, so opening that screen is a platform job offered through a port.
            TianshuRuntimePorts.register(ClientKeyBindings.class, new VanillaKeyBindings());
            TianshuRuntimePorts.register(LocalPlayerIdentity.class, new ClientPlayerIdentity());
            // A module that wants a key declares it here while its jar loads; the platform registers it in the
            // key-mapping event later, so the module never touches a KeyMapping.
            TianshuRuntimePorts.register(KeyBindings.class, clientBootstrap.keyBindings());
            modContainer.addConfig(new net.minecraftforge.fml.config.ModConfig(
                    net.minecraftforge.fml.config.ModConfig.Type.CLIENT, ClientConfig.SPEC, modContainer));
            modEventBus.addListener(clientBootstrap::registerKeyMappings);
            modEventBus.addListener(clientBootstrap::registerReloadListeners);
            modEventBus.addListener(clientBootstrap::registerShaders);
            modEventBus.addListener(this::clientSetup);
            // A boss bar is the player's own signal that a fight started; the client is where it is visible.
            NeoForgeBossEventWatch.register(MinecraftForge.EVENT_BUS);
            // Facts the client observes exactly on its own: level rebuilds and opening a container.
            new NeoForgeClientFactWatch().register(MinecraftForge.EVENT_BUS);
        } else {
            clientBootstrap = null;
        }
        MinecraftForge.EVENT_BUS.addListener(this::gameShuttingDown);
    }

    private void clientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        event.enqueueWork(clientBootstrap::start);
    }

    private void gameShuttingDown(GameShuttingDownEvent event) {
        if (clientBootstrap != null) {
            clientBootstrap.shutdown();
        }
    }
}
