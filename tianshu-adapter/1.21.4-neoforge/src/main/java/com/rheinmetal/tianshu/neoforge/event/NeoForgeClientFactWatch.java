package com.rheinmetal.tianshu.neoforge.event;

import com.rheinmetal.tianshu.mc.event.ClientWorldFacts;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

public final class NeoForgeClientFactWatch {
    public void register(IEventBus gameBus) {
        ClientWorldFacts facts = new ClientWorldFacts();
        gameBus.addListener((ClientTickEvent.Post event) -> facts.tick(Minecraft.getInstance()));
        gameBus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> facts.reset());
    }
}
