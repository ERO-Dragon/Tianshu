package com.rheinmetal.tianshu.mc.tool;

import java.util.Comparator;
import java.util.Iterator;
import java.util.PriorityQueue;

/** Visits block centres in a sphere, nearest first, with stable ties even when a scan stops early. */
final class BlockScanOrder implements Iterator<BlockScanOrder.Point> {
    record Point(int x, int y, int z, double distanceSquared) {
    }

    private static final Comparator<Point> NEAREST_FIRST = Comparator.comparingDouble(Point::distanceSquared)
            .thenComparingInt(Point::x).thenComparingInt(Point::y).thenComparingInt(Point::z);

    private final PriorityQueue<Point> pending = new PriorityQueue<>(NEAREST_FIRST);
    private final double originX;
    private final double originY;
    private final double originZ;
    private final double radiusSquared;
    private final int minY;
    private final int maxY;
    private final int startX;
    private final int startY;
    private final int startZ;

    BlockScanOrder(double x, double y, double z, int radius, int minY, int maxY) {
        originX = x;
        originY = y;
        originZ = z;
        radiusSquared = (double) radius * radius;
        this.minY = minY;
        this.maxY = maxY;
        // On a block boundary the two centres are equidistant. Start on the lower coordinate.
        startX = (int) Math.ceil(x) - 1;
        startY = Math.max(minY, Math.min(maxY, (int) Math.ceil(y) - 1));
        startZ = (int) Math.ceil(z) - 1;
        if (minY <= maxY) {
            offer(startX, startY, startZ);
        }
    }

    @Override
    public boolean hasNext() {
        return !pending.isEmpty();
    }

    @Override
    public Point next() {
        Point point = pending.remove();
        int x = point.x();
        int y = point.y();
        int z = point.z();
        // Every path changes X, then Y, then Z, always away from the nearest centre.
        // Each point has one parent, so no visited set or duplicate queue entries are needed.
        if (z <= startZ) {
            offer(x, y, z - 1);
        }
        if (z >= startZ) {
            offer(x, y, z + 1);
        }
        if (z != startZ) {
            return point;
        }
        if (y <= startY && y > minY) {
            offer(x, y - 1, z);
        }
        if (y >= startY && y < maxY) {
            offer(x, y + 1, z);
        }
        if (y == startY && x <= startX) {
            offer(x - 1, y, z);
        }
        if (y == startY && x >= startX) {
            offer(x + 1, y, z);
        }
        return point;
    }

    private void offer(int x, int y, int z) {
        double dx = x + 0.5D - originX;
        double dy = y + 0.5D - originY;
        double dz = z + 0.5D - originZ;
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (distanceSquared <= radiusSquared) {
            pending.add(new Point(x, y, z, distanceSquared));
        }
    }
}
