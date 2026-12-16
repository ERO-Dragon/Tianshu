package com.rheinmetal.tianshu.lab;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(LabModuleRegistration.MOD_ID)
public final class LabNeoForgeMod {
    public LabNeoForgeMod(IEventBus modBus) {
        // Required, not optional: a peer without the bench fails the channel comparison during configuration, which is
        // how NeoForge expresses "this module has to be on both sides".
        // The registration call is generated per adapter line: 1.21 wants one handler per direction, and the lines
        // below it only accept the single-handler form.
        modBus.addListener(LabConfigurationChannel::register);
        // The bench's capabilities exist in every process that loads the bench, including a dedicated server: the
        // tools run on the authoritative side, and a client only ever asks for them over the tool channel.
        com.rheinmetal.tianshu.lab.tool.LabTools.register();
        // The announce belongs to the client, which is where Fabric puts the same call: a ClientModInitializer is
        // structurally client-only, and this event is its NeoForge counterpart. 21.10 turned the distribution into an
        // accessor with a different receiver per loader version, and this one class is compiled by every adapter line,
        // so the client-most event carries the distinction that a direct lookup no longer can.
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) ->
                LabModuleRegistration.announce());
    }
}
