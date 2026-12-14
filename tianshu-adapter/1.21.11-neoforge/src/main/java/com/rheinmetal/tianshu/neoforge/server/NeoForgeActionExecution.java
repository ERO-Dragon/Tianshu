package com.rheinmetal.tianshu.neoforge.server;

import com.rheinmetal.tianshu.api.server.ServerActionExecutionPort;
import com.rheinmetal.tianshu.mc.ServerActions;
import com.rheinmetal.tianshu.neoforge.config.ServerActionConfig;
import com.rheinmetal.tianshu.api.server.ServerActionResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import net.minecraft.server.permissions.Permissions;

/**
 * Carries out a whitelisted action for the calling player, on the server.
 */
public final class NeoForgeActionExecution implements ServerActionExecutionPort {

    private final MinecraftServer server;
    private final ServerActions actions = new ServerActions();

    public NeoForgeActionExecution(MinecraftServer server) {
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
        var setting = ServerActionConfig.switchFor(action);
        if (setting == null || !setting.get()) {
            return ServerActionResult.of(ServerActionResult.Status.DISABLED, "action is disabled on this server");
        }
        if (!player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            return ServerActionResult.of(ServerActionResult.Status.DENIED, "operator permission is required");
        }
        return actions.execute(player, action, params);
    }
}
