package com.rheinmetal.tianshu.neoforge.integration;

import com.rheinmetal.tianshu.mc.host.PlayerBodyLogin;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.storage.ValueInput;
import net.neoforged.neoforge.event.EventHooks;

import java.util.Optional;

/** NeoForge's login lifecycle callbacks for server-side human bodies. */
public final class NeoForgePlayerBodyLogin implements PlayerBodyLogin {

    @Override
    public void afterPlayerDataLoaded(ServerPlayer player, PlayerList players, Optional<ValueInput> playerData) {
        EventHooks.firePlayerLoadingEvent(player, players, player.getStringUUID());
    }

    @Override
    public void afterPlayerPlaced(ServerPlayer player, Optional<ValueInput> playerData) {
        playerData.ifPresent(data -> {
            player.loadAndSpawnEnderPearls(data);
            player.loadAndSpawnParentVehicle(data);
        });
    }
}
