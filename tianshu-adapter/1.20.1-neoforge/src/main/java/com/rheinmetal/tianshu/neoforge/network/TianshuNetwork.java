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
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * The one channel Tianshu owns.
 *
 * <p>Two directions: the server component sends facts and tool replies to a client, and a client sends whitelisted
 * requests to the server component. There is no generic client message, so a client cannot feed itself authoritative
 * facts or invent an action outside the handler's switch, and this channel is offered to no other mod.</p>
 *
 * <p>This is the Forge 47 (Javafml 2) generation, and its networking model differs from the 1.20.4 line in a way that
 * shapes this file: there is no payload registry and no per-payload handler builder. A channel is created once, each
 * message type is added to it with its own integer discriminator and its own encoder/decoder, and a message is
 * dispatched by class. The shared layer's packets are therefore registered as they are — each one is already a
 * distinct class with its own writer and reader — instead of behind a single envelope. The bytes on the wire are the
 * same on both loaders.</p>
 *
 * <p>The channel is optional: {@link NetworkRegistry#acceptMissingOr} lets a peer that answers "no such channel" log in
 * anyway, which is what keeps a vanilla client on the same server working.</p>
 */
public final class TianshuNetwork {

    /**
     * The channel every Tianshu message travels on.
     *
     * <p>One channel for every packet, deliberately: a connection negotiates a single version here, so splitting the
     * catalogue onto a newer version than the rest would hand the server a message it is allowed to name and a
     * connection that can never carry it.</p>
     */
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(ModIdentity.MOD_ID, "main"),
            TianshuNetwork::protocolVersion,
            NetworkRegistry.acceptMissingOr(ProtocolWireVersion.VERSION),
            NetworkRegistry.acceptMissingOr(ProtocolWireVersion.VERSION));

    /** The next free discriminator; this generation dispatches on a byte, so messages are numbered as they are added. */
    private static int nextDiscriminator;

    private TianshuNetwork() {
    }

    /** The protocol version currently on the wire; also reported in the session summary. */
    public static String protocolVersion() {
        return ProtocolWireVersion.VERSION;
    }

    /** The channel itself, for the two send paths. */
    static SimpleChannel channel() {
        return CHANNEL;
    }

    /**
     * Adds every message to the channel.
     *
     * <p>Must run while the mod is being constructed: a channel is locked once a connection starts negotiating, and
     * adding a message afterwards throws.</p>
     */
    public static void register(ToolCallClient tools) {
        toClient(GameFactBatchPacket.class, GameFactBatchPacket::read, (player, packet) ->
                packet.toEvents(player.getStringUUID()).forEach(WorldEventHooks::publish));
        toClient(ToolCallResultPacket.class, ToolCallResultPacket::read, (player, packet) ->
                tools.receiveResult(packet.requestId(), packet.ok(), packet.valueJson(), packet.errorCode(), packet.message()));
        toClient(ToolCatalogPacket.class, ToolCatalogPacket::read, (player, packet) ->
                tools.receiveCatalog(packet.tools()));
        toClient(AppearancePacket.class, AppearancePacket::read, (player, packet) -> {
            if (player.level().getEntity(packet.entityId()) != null) {
                ClientAppearances.accept(packet);
            }
        });
        toServer(AppearanceRequestPacket.class, AppearanceRequestPacket::read, (viewer, packet) -> {
            var carrier = viewer.level().getEntity(packet.entityId());
            BodyRuntime.current().ifPresent(bodies -> bodies.sendAppearanceOf(carrier, viewer));
        });
        toServer(ToolCallRequestPacket.class, ToolCallRequestPacket::read, ServerToolHandler::handle);
    }

    /**
     * One client-bound message.
     *
     * <p>The handler runs on the network thread, which is where the era's dispatch puts it; the receive side is hopped
     * to the game thread before it touches a player, and the live player is resolved from the arriving connection
     * rather than from a cached field, so a message that raced a disconnect is dropped instead of applied.</p>
     */
    private static <P extends Packet> void toClient(Class<P> type, FriendlyByteBuf.Reader<P> reader,
                                                    BiConsumer<Player, P> receive) {
        CHANNEL.messageBuilder(type, nextDiscriminator++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((packet, buffer) -> packet.write(buffer))
                .decoder(reader::apply)
                .consumerNetworkThread((packet, context) -> {
                    NetworkEvent.Context current = context.get();
                    current.enqueueWork(() -> {
                        Player player = NeoForgeChannel.Client.currentPlayer(current.getNetworkManager());
                        if (player != null) {
                            receive.accept(player, packet);
                        }
                    });
                    return true;
                })
                .add();
    }

    /**
     * One server-bound message.
     *
     * <p>Registration asserts the direction, so a client cannot deliver a client-bound message to itself, and the
     * sender is re-checked on the game thread: the connection has to still be accepting messages and the player has to
     * still be the one registered under that id, or the message is dropped.</p>
     */
    private static <P extends Packet> void toServer(Class<P> type, FriendlyByteBuf.Reader<P> reader,
                                                    BiConsumer<ServerPlayer, P> receive) {
        CHANNEL.messageBuilder(type, nextDiscriminator++, NetworkDirection.PLAY_TO_SERVER)
                .encoder((packet, buffer) -> packet.write(buffer))
                .decoder(reader::apply)
                .consumerNetworkThread((packet, context) -> {
                    NetworkEvent.Context current = context.get();
                    current.enqueueWork(() -> {
                        ServerPlayer sender = current.getSender();
                        if (!PlayerChannels.canReceive(sender) || sender.connection.connection != current.getNetworkManager()) {
                            return;
                        }
                        receive.accept(sender, packet);
                    });
                    return true;
                })
                .add();
    }

}
