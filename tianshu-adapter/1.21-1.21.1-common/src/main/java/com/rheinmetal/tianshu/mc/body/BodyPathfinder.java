package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.BodyRoute;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Our own walk planner for bodies the platform steers.
 *
 * <p>Deliberately not {@code PathNavigation}: a human body is not a mob, and vanilla navigation answers with mob rules —
 * mob step height, mob jump, mob avoidance — which is the wrong contract for a player-shaped actor the caller may also
 * drive by hand. The plan here is plain data: which blocks to stand on, in order. Whether the body gets there is the
 * executor's business, and an editor can rewrite the list without asking us.</p>
 *
 * <p>The search is bounded: a destination behind a wall costs a fixed amount of work and then answers "no route"
 * rather than running until the server notices.</p>
 */
final class BodyPathfinder {

    /** How many nodes one search may open before giving up; a reachable goal in a normal world needs far fewer. */
    private static final int MAX_VISITS = 24_000;

    /** How far down a step may drop; more than this is a fall the caller should plan explicitly. */
    private static final int MAX_DROP = 3;

    private BodyPathfinder() {
    }

    /**
     * Plans a route through the blocks a body can stand on.
     *
     * @return the nodes after the start, or empty when there is no way there
     */
    static List<BodyRoute.RouteNode> find(ServerLevel level, Vec3 from, Vec3 to) {
        BlockPos start = BlockPos.containing(from);
        BlockPos goal = BlockPos.containing(to);
        if (!standable(level, start) && !standable(level, start.below())) {
            return List.of();
        }
        Node startNode = new Node(start, heuristic(start, goal), 0.0D, null);
        PriorityQueue<Node> open = new PriorityQueue<>();
        Set<BlockPos> closed = new HashSet<>();
        // Best cost reached per block: without it a grid search re-queues the same block once per approach, which is
        // how a bounded search turns into an unbounded amount of allocation.
        java.util.Map<BlockPos, Double> best = new java.util.HashMap<>();
        open.add(startNode);
        best.put(start, 0.0D);
        int visits = 0;
        while (!open.isEmpty()) {
            Node current = open.poll();
            if (current.cost > best.getOrDefault(current.pos, Double.MAX_VALUE)) {
                continue;
            }
            if (!closed.add(current.pos)) {
                continue;
            }
            if (current.pos.equals(goal) || (current.pos.getY() == goal.getY()
                    && Math.abs(current.pos.getX() - goal.getX()) + Math.abs(current.pos.getZ() - goal.getZ()) == 0)) {
                return unwind(current, start);
            }
            if (++visits > MAX_VISITS) {
                return List.of();
            }
            for (BlockPos next : neighbours(level, current.pos)) {
                if (closed.contains(next)) {
                    continue;
                }
                double cost = current.cost + distance(current.pos, next);
                if (cost >= best.getOrDefault(next, Double.MAX_VALUE)) {
                    continue;
                }
                best.put(next, cost);
                open.add(new Node(next, cost + heuristic(next, goal), cost, current));
            }
        }
        return List.of();
    }

    /** Where a body standing at {@code pos} may step next. */
    private static List<BlockPos> neighbours(ServerLevel level, BlockPos pos) {
        List<BlockPos> steps = new ArrayList<>();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos ahead = pos.relative(direction);
            for (int drop = 0; drop <= MAX_DROP; drop++) {
                BlockPos floor = ahead.below(drop);
                if (drop > 0 && !standable(level, floor)) {
                    // Keep falling only while the column is open; the first standable block is the one we land on.
                    continue;
                }
                if (standable(level, floor)) {
                    steps.add(floor);
                    break;
                }
            }
            // One block up, for a step the body has to climb.
            BlockPos up = ahead.above();
            if (standable(level, up) && clear(level, pos.above(2))) {
                steps.add(up);
            }
        }
        return steps;
    }

    /** A block a body can stand in: solid floor under it, and room for feet and head. */
    private static boolean standable(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState floor = level.getBlockState(pos.below());
        if (floor.getCollisionShape(level, pos.below()).isEmpty()) {
            return false;
        }
        return clear(level, pos) && clear(level, pos.above());
    }

    /** Whether a body fits through this block. */
    private static boolean clear(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    private static double heuristic(BlockPos from, BlockPos to) {
        double dx = from.getX() - to.getX();
        double dy = from.getY() - to.getY();
        double dz = from.getZ() - to.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double distance(BlockPos from, BlockPos to) {
        return Math.sqrt(Math.pow(from.getX() - to.getX(), 2) + Math.pow(from.getZ() - to.getZ(), 2)
                + Math.pow(from.getY() - to.getY(), 2));
    }

    private static List<BodyRoute.RouteNode> unwind(Node reached, BlockPos start) {
        List<BodyRoute.RouteNode> reversed = new ArrayList<>();
        for (Node node = reached; node != null && !node.pos.equals(start); node = node.parent) {
            reversed.add(new BodyRoute.RouteNode(node.pos.getX() + 0.5D, node.pos.getY(),
                    node.pos.getZ() + 0.5D));
        }
        List<BodyRoute.RouteNode> ordered = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            ordered.add(reversed.get(i));
        }
        return ordered;
    }

    /** One search node: where it is, what it cost, and how it got here. */
    private static final class Node implements Comparable<Node> {
        private final BlockPos pos;
        private final double estimate;
        private final double cost;
        private final Node parent;

        private Node(BlockPos pos, double estimate, double cost, Node parent) {
            this.pos = pos;
            this.estimate = estimate;
            this.cost = cost;
            this.parent = parent;
        }

        @Override
        public int compareTo(Node other) {
            return Double.compare(estimate, other.estimate);
        }
    }
}