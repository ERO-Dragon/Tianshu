package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.BodyRoute;
import com.rheinmetal.tianshu.api.entity.RouteOptions;
import com.rheinmetal.tianshu.api.entity.RouteStep;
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
public final class BodyPathfinder {

    /** How many nodes one search may open before giving up; a reachable goal in a normal world needs far fewer. */
    private static final int MAX_VISITS = 24_000;

    /** The eight horizontal directions, cardinals first so a tie prefers the straight step. */
    private static final int[][] HORIZONTAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** How long one straightened segment may be; longer ones are split so a check stays cheap and local. */
    private static final double MAX_STRAIGHT = 24.0D;

    /** How far a straight segment may rise from one block to the next (a step or a jump, not a climb). */
    private static final int MAX_STRAIGHT_RISE = 1;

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
        return find(level, from, to, RouteOptions.DEFAULT);
    }

    /** Plans with the caller's switches: whether doors may be opened, whether the answer is straightened. */
    static List<BodyRoute.RouteNode> find(ServerLevel level, Vec3 from, Vec3 to, RouteOptions options) {
        BlockPos start = BlockPos.containing(from);
        BlockPos goal = BlockPos.containing(to);
        if (!standable(level, start)) {
            // Mid-air, on a flower, inside the block a caller placed: the search has to begin from the ground the body
            // would land on rather than refuse to look at all.
            BlockPos grounded = nearestStandable(level, start);
            if (grounded == null) {
                return List.of();
            }
            start = grounded;
        }
        if (!standable(level, goal)) {
            // A caller names a place, not a block a body can stand in: "walk to that spot" lands on a flower, a fence
            // post or the block under a ceiling. Vanilla stops one block short; so do we, by aiming at the nearest cell
            // a body can actually occupy.
            BlockPos snapped = nearestStandable(level, goal);
            if (snapped == null) {
                return List.of();
            }
            goal = snapped;
        }
        if (start.equals(goal)) {
            // Standing where the caller asked to go: a route of one step, not "no path". A body told to walk to its own
            // feet should answer "I am already there", and unwinding a search that never moved returns nothing at all.
            return List.of(new BodyRoute.RouteNode(goal.getX() + 0.5D, goal.getY(), goal.getZ() + 0.5D));
        }
        long began = System.nanoTime();
        Node startNode = new Node(start, RouteStep.WALK, heuristic(start, goal), 0.0D, null);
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
                List<BodyRoute.RouteNode> raw = unwind(current, start);
                List<BodyRoute.RouteNode> answer = options.smoothing() ? smooth(level, from, raw) : raw;
                lastPlan = new PlanStats(visits, System.nanoTime() - began, answer.size());
                return answer;
            }
            if (++visits > MAX_VISITS) {
                lastPlan = new PlanStats(visits, System.nanoTime() - began, 0);
                return List.of();
            }
            for (Move move : neighbours(level, current.pos, options)) {
                BlockPos next = move.pos();
                if (closed.contains(next)) {
                    continue;
                }
                double cost = current.cost + move.cost();
                if (cost >= best.getOrDefault(next, Double.MAX_VALUE)) {
                    continue;
                }
                best.put(next, cost);
                open.add(new Node(next, move.step(), cost + heuristic(next, goal), cost, current));
            }
        }
        lastPlan = new PlanStats(visits, System.nanoTime() - began, 0);
        return List.of();
    }

    /**
     * What the last plan cost.
     *
     * <p>Measured rather than estimated because the search's cost decides whether a body can plan on the server tick
     * at all: a route across a room is a number, and a number is the only thing that can answer "is 24,000 visits too
     * many". Written by the planner, read by tests and by anyone counting.</p>
     */
    public record PlanStats(int visits, long nanos, int nodes) {
        static final PlanStats NONE = new PlanStats(0, 0L, 0);
    }

    private static volatile PlanStats lastPlan = PlanStats.NONE;

    /** The cost of the most recent plan on this process, for tests and for measuring before a limit is changed. */
    public static PlanStats lastPlan() {
        return lastPlan;
    }
    /** The nearest block a body could stand in, within a couple of blocks of the place the caller named. */
    private static BlockPos nearestStandable(ServerLevel level, BlockPos around) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    BlockPos candidate = around.offset(dx, dy, dz);
                    if (!standable(level, candidate)) {
                        continue;
                    }
                    double distance = dx * dx + dy * dy * 2.0D + dz * dz;
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }
    /** Where a body standing at {@code pos} may step next, and what that step is. */
    private static List<Move> neighbours(ServerLevel level, BlockPos pos, RouteOptions options) {
        List<Move> moves = new ArrayList<>(16);
        for (int[] direction : HORIZONTAL) {
            int dx = direction[0];
            int dz = direction[1];
            boolean diagonal = dx != 0 && dz != 0;
            // A diagonal step is only available when both sides of the corner are open: sliding through the crack
            // between two blocks is the classic way a search finds a route a body cannot actually take.
            if (diagonal && (!clear(level, pos.offset(dx, 0, 0)) || !clear(level, pos.offset(0, 0, dz)))) {
                continue;
            }
            double unit = diagonal ? Math.sqrt(2.0D) : 1.0D;
            BlockPos ahead = pos.offset(dx, 0, dz);
            if (standable(level, ahead)) {
                moves.add(new Move(ahead, RouteStep.WALK, unit));
            } else if (options.doors() && needsOpening(level, ahead) && standableOnceOpen(level, ahead)) {
                // A closed door or fence gate: a body with hands uses it and walks through. Costed above a plain step
                // so a route that can go around still prefers to.
                moves.add(new Move(ahead, RouteStep.OPEN, unit + 2.0D));
            } else {
                // One block up is a jump; anything higher is out of reach for a body on foot. A caller that turned
                // jumps off gets a route it can actually walk, not one the executor refuses to follow.
                BlockPos up = ahead.above();
                if (options.jump() && standable(level, up) && clear(level, pos.above(2))
                        && clear(level, ahead.above(2))) {
                    moves.add(new Move(up, RouteStep.JUMP, unit + 0.5D));
                }
                // Where the column is open, the first standable block below is the landing.
                for (int drop = 1; drop <= MAX_DROP; drop++) {
                    if (!clear(level, ahead.below(drop - 1))) {
                        break;
                    }
                    BlockPos landing = ahead.below(drop);
                    if (standable(level, landing)) {
                        moves.add(new Move(landing, RouteStep.DROP, unit + drop * 0.5D));
                        break;
                    }
                }
            }
            // Water: a player swims, so the way through stays open, at a price that makes dry ground preferable.
            if (!standable(level, ahead) && swimmable(level, ahead)) {
                moves.add(new Move(ahead, RouteStep.SWIM, unit * 2.0D));
            }
        }
        return moves;
    }

    /** A closed wooden door or fence gate: a body with hands can open it, an iron door it cannot. */
    private static boolean needsOpening(ServerLevel level, BlockPos pos) {
        // Planning must never load a chunk: reading a block state at an unloaded position makes the level fetch it,
        // and a search that reaches the edge of the loaded area would then widen it one block at a time.
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
            return !state.getValue(net.minecraft.world.level.block.DoorBlock.OPEN)
                    && !state.is(net.minecraft.world.level.block.Blocks.IRON_DOOR);
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock) {
            return !state.getValue(net.minecraft.world.level.block.FenceGateBlock.OPEN);
        }
        return false;
    }

    /** Where a body stands once the door in this block is open: the door block is the space it walks into. */
    private static boolean standableOnceOpen(ServerLevel level, BlockPos pos) {
        return floorAt(level, pos) && openOrDoor(level, pos) && openOrDoor(level, pos.above());
    }

    private static boolean openOrDoor(ServerLevel level, BlockPos pos) {
        return clear(level, pos) || needsOpening(level, pos);
    }

    /**
     * Straightens the search's block-by-block answer into lines the body can walk.
     *
     * <p>The grid exists to answer "can it get there"; it is not how a person walks. Each pass reaches for the
     * farthest later node whose straight line the body can actually take, so a diagonal crossing comes back as one
     * heading instead of a staircase of 45° steps. A node that needs a door opened is never jumped over: that IS the
     * step.</p>
     */
    private static List<BodyRoute.RouteNode> smooth(ServerLevel level, Vec3 from, List<BodyRoute.RouteNode> nodes) {
        List<BodyRoute.RouteNode> out = new ArrayList<>();
        Vec3 at = from;
        int index = 0;
        while (index < nodes.size()) {
            BodyRoute.RouteNode node = nodes.get(index);
            if (node.step() == RouteStep.OPEN) {
                out.add(node);
                at = new Vec3(node.x(), node.y(), node.z());
                index++;
                continue;
            }
            int farthest = index;
            for (int ahead = index; ahead < nodes.size(); ahead++) {
                BodyRoute.RouteNode candidate = nodes.get(ahead);
                if (candidate.step() == RouteStep.OPEN) {
                    break;
                }
                if (new Vec3(candidate.x(), candidate.y(), candidate.z()).distanceTo(at) > MAX_STRAIGHT) {
                    break;
                }
                if (!corridorClear(level, at, candidate)) {
                    break;
                }
                farthest = ahead;
            }
            BodyRoute.RouteNode chosen = nodes.get(farthest);
            out.add(chosen);
            at = new Vec3(chosen.x(), chosen.y(), chosen.z());
            index = farthest + 1;
        }
        return out;
    }

    /** Whether a body can walk the straight segment between two points, without leaving the ground behind. */
    private static boolean corridorClear(ServerLevel level, Vec3 from, BodyRoute.RouteNode to) {
        Vec3 target = new Vec3(to.x(), to.y(), to.z());
        double length = from.distanceTo(target);
        int samples = Math.max(1, (int) Math.ceil(length / 0.25D));
        BlockPos previous = BlockPos.containing(from);
        for (int sample = 1; sample <= samples; sample++) {
            Vec3 point = from.lerp(target, sample / (double) samples);
            BlockPos feet = BlockPos.containing(point);
            // A straight line may step up one block or drop a few, never float: the body stays on ground.
            if (Math.abs(feet.getY() - previous.getY()) > MAX_STRAIGHT_RISE
                    && feet.getY() > previous.getY()) {
                return false;
            }
            if (!feet.equals(previous) && !standable(level, feet)) {
                return false;
            }
            previous = feet;
        }
        return true;
    }
    /** Whether the body fits through this block and has water to swim in for feet and head. */
    private static boolean swimmable(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos) && water(level, pos) && water(level, pos.above());
    }

    private static boolean water(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos) && level.getFluidState(pos).is(net.minecraft.world.level.material.Fluids.WATER);
    }

    /** One available step: the block it lands on, how it gets there, and what it costs. */
    private record Move(BlockPos pos, RouteStep step, double cost) {
    }
    /**
     * A block a body can stand in: something to stand on, and room for feet and head.
     *
     * <p>"Something to stand on" is not the same as "a block with collision": a pressure plate, a carpet or a snow
     * layer has no collision of its own and a player walks over it. Treating those as holes made the planner refuse
     * paths a player takes every day, so a thin walkable layer over solid ground counts as floor.</p>
     */
    private static boolean standable(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos) && floorAt(level, pos) && clear(level, pos) && clear(level, pos.above())
                && !harmful(level, pos) && !harmful(level, pos.below());
    }

    /**
     * Whether standing in or on this block hurts.
     *
     * <p>A body on a route is a body that cannot decide to step out of the fire by itself, so "a place a player could
     * walk" also has to mean "a place a player would come out of alive".</p>
     */
    private static boolean harmful(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return state.is(net.minecraft.world.level.block.Blocks.LAVA)
                || state.is(net.minecraft.world.level.block.Blocks.FIRE)
                || state.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)
                || state.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                || state.is(net.minecraft.world.level.block.Blocks.CACTUS)
                || state.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW);
    }

    /** Whether a body's feet at {@code pos} would rest on something. */
    private static boolean floorAt(ServerLevel level, BlockPos pos) {
        BlockPos below = pos.below();
        if (!level.isLoaded(below)) {
            return false;
        }
        BlockState under = level.getBlockState(below);
        if (!under.getCollisionShape(level, below).isEmpty()) {
            return true;
        }
        if (under.isAir()) {
            return false;
        }
        // A plate, carpet or snow layer: thin, walkable, and floor only when there is real floor underneath it.
        BlockPos ground = below.below();
        return under.getFluidState().isEmpty()
                && !level.getBlockState(ground).getCollisionShape(level, ground).isEmpty();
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
                    node.pos.getZ() + 0.5D, node.step));
        }
        List<BodyRoute.RouteNode> ordered = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            ordered.add(reversed.get(i));
        }
        return ordered;
    }

    /** One search node: where it is, how it got there, what it cost. */
    private static final class Node implements Comparable<Node> {
        private final BlockPos pos;
        private final RouteStep step;
        private final double estimate;
        private final double cost;
        private final Node parent;

        private Node(BlockPos pos, RouteStep step, double estimate, double cost, Node parent) {
            this.pos = pos;
            this.step = step;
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
