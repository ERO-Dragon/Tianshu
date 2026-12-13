package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.event.ClientWorldFacts;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

final class FabricClientFactWatch {
    private FabricClientFactWatch() {
    }

    static void register() {
        ClientWorldFacts facts = new ClientWorldFacts();
        ClientTickEvents.END_CLIENT_TICK.register(facts::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> facts.reset());
    }
}
