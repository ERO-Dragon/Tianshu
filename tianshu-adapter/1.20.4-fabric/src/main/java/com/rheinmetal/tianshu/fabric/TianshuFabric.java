package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.entity.EntityTypeDeclarations;
import com.rheinmetal.tianshu.api.entity.EntityTypeSpec;
import com.rheinmetal.tianshu.api.entity.EntityTypes;
import com.rheinmetal.tianshu.mc.body.BodyCarriers;
import com.rheinmetal.tianshu.mc.body.WalkerBody;
import com.rheinmetal.tianshu.api.assembly.InstalledModIds;
import com.rheinmetal.tianshu.api.assembly.InstalledMods;
import com.rheinmetal.tianshu.api.assembly.ModResources;
import com.rheinmetal.tianshu.mc.resource.ModResourceFiles;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.mc.network.AppearanceRequestPacket;
import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.client.tool.ToolCallClient;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import com.rheinmetal.tianshu.api.tool.ToolTransport;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.BiConsumer;

/**
 * The Fabric entry point, loaded on both sides.
 *
 * <p>Two jobs belong here rather than to the client initializer: answering "is that mod installed?" — which every
 * module asks before it touches an optional partner — and registering the one network channel, which has to be
 * known before any world connects.</p>
 *
 * <p>The optional server component is {@link FabricGameFactCollector} plus {@link FabricActionExecution}: it
 * collects this loader's server facts and answers action requests, off by default and operator-only. The action
 * channel is registered on the client too, so a module can request an action and receive the honest
 * {@code FAILED} answer instead of a promise the platform cannot keep.</p>
 */
public final class TianshuFabric implements ModInitializer {

    /** The wire protocol epoch, matching the NeoForge adapter's channel version. */
    public static final String PROTOCOL_VERSION = ProtocolWireVersion.VERSION;

    /** The tool channel client: only on the client distribution. */
    private static ToolCallClient toolClient;

    public static ToolCallClient toolClient() {
        return toolClient;
    }

    /**
     * Registers the body types every installed mod declares in {@code META-INF/tianshu/body_types.json}.
     *
     * <p>A module needs no loader code for this: a file in its jar is the whole contract. A missing file is normal; a
     * malformed one is reported, because a silently ignored declaration means the type never exists and the symptom
     * appears much later as "the body did not spawn".</p>
     */
    private static void registerDeclaredBodyTypes() {
        for (net.fabricmc.loader.api.ModContainer container : FabricLoader.getInstance().getAllMods()) {
            try {
                java.util.Optional<java.nio.file.Path> declared =
                        container.findPath(EntityTypeDeclarations.RESOURCE_PATH);
                if (declared.isEmpty() || !java.nio.file.Files.isRegularFile(declared.get())) {
                    continue;
                }
                String json = java.nio.file.Files.readString(declared.get(),
                        java.nio.charset.StandardCharsets.UTF_8);
                for (EntityTypeSpec spec
                        : EntityTypeDeclarations
                        .parse(container.getMetadata().getId(), json)) {
                    EntityTypes.declare(spec);
                }
            } catch (RuntimeException | java.io.IOException failure) {
                LogSink.SYSTEM.warn("body.type_declarations.invalid mod=" + container.getMetadata().getId(), failure);
            }
        }
        for (var spec : BodyCarriers.registrationTypes(EntityTypes.drainForRegistration())) {
            var type = Registry.register(BuiltInRegistries.ENTITY_TYPE, spec.id(), BodyCarriers.createType(spec));
            BodyCarriers.track(spec, type);
            FabricDefaultAttributeRegistry.register(type, WalkerBody.createAttributes());
        }
    }

    @Override
    public void onInitialize() {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            var session = WorldEventSession.current(ToolSide.SERVER);
            if (session != null && session.hasSubscribers()) session.entityUnloaded(entity.getStringUUID());
        });
        registerDeclaredBodyTypes();
        // Modules are platform-free: the only sane answer to "is it there?" has to come from here.
        TianshuRuntimePorts.register(InstalledMods.class,
                modId -> modId != null && !modId.isBlank() && FabricLoader.getInstance().isModLoaded(modId));
        // A module that reads partner content (guides, data files) cannot open a jar itself: it enumerates the
        // mods and asks for resource paths through this port. Nothing here knows what the content means.
        TianshuRuntimePorts.register(InstalledModIds.class,
                () -> FabricLoader.getInstance().getAllMods().stream()
                        .map(container -> container.getMetadata().getId())
                        .toList());
        TianshuRuntimePorts.register(ModResources.class, ModResourceFiles.over((modId, path) ->
                FabricLoader.getInstance().getModContainer(modId)
                        .flatMap(container -> container.findPath(path))
                        .orElse(null)));
        receiveFromClient(AppearanceRequestPacket.ID, AppearanceRequestPacket::read, (viewer, packet) -> {
            var carrier = viewer.level().getEntity(packet.entityId());
            BodyRuntime.current().ifPresent(bodies -> bodies.sendAppearanceOf(carrier, viewer));
        });
        receiveFromClient(ToolCallRequestPacket.ID, ToolCallRequestPacket::read, FabricServerToolHandler::handle);
        // A dedicated server has no client classes to touch: everything that names one lives in the client branch.
        if (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType()
                == net.fabricmc.api.EnvType.CLIENT) {
            toolClient = new ToolCallClient((requestId, toolId, argsJson, callerModule) ->
                    ClientPlayNetworking.send(ToolCallRequestPacket.ID,
                            com.rheinmetal.tianshu.mc.network.Wire.buffer(
                                    new ToolCallRequestPacket(requestId, toolId, argsJson, callerModule))));
            TianshuRuntimePorts.register(ToolTransport.class, toolClient);
        }
        // The optional server component: present on every distribution, listens only to server events, and sends
        // only to a client that registered the channel.
        var facts = new FabricGameFactCollector();
        facts.register();
        // The action channel's server half: off by default, one switch per action, operator-only, idempotent.
        FabricServerActionConfig.load(net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir());
        FabricServerToolHandler.register(facts);
    }

    /** Decode while the buffer is valid. Resolve the current player after switching to the server thread. */
    private static <P extends Packet> void receiveFromClient(ResourceLocation id, FriendlyByteBuf.Reader<P> reader,
                                                             BiConsumer<ServerPlayer, P> receive) {
        ServerPlayNetworking.registerGlobalReceiver(id, (server, player, handler, buffer, sender) -> {
            P packet = reader.apply(buffer);
            server.execute(() -> {
                ServerPlayer current = handler.getPlayer();
                if (handler.isAcceptingMessages() && server.getPlayerList().getPlayer(current.getUUID()) == current) {
                    receive.accept(current, packet);
                }
            });
        });
    }
}
