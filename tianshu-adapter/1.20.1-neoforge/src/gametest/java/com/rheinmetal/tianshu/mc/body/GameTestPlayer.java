package com.rheinmetal.tianshu.mc.body;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Forge registry sync requires an active channel even when a game test has no client. */
public final class GameTestPlayer extends ServerPlayer {

    private GameTestPlayer(ServerLevel level, UUID id) {
        super(level.getServer(), level, new GameProfile(id, "test_" + id.toString().substring(0, 8)));
    }

    public static GameTestPlayer join(ServerLevel level) {
        var player = new GameTestPlayer(level, UUID.randomUUID());
        PlayerBodies.joinNew(player);
        return player;
    }
}
