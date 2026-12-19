package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyQueryRayTraversalTest {

    @Test
    void stopsBeforeTheFirstUnloadedChunk() {
        Vec3 start = new Vec3(15.0D, 64.0D, 8.0D);
        Vec3 end = new Vec3(35.0D, 64.0D, 8.0D);

        BodyQuerySource.RaySegment segment = BodyQuerySource.loadedRay(start, end,
                (chunkX, chunkZ) -> chunkX == 0 && chunkZ == 0);

        assertTrue(segment.truncated());
        assertEquals(8.0D, segment.end().z);
        assertTrue(segment.end().x < 16.0D);
        assertTrue(segment.end().x > 15.999D);
    }

    @Test
    void diagonalCornerCrossingChecksTheDiagonalChunk() {
        Vec3 start = new Vec3(15.0D, 64.0D, 15.0D);
        Vec3 end = new Vec3(17.0D, 64.0D, 17.0D);

        BodyQuerySource.RaySegment segment = BodyQuerySource.loadedRay(start, end,
                (chunkX, chunkZ) -> !(chunkX == 1 && chunkZ == 1));

        assertTrue(segment.truncated());
        assertTrue(segment.end().x < 16.0D);
        assertTrue(segment.end().z < 16.0D);
    }

    @Test
    void negativeCoordinatesUseMinecraftChunkFlooring() {
        Vec3 start = new Vec3(-1.0D, 64.0D, 8.0D);
        Vec3 end = new Vec3(-17.0D, 64.0D, 8.0D);

        BodyQuerySource.RaySegment segment = BodyQuerySource.loadedRay(start, end,
                (chunkX, chunkZ) -> chunkX == -1 && chunkZ == 0);

        assertTrue(segment.truncated());
        assertTrue(segment.end().x > -16.0D);
        assertTrue(segment.end().x < -15.999D);
    }

    @Test
    void keepsTheRequestedEndWhenEveryCrossedChunkIsLoaded() {
        Vec3 start = new Vec3(-1.0D, 64.0D, 8.0D);
        Vec3 end = new Vec3(35.0D, 64.0D, 8.0D);

        BodyQuerySource.RaySegment segment = BodyQuerySource.loadedRay(start, end, (chunkX, chunkZ) -> true);

        assertFalse(segment.truncated());
        assertEquals(end, segment.end());
    }
}
