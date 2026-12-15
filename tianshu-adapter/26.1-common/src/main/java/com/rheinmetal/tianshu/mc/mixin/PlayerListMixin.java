package com.rheinmetal.tianshu.mc.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import net.minecraft.network.Connection;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.UserNameToIdResolver;
import net.minecraft.stats.ServerStatsCounter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;
import java.util.UUID;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin implements PlayerLoginCache {
    @Shadow @Final private Map<UUID, ServerStatsCounter> stats;
    @Shadow @Final private Map<UUID, PlayerAdvancements> advancements;

    // Keep the live player-list entry while excluding synthetic logins from the persistent account index.
    @WrapWithCondition(method = "placeNewPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/players/UserNameToIdResolver;add(Lnet/minecraft/server/players/NameAndId;)V"))
    private boolean tianshu$cacheAccount(UserNameToIdResolver resolver, NameAndId profile,
                                          Connection connection, ServerPlayer player) {
        return !PlayerBodies.isBody(player);
    }

    @Override
    public void tianshu$discardUnregisteredPlayer(UUID id) {
        // PlayerList.remove saves the player and only clears these maps for a registered login.
        if (((PlayerList) (Object) this).getPlayer(id) != null) {
            return;
        }
        stats.remove(id);
        PlayerAdvancements pending = advancements.remove(id);
        if (pending != null) {
            pending.stopListening();
        }
    }
}
