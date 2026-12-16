package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.assembly.ClientKeyBindings;
import com.rheinmetal.tianshu.api.assembly.LocalPlayerIdentity;
import com.rheinmetal.tianshu.api.assembly.KeyBindings;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.mc.event.WorldEventHooks;
import com.rheinmetal.tianshu.mc.host.ClientAppearances;
import com.rheinmetal.tianshu.mc.network.AppearancePacket;
import com.rheinmetal.tianshu.mc.network.GameFactBatchPacket;
import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.network.ToolCallResultPacket;
import com.rheinmetal.tianshu.mc.network.ToolCatalogPacket;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.mc.ui.VanillaKeyBindings;
import com.rheinmetal.tianshu.mc.host.BodyWalkerRenderer;
import com.rheinmetal.tianshu.mc.host.ClientPlayerIdentity;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.FriendlyByteBuf;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.resources.ResourceLocation;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/**
 * The Fabric client entry point.
 *
 * <p>Everything registered here is a loader hook whose timing matters: keys must exist during client init, the
 * reload listener must be in place before the first resource load, and the session itself is built once the client
 * is ready. The assembly lives in {@link FabricClientBootstrap}.</p>
 */
public final class TianshuFabricClient implements ClientModInitializer {

    private static FabricClientBootstrap bootstrap;

    @Override
    public void onInitializeClient() {
        bootstrap = new FabricClientBootstrap();
        for (var type : com.rheinmetal.tianshu.mc.body.BodyCarriers.types()) {
            net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry.register(type, BodyWalkerRenderer.provider());
        }
        registerClientReceivers();
        // A module's settings row may want to send the player to the controls screen; the binding is a Minecraft
        // object, so opening that screen is a platform job offered through a port.
        TianshuRuntimePorts.register(ClientKeyBindings.class, new VanillaKeyBindings());
        TianshuRuntimePorts.register(LocalPlayerIdentity.class, new ClientPlayerIdentity());
        // A module that wants a key declares it here while its jar loads; the platform registers it below, so the
        // module never touches a KeyMapping.
        TianshuRuntimePorts.register(KeyBindings.class, bootstrap.keyBindings());
        bootstrap.registerKeyMappings();
        // Client-observed world facts: only what Fabric notifies natively (a container screen opening).
        FabricClientFactWatch.register();
        CoreShaderRegistrationCallback.EVENT.register(FabricShaders::register);
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(identifiable("named_objects", bootstrap.reloadListener()));
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> bootstrap.start());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> bootstrap.shutdown());
    }

    private static void registerClientReceivers() {
        var tools = TianshuFabric.toolClient();
        ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            var session = WorldEventSession.current(ToolSide.CLIENT);
            if (session != null && session.hasSubscribers()) session.entityUnloaded(entity.getStringUUID());
            ClientAppearances.forget(entity.getId());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            tools.onDisconnect();
            ClientAppearances.clear();
        });
        receiveFromServer(GameFactBatchPacket.ID, GameFactBatchPacket::read, (player, packet) ->
                packet.toEvents(player.getStringUUID()).forEach(WorldEventHooks::publish));
        receiveFromServer(ToolCallResultPacket.ID, ToolCallResultPacket::read, (player, packet) ->
                tools.receiveResult(packet.requestId(), packet.ok(), packet.valueJson(), packet.errorCode(), packet.message()));
        receiveFromServer(ToolCatalogPacket.ID, ToolCatalogPacket::read, (player, packet) ->
                tools.receiveCatalog(packet.tools()));
        receiveFromServer(AppearancePacket.ID, AppearancePacket::read, (player, packet) ->
                ClientAppearances.accept(packet));
    }

    /** Raw channel handlers run on the network thread. A queued packet belongs to the original play connection. */
    private static <P extends Packet> void receiveFromServer(ResourceLocation id, FriendlyByteBuf.Reader<P> reader,
                                                             BiConsumer<LocalPlayer, P> receive) {
        ClientPlayNetworking.registerGlobalReceiver(id, (client, handler, buffer, sender) -> {
            P packet = reader.apply(buffer);
            client.execute(() -> {
                if (client.player != null && client.getConnection() == handler && handler.isAcceptingMessages()) {
                    receive.accept(client.player, packet);
                }
            });
        });
    }

    /** Names a shared reload listener for Fabric, which requires an id to order and deduplicate listeners. */
    private static IdentifiableResourceReloadListener identifiable(String path, PreparableReloadListener delegate) {
        ResourceLocation id = new ResourceLocation(com.rheinmetal.tianshu.api.ModIdentity.MOD_ID, path);
        return new IdentifiableResourceReloadListener() {
            @Override
            public ResourceLocation getFabricId() {
                return id;
            }

            @Override
            public CompletableFuture<Void> reload(
                    PreparationBarrier barrier,
                    ResourceManager resourceManager,
                    ProfilerFiller prepareProfiler,
                    ProfilerFiller applyProfiler,
                    Executor backgroundExecutor,
                    Executor gameExecutor) {
                return delegate.reload(barrier, resourceManager, prepareProfiler, applyProfiler,
                        backgroundExecutor, gameExecutor);
            }
        };
    }

}
