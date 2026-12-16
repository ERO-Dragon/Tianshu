package com.rheinmetal.tianshu.lab;

import net.fabricmc.api.ClientModInitializer;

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
    @Override
    public void onInitializeClient() {
        LabModuleRegistration.announce();
        // The channel spelling belongs to the line, so the generated helper carries the client half too.
        LabChannelRegistry.installClient();
    }
}
