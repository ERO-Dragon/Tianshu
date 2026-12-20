package com.rheinmetal.tianshu.mc.tool;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockScanOrderTest {

    @Test
    void breaksDistanceTiesByCoordinatesAndIncludesTheSphereBoundary() {
        assertScanOrder(0, 0, 0, 4, -8, 8);
        assertScanOrder(0.5, 0.5, 0.5, 3, -8, 8);
    }

    @Test
    void measuresFromTheExactOriginAtNegativeCoordinates() {
        assertScanOrder(-16.125, -2.75, -0.375, 5, -10, 10);
    }

    @Test
    void includesBothWorldHeightLimitsEvenWhenTheOriginIsOutside() {
        assertScanOrder(0.25, -65, 0.5, 3, -64, 319);
        assertScanOrder(0.25, 321, 0.5, 3, -64, 319);
        assertScanOrder(0.5, 0.5, 0.5, 2, 0, 0);
    }

    @Test
    void returnsNoPointsWhenTheSphereMissesAllBlockCenters() {
        assertScanOrder(0, 324, 0, 2, -64, 319);
        assertScanOrder(0, -65, 0, 1, -64, 319);
    }

    private static void assertScanOrder(double x, double y, double z, int radius, int minY, int maxY) {
        int centerX = (int) Math.floor(x);
        int centerY = (int) Math.floor(y);
        int centerZ = (int) Math.floor(z);
        List<BlockScanOrder.Point> expected = new ArrayList<>();
        for (int bx = centerX - radius; bx <= centerX + radius; bx++) {
            for (int by = Math.max(minY, centerY - radius); by <= Math.min(maxY, centerY + radius); by++) {
                for (int bz = centerZ - radius; bz <= centerZ + radius; bz++) {
                    double dx = bx + 0.5 - x;
                    double dy = by + 0.5 - y;
                    double dz = bz + 0.5 - z;
                    double distanceSquared = dx * dx + dy * dy + dz * dz;
                    if (distanceSquared <= radius * radius) {
                        expected.add(new BlockScanOrder.Point(bx, by, bz, distanceSquared));
                    }
                }
            }
        }
        expected.sort(Comparator.comparingDouble(BlockScanOrder.Point::distanceSquared)
                .thenComparingInt(BlockScanOrder.Point::x)
                .thenComparingInt(BlockScanOrder.Point::y)
                .thenComparingInt(BlockScanOrder.Point::z));

        BlockScanOrder order = new BlockScanOrder(x, y, z, radius, minY, maxY);
        for (BlockScanOrder.Point point : expected) {
            assertTrue(order.hasNext(), () -> "Missing " + point);
            assertEquals(point, order.next());
        }
        assertFalse(order.hasNext());
    }
}
