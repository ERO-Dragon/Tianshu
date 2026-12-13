package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.event.ClientEvents;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudLayerRegistrationCallback;
import net.fabricmc.fabric.api.client.rendering.v1.IdentifiedLayer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;

/**
 * Fabric's delivery of the events; the decisions live in {@link ClientEvents}.
 *
 * <p>Every callback here is one loader fact turned into one shared call. The one gap is the player-clone callback:
 * Fabric has no equivalent, and the shared layer already refreshes a stale world identity on the next tick, so
 * the world facts follow the player rather than the event.</p>
 */
final class FabricClientEvents {

    /**
     * The one shared renderer, published for the layered HUD registration.
     *
     * <p>That registration has to happen before the game builds its HUD (see {@link #registerLayeredHud()}), which is
     * earlier than {@link #register(ClientEvents)}; the layer reads this when it draws.</p>
     */
    static volatile ClientEvents HUD = null;

    /**
     * Hangs the platform HUD above the chat layer.
     *
     * <p>`HudRenderCallback` fires at the tail of `InGameHud.render`, and the chat overlay is drawn after that, so a
     * marker anchored over the chat box used to be painted underneath the chat background. This API exists to say
     * where a layer belongs in that order, and the registration event fires while the HUD is being constructed, so it
     * must run from the client initializer rather than from the later bootstrap.</p>
     */
    static void registerLayeredHud() {
        HudLayerRegistrationCallback.EVENT.register(drawer ->
                drawer.attachLayerAfter(IdentifiedLayer.CHAT,
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("tianshu", "hud_layers"),
                        (net.minecraft.client.gui.LayeredDraw.Layer) (guiGraphics, tickCounter) -> {
                            ClientEvents events = HUD;
                            if (events != null) {
                                events.onRenderGui(guiGraphics);
                            }
                        }));
    }

    static void register(ClientEvents events) {
        HUD = events;
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> events.onWorldLogin());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> events.onWorldLogout());
        ClientTickEvents.END_CLIENT_TICK.register(client -> events.onClientTick());
        // AFTER_INIT runs once the screen has built its widgets, which is exactly what the pause-menu slot needs.
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) ->
                events.onScreenInit(screen, widget -> FabricScreens.add(screen, widget)));
        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, params, receptionTimestamp) ->
                events.onChatMessage(
                        message.getString(),
                        sender == null ? "" : sender.getId().toString(),
                        params == null ? "" : params.name().getString()));
    }

    private FabricClientEvents() {
    }
}
