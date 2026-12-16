package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.assembly.ClientKeyBindings;
import com.rheinmetal.tianshu.api.assembly.LocalPlayerIdentity;
import com.rheinmetal.tianshu.api.assembly.KeyBindings;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.mc.event.NamedObjectReloadListener;
import com.rheinmetal.tianshu.mc.ui.VanillaKeyBindings;
import com.rheinmetal.tianshu.mc.host.ClientPlayerIdentity;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.PreparableReloadListener.PreparationBarrier;
import net.minecraft.server.packs.resources.PreparableReloadListener.SharedState;
import net.minecraft.resources.Identifier;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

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
        // Before the game builds its HUD: that is when the layered registration event fires.
        FabricClientEvents.registerLayeredHud();
        for (var type : com.rheinmetal.tianshu.mc.body.BodyCarriers.types()) {
            // 26.4 states entity renderers as a client registry whose keys are the entity type's own id, and Fabric's
            // registry wrapper is gone: the provider is registered where the game reads it from.
            net.minecraft.resources.Identifier id =
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type);
            net.minecraft.client.renderer.entity.EntityRendererProvider<com.rheinmetal.tianshu.mc.body.WalkerBody> renderer =
                    FabricBodyWalkerRenderer.provider();
            net.minecraft.core.Registry.register(
                    net.minecraft.client.core.registries.BuiltInClientRegistries.ENTITY_RENDERER,
                    net.minecraft.resources.ResourceKey.create(
                            net.minecraft.client.core.registries.ClientRegistries.ENTITY_RENDERER, id),
                    renderer);
        }
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (TianshuFabric.toolClient() != null) {
                TianshuFabric.toolClient().onDisconnect();
            }
        });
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
        // Shader programs are data in 1.21.2; naming the declarations is all the client side has left to do.
        FabricShaders.register();
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(identifiable("named_objects", bootstrap.reloadListener()));
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> bootstrap.start());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> bootstrap.shutdown());
    }

    /** Names a shared reload listener for Fabric, which requires an id to order and deduplicate listeners. */
    private static IdentifiableResourceReloadListener identifiable(String path, PreparableReloadListener delegate) {
        Identifier id = Identifier.fromNamespaceAndPath(com.rheinmetal.tianshu.api.ModIdentity.MOD_ID, path);
        return new IdentifiableResourceReloadListener() {
            @Override
            public Identifier getFabricId() {
                return id;
            }

            @Override
            public CompletableFuture<Void> reload(
                    SharedState sharedState,
                    Executor backgroundExecutor,
                    PreparationBarrier barrier,
                    Executor gameExecutor) {
                return delegate.reload(sharedState, backgroundExecutor, barrier, gameExecutor);
            }
        };
    }

}
