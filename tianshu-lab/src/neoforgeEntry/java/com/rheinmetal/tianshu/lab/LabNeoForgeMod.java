package com.rheinmetal.tianshu.lab;

import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@Mod(LabModuleRegistration.MOD_ID)
public final class LabNeoForgeMod {
    private record Hello() implements CustomPacketPayload {
        static final Type<Hello> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(LabModuleRegistration.MOD_ID, "hello"));

        @Override
        public Type<Hello> type() {
            return TYPE;
        }
    }

    public LabNeoForgeMod(IEventBus modBus) {
        // Required, not optional: a peer without the bench fails the channel comparison during configuration, which is
        // how NeoForge expresses "this module has to be on both sides".
        // Both handlers are spelled out: the single-handler overload fills only the serverbound slot and leaves the
        // clientbound one null, and this loader rejects a clientbound payload that no handler answers.
        modBus.addListener((RegisterPayloadHandlersEvent event) ->
                event.registrar("1").configurationBidirectional(Hello.TYPE,
                        StreamCodec.unit(new Hello()), (payload, context) -> { }, (payload, context) -> { }));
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