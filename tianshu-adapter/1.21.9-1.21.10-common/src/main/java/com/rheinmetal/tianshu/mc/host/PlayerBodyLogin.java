package com.rheinmetal.tianshu.mc.host;

import net.minecraft.server.players.PlayerList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.ValueInput;

import java.util.Optional;

/** Platform lifecycle callbacks that surround a server-side player's login. */
public interface PlayerBodyLogin {

    PlayerBodyLogin NONE = new PlayerBodyLogin() {
        @Override
        public void afterPlayerDataLoaded(ServerPlayer player, PlayerList players, Optional<ValueInput> playerData) {
        }

        @Override
        public void afterPlayerPlaced(ServerPlayer player, Optional<ValueInput> playerData) {
        }
    };

    /** Called after vanilla playerdata has been applied and before the player is placed in the world. */
    void afterPlayerDataLoaded(ServerPlayer player, PlayerList players, Optional<ValueInput> playerData);

    /** Called after the player joins the player list and world. */
    void afterPlayerPlaced(ServerPlayer player, Optional<ValueInput> playerData);
}
