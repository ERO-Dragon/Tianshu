package com.rheinmetal.tianshu.mc.host;

import net.minecraft.util.Mth;
import net.minecraft.world.level.LevelHeightAccessor;

/**
 * The one answer to "which Y may a world query sample".
 *
 * <p>{@link LevelHeightAccessor#getMaxY()} is the last block inside the build height, not one past it, and
 * {@code isOutsideBuildHeight} tests {@code y > getMaxY()}. Writing {@code getMaxY() - 1} therefore stops one block
 * short of the ceiling and makes a query near the top report a height below the block it actually sampled. The
 * inclusive clamp lives here so that a port of this query does not have to restate it.</p>
 */
public final class WorldBounds {

    private WorldBounds() {
    }

    /** {@code y} clamped into the level's build height, both ends inclusive. */
    public static int clampSampleY(LevelHeightAccessor level, int y) {
        return Mth.clamp(y, level.getMinY(), level.getMaxY());
    }
}
