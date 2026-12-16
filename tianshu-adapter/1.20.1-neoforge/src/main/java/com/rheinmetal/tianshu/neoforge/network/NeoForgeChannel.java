package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.client.tool.ConnectionToolChannel;
import com.rheinmetal.tianshu.mc.network.Packet;
import com.rheinmetal.tianshu.mc.network.ToolCallRequestPacket;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.network.NetworkDirection;

/** Send to the exact connection whose channel was checked, even across a disconnect or a respawn. */
public final class NeoForgeChannel {

    private NeoForgeChannel() {
    }

    /** To one player, on the server thread, and only when that client is still there to take it. */
    public static void sendToPlayer(ServerPlayer player, Packet packet) {
        if (player == null || packet == null) {
            return;
        }
        player.server.execute(() -> {
            if (PlayerChannels.canReceive(player)) {
                TianshuNetwork.channel().sendTo(packet, player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
            }
        });
    }

    /** Capture the listener once. Forge writes to this connection's event loop even for off-thread tool calls. */
    public static void sendToServer(Packet packet) {
        if (packet == null) {
            return;
        }
        Connection connection = Client.connection();
        if (PlayerChannels.connected(connection)) {
            TianshuNetwork.channel().sendTo(packet, connection, NetworkDirection.PLAY_TO_SERVER);
        } else if (packet instanceof ToolCallRequestPacket request) {
            ConnectionToolChannel.fail(request.requestId(), ToolError.UNAVAILABLE, null);
        }
    }

    /** Keep client classes out of the dedicated server's send path. */
    static final class Client {
        static Connection connection() {
            var player = net.minecraft.client.Minecraft.getInstance().player;
            return player == null ? null : player.connection.getConnection();
        }

        static Player currentPlayer(Connection arrival) {
            var player = net.minecraft.client.Minecraft.getInstance().player;
            return player != null && player.connection.getConnection() == arrival && PlayerChannels.connected(arrival)
                    ? player : null;
        }
    }
}
