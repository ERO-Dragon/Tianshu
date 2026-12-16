package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import net.minecraft.network.Connection;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.UserNameToIdResolver;
import net.minecraft.stats.ServerStatsCounter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Map;
import java.util.UUID;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin implements PlayerLoginCache {
    @Shadow @Final private Map<UUID, ServerStatsCounter> stats;
    @Shadow @Final private Map<UUID, PlayerAdvancements> advancements;

    @Redirect(
            method = "placeNewPlayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/players/UserNameToIdResolver;add(Lnet/minecraft/server/players/NameAndId;)V"))
    private void tianshu$cacheOnlineProfile(UserNameToIdResolver resolver, NameAndId profile,
                                            Connection connection, ServerPlayer player,
                                            CommonListenerCookie cookie) {
        // Synthetic body identities are not player accounts and would accumulate in the persistent profile cache.
        if (!PlayerBodies.isBody(player)) {
            resolver.add(profile);
        }
    }

    @Override
    public void tianshu$discardUnregisteredPlayer(UUID id) {
        PlayerList players = (PlayerList) (Object) this;
        if (players.getPlayer(id) != null) {
            return;
        }

        stats.remove(id);
        PlayerAdvancements pending = advancements.remove(id);
        if (pending != null) {
            pending.stopListening();
        }
    }
}
