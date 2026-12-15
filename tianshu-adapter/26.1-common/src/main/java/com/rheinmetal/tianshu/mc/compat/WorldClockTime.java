package com.rheinmetal.tianshu.mc.compat;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;

import java.util.Objects;

/**
 * The day counter, which 26.x moved out of the level's stored data into a clock registry.
 *
 * <p>Up to 1.21.11 a level answered "what time is it" itself: {@code Level.getDayTime()} read a counter kept in the
 * world's saved data. The 26.x line deleted that counter and replaced it with named clocks — the overworld's, the
 * End's — while the meaning of the number stayed the same: total ticks, of which the first 24000 are one day. The
 * adapter keeps asking the same question, so this class is the only place that knows where the answer lives now.</p>
 *
 * <p>Reads go through {@link net.minecraft.world.clock.ClockManager}, which every level exposes; writes exist only on
 * the dedicated server, whose manager is a saved datum. Both take a {@link Holder} of {@link WorldClock}, resolved
 * once per call from the level's own registry access: a level can be replaced (a new save, a dimension change) without
 * the process restarting, so a cached holder would outlive the registry it came from.</p>
 */
public final class WorldClockTime {

    /** Ticks in one Minecraft day. The clock counts total ticks; a day is a fold of that number. */
    public static final long TICKS_PER_DAY = 24000L;

    /** The total ticks of the level's own clock, as {@code getDayTime()} used to answer. */
    public static long totalTicks(Level level) {
        return totalTicks(level, WorldClocks.OVERWORLD);
    }

    /** The total ticks of one named clock. */
    public static long totalTicks(Level level, ResourceKey<WorldClock> clock) {
        Objects.requireNonNull(level, "level");
        return level.clockManager().getTotalTicks(holder(level, clock));
    }

    /**
     * Sets the overworld clock to {@code ticks}, the write behind the {@code time set} action and the acceptance bench.
     *
     * <p>A server level's clock manager is the only writable one — {@link ServerClockManager}, a saved datum — so this
     * asks for it rather than for the {@link net.minecraft.world.clock.ClockManager} interface. A client level has no
     * such manager, and a caller that tries is asking the wrong side.</p>
     */
    public static void setTotalTicks(Level level, long ticks) {
        Objects.requireNonNull(level, "level");
        if (!(level.clockManager() instanceof ServerClockManager clocks)) {
            throw new IllegalStateException("the day counter can only be written on the server");
        }
        clocks.setTotalTicks(holder(level, WorldClocks.OVERWORLD), ticks);
    }

    /** The holder a clock is named by, read from the level's registry access. */
    private static Holder<WorldClock> holder(Level level, ResourceKey<WorldClock> clock) {
        Registry<WorldClock> clocks = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK);
        return clocks.getOrThrow(clock);
    }

    private WorldClockTime() {
    }
}
