package com.rheinmetal.tianshu.mc.mixin;

import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.players.PlayerList;
import net.minecraft.stats.ServerStatsCounter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Map;
import java.util.UUID;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin implements PlayerLoginCache {
    @Shadow @Final private Map<UUID, ServerStatsCounter> stats;
    @Shadow @Final private Map<UUID, PlayerAdvancements> advancements;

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
