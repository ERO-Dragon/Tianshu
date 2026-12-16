package com.rheinmetal.tianshu.fabric;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.server.level.ServerLevel;

/** A fresh Fabric fake player for one action, including actions held over several ticks. */
final class FabricActionPlayer extends FakePlayer {

    FabricActionPlayer(ServerLevel level, GameProfile profile) {
        super(level, profile);
    }
}
