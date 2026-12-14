package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.server.ServerActionExecutionPort;
import com.rheinmetal.tianshu.mc.ServerActions;
import com.rheinmetal.tianshu.api.server.ServerActionResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;

import java.util.Map;
import java.util.UUID;

/**
 * Carries out a whitelisted action for the calling player, on the server.
 */
public final class FabricActionExecution implements ServerActionExecutionPort {

    private final MinecraftServer server;
    private final ServerActions actions = new ServerActions();

    public FabricActionExecution(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public ServerActionResult execute(String actorId, String action, Map<String, String> params) {
        ServerPlayer player;
        try {
            player = server.getPlayerList().getPlayer(UUID.fromString(actorId));
        } catch (IllegalArgumentException notAUuid) {
            player = null;
        }
        if (player == null) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED,
                    "the caller is not a player on this server");
        }
        if (!FabricServerActionConfig.enabled(action)) {
            return ServerActionResult.of(ServerActionResult.Status.DISABLED, "action is disabled on this server");
        }
        if (!server.getPlayerList().isOp(new NameAndId(player.getGameProfile()))) {
            return ServerActionResult.of(ServerActionResult.Status.DENIED, "operator permission is required");
        }
        return actions.execute(player, action, params);
    }
}