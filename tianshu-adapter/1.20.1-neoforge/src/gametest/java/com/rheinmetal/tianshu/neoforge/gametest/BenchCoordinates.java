package com.rheinmetal.tianshu.neoforge.gametest;

import net.minecraft.core.BlockPos;

/**
 * Bench coordinates for this line.
 *
 * <p>GameTest changed what a relative coordinate is measured from across the 1.20.5 boundary. From 1.20.5 on, the
 * origin is the test structure's own corner, so {@code (0, 0, 0)} is the lowest block of the template. On this line
 * the framework places a structure block one block below the template and measures every helper coordinate from
 * <em>that</em> block, so {@code (0, 0, 0)} is the structure block itself — one below the floor.</p>
 *
 * <p>The cases are written in the newer convention (the same sources serve the other lines), so every coordinate
 * goes through {@link #at}: without the one-block lift, a case that lays a floor at {@code y = 0} would overwrite the
 * structure block with stone. The block entity is what the test runner reads to compute the test's bounds at the end
 * of a run, and losing it turns a passing test into a server crash inside {@code GameTestInfo.succeed()}.</p>
 */
final class BenchCoordinates {

    private BenchCoordinates() {
    }

    /** A GameTest-relative position in the convention the cases are written in. */
    static BlockPos at(int x, int y, int z) {
        return new BlockPos(x, y + 1, z);
    }
}
