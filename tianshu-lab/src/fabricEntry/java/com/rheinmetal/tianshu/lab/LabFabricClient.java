package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.fabric.ClientConnectionAccess;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;

/**
 * The client half of the bench handshake.
 *
 * <p>A client carrying the bench says hello during configuration and remembers whether the server said it back. The
 * answer arrives before the configuration phase ends, so the decision to refuse is made there: a server without the
 * bench never answers, and the client closes the connection itself with a reason that names what is missing. Doing
 * this in a play-phase event would already be too late — the player would exist in the world and every other module's
 * join logic would have run.</p>
 *
 * <p>Showing the screen is not enough: at {@code READY} the play listener is already under construction, so
 * {@code onDisconnect} leaves the handshake running. The Fabric adapter exposes the active connection through a
 * mapped accessor, and this listener closes it before displaying the reason.</p>
 */
public final class LabFabricClient implements ClientModInitializer {
    private static volatile boolean serverHasBench;

    @Override
    public void onInitializeClient() {
        LabModuleRegistration.announce();
        ClientConfigurationConnectionEvents.INIT.register((handler, client) -> serverHasBench = false);
        LabChannelRegistry.registerClient(() -> serverHasBench = true);
        ClientConfigurationConnectionEvents.READY.register((handler, client) -> {
            if (serverHasBench) {
                return;
            }
            if (!(handler instanceof ClientConnectionAccess access)) {
                throw new IllegalStateException("Fabric client connection accessor was not applied");
            }
            var reason = LabFabricMod.requiredPeer();
            access.tianshu$getConnection().disconnect(reason);
            LabDisconnect.report(handler, reason);
        });
    }
}
