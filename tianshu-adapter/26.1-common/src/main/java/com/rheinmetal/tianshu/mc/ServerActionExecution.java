package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.api.server.ServerActionExecutionPort;
import com.rheinmetal.tianshu.api.server.ServerActionResult;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Both loaders apply the same live player permission and supply their own action switches. */
public final class ServerActionExecution implements ServerActionExecutionPort {

    private final MinecraftServer server;
    private final Predicate<String> enabled;
    private final ServerActions actions = new ServerActions();

    public ServerActionExecution(MinecraftServer server, Predicate<String> enabled) {
        this.server = server;
        this.enabled = enabled;
    }

    @Override
    public ServerActionResult execute(String actorId, String action, Map<String, String> params) {
        ServerPlayer player;
        try {
            player = actorId == null ? null : server.getPlayerList().getPlayer(UUID.fromString(actorId));
        } catch (IllegalArgumentException notAUuid) {
            player = null;
        }
        if (player == null) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED,
                    "the caller is not a player on this server");
        }
        if (action == null || !enabled.test(action)) {
            return ServerActionResult.of(ServerActionResult.Status.DISABLED, "action is disabled on this server");
        }
        if (!player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            return ServerActionResult.of(ServerActionResult.Status.DENIED, "operator permission is required");
        }
        return actions.execute(player, action, params);
    }
}
