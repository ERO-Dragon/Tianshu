package com.rheinmetal.tianshu.neoforge.event;

import com.rheinmetal.tianshu.mc.event.ClientWorldFacts;
import net.minecraft.client.Minecraft;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;

public final class NeoForgeClientFactWatch {
    public void register(IEventBus gameBus) {
        ClientWorldFacts facts = new ClientWorldFacts();
        gameBus.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) {
                facts.tick(Minecraft.getInstance());
            }
        });
        gameBus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> facts.reset());
    }
}
