package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.client.tool.ToolCallClient;
import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.mc.event.WorldEventHooks;
import com.rheinmetal.tianshu.mc.network.AppearancePacket;
import com.rheinmetal.tianshu.mc.network.AppearanceRequestPacket;
import com.rheinmetal.tianshu.mc.network.GameFactBatchPacket;
import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import com.rheinmetal.tianshu.mc.network.ToolCallResultPacket;
import com.rheinmetal.tianshu.mc.network.ToolCatalogPacket;
import com.rheinmetal.tianshu.neoforge.server.ServerToolHandler;
import com.rheinmetal.tianshu.protocol.ProtocolWireVersion;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlerEvent;
import net.neoforged.neoforge.network.handling.IPlayPayloadHandler;
import net.neoforged.neoforge.network.registration.IPayloadRegistrar;

/**
 * The one set of channels Tianshu owns.
 *
 * <p>Two directions: the server component sends facts and tool replies to a client, and a client sends whitelisted
 * requests to the server component. There is no generic client payload, so a client cannot feed itself authoritative
 * facts or invent an action outside the handler's switch, and these channels are offered to no other mod.</p>
 *
 * <p>Every registration goes through the same wrapper: the shared layer's packet is the body, {@link TianshuPayload} is
 * the envelope this era's registrar insists on, and the handler unwraps it. The shared packet stays free of loader
 * types, which is what lets the Fabric adapter register the same bytes as a plain channel.</p>
 */
public final class TianshuNetwork {

    private TianshuNetwork() {
    }

    /** The protocol version currently on the wire; also reported in the session summary. */
    public static String protocolVersion() {
        return ProtocolWireVersion.VERSION;
    }

    public static void register(RegisterPayloadHandlerEvent event, ToolCallClient tools) {
        // One registrar for every channel: a connection negotiates a single version, so splitting the catalogue onto a
        // newer one than the rest gave the server a channel it was allowed to name and a payload it could never put on
        // that connection. All Ferry channels are optional, so a peer without them keeps working.
        // The registrar refuses a payload whose id is outside the namespace it was given, so the namespace is the
        // one the shared packets are named under rather than a second spelling here.
        IPayloadRegistrar registrar = event.registrar(ModIdentity.MOD_ID)
                .versioned(ProtocolWireVersion.VERSION)
                .optional();
        // One enqueue keeps a batch atomic with respect to other client work: consumers see the facts in the order the
        // server produced them, not interleaved with another packet.
        fromServer(registrar, GameFactBatchPacket.ID, GameFactBatchPacket::read, (payload, context) -> {
            if (!(payload.packet() instanceof GameFactBatchPacket packet)) {
                return;
            }
            var events = packet.toEvents(context.player().map(Player::getStringUUID).orElse(""));
            if (events.isEmpty()) {
                return;
            }
            context.workHandler().execute(() -> events.forEach(WorldEventHooks::publish));
        });
        fromServer(registrar, ToolCallResultPacket.ID, ToolCallResultPacket::read, (payload, context) -> {
            if (!(payload.packet() instanceof ToolCallResultPacket packet)) {
                return;
            }
            context.workHandler().execute(() -> tools.receiveResult(packet.requestId(), packet.ok(),
                    packet.valueJson(), packet.errorCode(), packet.message()));
        });
        fromServer(registrar, ToolCatalogPacket.ID, ToolCatalogPacket::read, (payload, context) -> {
            if (!(payload.packet() instanceof ToolCatalogPacket packet)) {
                return;
            }
            context.workHandler().execute(() -> tools.receiveCatalog(packet.tools()));
        });
        fromServer(registrar, AppearancePacket.ID, AppearancePacket::read, (payload, context) -> {
            if (!(payload.packet() instanceof AppearancePacket packet)) {
                return;
            }
            context.workHandler().execute(() -> com.rheinmetal.tianshu.mc.host.ClientAppearances.accept(packet));
        });
        // A client that cannot draw a body yet asks; the answer is the same packet the broadcast would have sent.
        fromClient(registrar, AppearanceRequestPacket.ID, AppearanceRequestPacket::read, (payload, context) -> {
            if (!(payload.packet() instanceof AppearanceRequestPacket packet)) {
                return;
            }
            context.workHandler().execute(() -> {
                if (context.player().orElse(null) instanceof ServerPlayer viewer) {
                    var carrier = viewer.level().getEntity(packet.entityId());
                    com.rheinmetal.tianshu.mc.body.BodyRuntime.current()
                            .ifPresent(bodies -> bodies.sendAppearanceOf(carrier, viewer));
                }
            });
        });
        fromClient(registrar, ToolCallRequestPacket.ID, ToolCallRequestPacket::read, (payload, context) -> {
            if (payload.packet() instanceof ToolCallRequestPacket packet) {
                ServerToolHandler.handle(packet, context);
            }
        });
    }

    /** A packet only a server sends: the client half gets the handler, the server half stays silent. */
    private static void fromServer(IPayloadRegistrar registrar, ResourceLocation id, FriendlyByteBuf.Reader<? extends Packet> reader,
                                   IPlayPayloadHandler<TianshuPayload> handler) {
        registrar.play(id, wrapped(reader), builder -> builder.client(handler).server(IPlayPayloadHandler.noop()));
    }

    /** A packet only a client sends: the server half gets the handler, the client half stays silent. */
    private static void fromClient(IPayloadRegistrar registrar, ResourceLocation id, FriendlyByteBuf.Reader<? extends Packet> reader,
                                   IPlayPayloadHandler<TianshuPayload> handler) {
        registrar.play(id, wrapped(reader), builder -> builder.server(handler).client(IPlayPayloadHandler.noop()));
    }

    /** The envelope's reader: the registered reader fills the body, the envelope carries it. */
    private static FriendlyByteBuf.Reader<TianshuPayload> wrapped(FriendlyByteBuf.Reader<? extends Packet> reader) {
        // This era's reader is a Function, not a named method.
        return buffer -> new TianshuPayload(reader.apply(buffer));
    }
}
