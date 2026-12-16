package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.client.tool.ToolCallClient;
import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.mc.event.WorldEventHooks;
import com.rheinmetal.tianshu.mc.host.ClientAppearances;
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

import java.util.function.BiConsumer;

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
        fromServer(registrar, GameFactBatchPacket.ID, GameFactBatchPacket::read, (player, packet) ->
                packet.toEvents(player.getStringUUID()).forEach(WorldEventHooks::publish));
        fromServer(registrar, ToolCallResultPacket.ID, ToolCallResultPacket::read, (player, packet) ->
                tools.receiveResult(packet.requestId(), packet.ok(), packet.valueJson(), packet.errorCode(), packet.message()));
        fromServer(registrar, ToolCatalogPacket.ID, ToolCatalogPacket::read, (player, packet) ->
                tools.receiveCatalog(packet.tools()));
        fromServer(registrar, AppearancePacket.ID, AppearancePacket::read, (player, packet) ->
                ClientAppearances.accept(packet));
        fromClient(registrar, AppearanceRequestPacket.ID, AppearanceRequestPacket::read, (viewer, packet) -> {
            var carrier = viewer.level().getEntity(packet.entityId());
            BodyRuntime.current().ifPresent(bodies -> bodies.sendAppearanceOf(carrier, viewer));
        });
        fromClient(registrar, ToolCallRequestPacket.ID, ToolCallRequestPacket::read, ServerToolHandler::handle);
    }

    /** NeoForge 20.4 dispatches on Netty. Resolve the live player on the game thread for this channel only. */
    private static <P extends Packet> void fromServer(IPayloadRegistrar registrar, ResourceLocation id,
                                                       FriendlyByteBuf.Reader<P> reader, BiConsumer<Player, P> receive) {
        registrar.play(id, wrapped(reader), builder -> builder.server(IPlayPayloadHandler.noop())
                .client((payload, context) -> {
                    var channel = context.channelHandlerContext().channel();
                    context.workHandler().execute(() -> {
                        Player player = Client.currentPlayer(channel);
                        if (player != null) {
                            receive.accept(player, payload.packet());
                        }
                    });
                }));
    }

    private static <P extends Packet> void fromClient(IPayloadRegistrar registrar, ResourceLocation id,
                                                       FriendlyByteBuf.Reader<P> reader, BiConsumer<ServerPlayer, P> receive) {
        registrar.play(id, wrapped(reader), builder -> builder.client(IPlayPayloadHandler.noop())
                .server((payload, context) -> {
                    var channel = context.channelHandlerContext().channel();
                    context.workHandler().execute(() -> {
                        if (!(context.player().orElse(null) instanceof ServerPlayer source)) {
                            return;
                        }
                        var connection = source.connection;
                        if (connection == null || connection.getConnection().channel() != channel
                                || !connection.isAcceptingMessages()) {
                            return;
                        }
                        ServerPlayer current = connection.getPlayer();
                        if (current.server.getPlayerList().getPlayer(current.getUUID()) == current) {
                            receive.accept(current, payload.packet());
                        }
                    });
                }));
    }

    private static <P extends Packet> FriendlyByteBuf.Reader<TianshuPayload<P>> wrapped(FriendlyByteBuf.Reader<P> reader) {
        return buffer -> new TianshuPayload<>(reader.apply(buffer));
    }

    /** Keeps client classes out of dedicated server registration. */
    private static final class Client {
        static Player currentPlayer(io.netty.channel.Channel channel) {
            var client = net.minecraft.client.Minecraft.getInstance();
            var connection = client.getConnection();
            if (connection == null || connection.getConnection().channel() != channel || !connection.isAcceptingMessages()) {
                return null;
            }
            return client.player;
        }
    }
}
