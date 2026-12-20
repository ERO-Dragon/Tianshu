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
    private void tianshu$cacheOnlineProfile(UserNameToIdResolver resolver, NameAndId nameAndId,
                                            Connection connection, ServerPlayer player,
                                            CommonListenerCookie cookie) {
        // A synthetic body is not a player account. Vanilla caches every login by name, so letting this through
        // leaves an identity nobody can log in as in the server's persistent username cache.
        if (!PlayerBodies.isBody(player)) {
            resolver.add(nameAndId);
        }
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
