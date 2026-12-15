package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.WorldInfo;
import com.rheinmetal.tianshu.api.game.WorldInfoPort;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.concurrent.CompletableFuture;

/**
 * Reads the actor's current dimension and its default clock, with biome and light sampled at the actor's feet.
 */
public final class WorldInfoSource implements WorldInfoPort {

    private final MinecraftServer server;

    public WorldInfoSource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<WorldInfo> info(ActorRef actor) {
        return CompletableFuture.supplyAsync(() -> infoNow(actor), server);
    }

    private WorldInfo infoNow(ActorRef actor) {
        ToolActor holder = ToolActors.resolve(server, actor).orElse(null);
        if (holder == null) {
            return WorldInfo.failure(actor.kind() == ActorRef.Kind.BODY
                    ? "the agent body is not present"
                    : "the player is not online");
        }
        ServerLevel level = holder.level();
        BlockPos pos = BlockPos.containing(holder.position());
        Identifier dimension = level.dimension().identifier();
        // The type key, not the dimension key: two datapack dimensions can share the overworld type, and it is the type
        // that decides sky, bed behaviour and whether it can rain.
        Identifier dimensionType = level.dimensionTypeRegistration().unwrapKey()
                .map(key -> key.identifier())
                .orElse(null);
        Identifier biome = level.getBiome(pos).unwrapKey()
                .map(key -> key.identifier())
                .orElse(null);
        long ticks = level.getDefaultClockTime();
        return new WorldInfo(
                dimension == null ? "" : dimension.toString(),
                dimensionType == null ? "" : dimensionType.toString(),
                biome == null ? "" : biome.toString(),
                ticks,
                (int) (ticks / SharedConstants.TICKS_PER_GAME_DAY),
                level.isBrightOutside(),
                weatherOf(level),
                server.getWorldData().getDifficulty().getSerializedName(),
                level.getMaxLocalRawBrightness(pos),
                server.getPlayerCount(),
                "read");
    }

    private static String weatherOf(ServerLevel level) {
        // Read the stored weather immediately, even during the visual transition.
        var weather = level.getWeatherData();
        if (weather.isThundering()) {
            return "thunder";
        }
        return weather.isRaining() ? "rain" : "clear";
    }
}
