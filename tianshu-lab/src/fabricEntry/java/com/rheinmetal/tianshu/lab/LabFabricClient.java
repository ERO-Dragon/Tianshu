package com.rheinmetal.tianshu.lab;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

/**
 * The client half of the bench handshake.
 *
 * <p>The server offers its hello during configuration. Receiving it means the server runs the bench; not receiving it
 * by the time the configuration phase ends means the server does not, and a client that carries a two-sided module
 * must not enter such a world. The decision is therefore made by what arrived, never by asking the loader to guess.</p>
 */
public final class LabFabricClient implements ClientModInitializer {

    /** Set by the configuration receiver; reset at the start of every connection. */
    private static volatile boolean serverHasBench;

    @Override
    public void onInitializeClient() {
        LabModuleRegistration.announce();
        ClientConfigurationConnectionEvents.INIT.register((handler, client) -> serverHasBench = false);
        ClientConfigurationNetworking.registerGlobalReceiver(LabFabricMod.Hello.TYPE, (payload, context) ->
                serverHasBench = true);
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (!serverHasBench) {
                // The listener has no disconnect of its own; the connection it holds does.
                client.getConnection().getConnection().disconnect(LabFabricMod.requiredPeer());
            }
        });
    }
}