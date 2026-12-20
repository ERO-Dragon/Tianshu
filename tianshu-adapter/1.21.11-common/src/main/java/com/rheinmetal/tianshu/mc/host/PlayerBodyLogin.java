package com.rheinmetal.tianshu.mc.host;

import net.minecraft.server.players.PlayerList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.ValueInput;

import java.util.Optional;

/** Loader callback that runs after a body's saved player data has loaded. */
@FunctionalInterface
public interface PlayerBodyLogin {

    PlayerBodyLogin NONE = (player, players, playerData) -> { };

    /** Called after vanilla playerdata has been applied and before the player is placed in the world. */
    void afterPlayerDataLoaded(ServerPlayer player, PlayerList players, Optional<ValueInput> playerData);
}
