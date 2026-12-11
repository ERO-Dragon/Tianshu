package com.rheinmetal.tianshu.lab;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.minecraft.network.DisconnectionDetails;

/**
 * The client half of the bench handshake.
 *
 * <p>A client carrying the bench says hello during configuration and remembers whether the server said it back. The
 * answer arrives before the configuration phase ends, so the decision to refuse is made there: a server without the
 * bench never answers, and the client closes the connection itself with a reason that names what is missing. Doing
 * this in a play-phase event would already be too late — the player would exist in the world and every other module's
 * join logic would have run.</p>
 */
public final class LabFabricClient implements ClientModInitializer {

    /** Set by the configuration receiver; reset at the start of every configuration phase. */
    private static volatile boolean serverHasBench;

    @Override
    public void onInitializeClient() {
        LabModuleRegistration.announce();
        ClientConfigurationConnectionEvents.START.register((handler, client) -> {
            serverHasBench = false;
            // Sent whether or not the server advertises the payload: a bench server takes it, and a server without
            // the bench has no idea what it is.
            ClientConfigurationNetworking.send(new LabFabricMod.Hello());
        });
        ClientConfigurationNetworking.registerGlobalReceiver(LabFabricMod.Hello.TYPE, (payload, context) ->
                serverHasBench = true);
        ClientConfigurationConnectionEvents.READY.register((handler, client) -> {
            if (!serverHasBench) {
                handler.onDisconnect(new DisconnectionDetails(LabFabricMod.requiredPeer()));
            }
        });
    }
}