package com.rheinmetal.tianshu.lab;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * The bench's configuration-phase handshake on Fabric.
 *
 * <p>Fabric has no way to declare "this module must be on both sides", so the module says it itself. During the
 * configuration phase the server offers a packet that only this module knows: a peer carrying the bench receives it,
 * and a peer without it cannot, which is what the {@code canSend} test reports — the connection is refused before the
 * world is entered instead of failing later on content the other side does not have.</p>
 *
 * <p>NeoForge reaches the same decision from the loader side: its payload is registered without {@code .optional()},
 * so a one-sided install fails the channel comparison during configuration.</p>
 */
public final class LabFabricMod implements ModInitializer {

    record Hello() implements CustomPacketPayload {
        // The id keeps the mod's own namespace: NeoForge refuses a payload registered outside it, so the type has to be
        // the real one, and its name moved between lines. LabChannelIds resolves it instead of spelling it.
        static final Type<Hello> TYPE = channelType();
        static final StreamCodec<FriendlyByteBuf, Hello> CODEC = StreamCodec.unit(new Hello());

        @Override
        public Type<Hello> type() {
            return TYPE;
        }

        @SuppressWarnings("unchecked")
        private static Type<Hello> channelType() {
            try {
                return (Type<Hello>) Type.class.getConstructor(LabChannelIds.idType())
                        .newInstance(LabChannelIds.id(LabModuleRegistration.MOD_ID, "hello"));
            } catch (ReflectiveOperationException moved) {
                throw new IllegalStateException("payload id type moved on this line", moved);
            }
        }
    }

    static Component requiredPeer() {
        // The receiver may not carry the bench at all, so there is no translation to look up on that side: the key is
        // for installations that do have it, and the fallback is what a client without the mod actually reads.
        return Component.translatableWithFallback("tianshu.lab.disconnect.peer_missing",
                "This client runs Tianshu Lab but this server does not: install the bench on both sides, or "
                        + "remove it here.");
    }

    /** Said by a server that carries the bench to a client that does not. */
    static Component requiredClient() {
        return Component.translatableWithFallback("tianshu.lab.disconnect.client_missing",
                "This server runs Tianshu Lab, which also has to be installed on the client.");
    }

    @Override
    public void onInitialize() {
        com.rheinmetal.tianshu.lab.tool.LabTools.register();
        PayloadTypeRegistry.configurationS2C().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.configurationC2S().register(Hello.TYPE, Hello.CODEC);
        // A bench server takes the client's hello and needs nothing else from it; the packet carries identity only.
        ServerConfigurationNetworking.registerGlobalReceiver(Hello.TYPE, (payload, context) -> {});
        ServerConfigurationConnectionEvents.CONFIGURE.register((handler, server) -> {
            // The peer's answer to "can you take this payload" is the whole check: it is asked after the client has
            // sent its own payload registrations, so a client carrying the bench always passes.
            if (!ServerConfigurationNetworking.canSend(handler, Hello.TYPE)) {
                handler.disconnect(requiredClient());
                return;
            }
            ServerConfigurationNetworking.send(handler, new Hello());
        });
    }
}