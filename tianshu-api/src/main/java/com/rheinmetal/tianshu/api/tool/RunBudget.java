package com.rheinmetal.tianshu.api.tool;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * How much of one run is left: steps, wall clock and nesting depth.
 *
 * <p>Before a plan could loop, "the plan is a fixed list" was the whole safety story — the number of calls was known
 * when the plan was written. A plan that jumps backwards does not have that property any more, so the bound moves here:
 * one counter per run, spent by every node at every level, so a workflow calling a workflow calling a workflow cannot
 * multiply its own budget at each hop. The deadline is the same idea in the other dimension: a plan that is legal but
 * slow stops being someone else's problem.</p>
 *
 * <p>A budget is <strong>shared, not copied</strong>: {@link #enter()} returns the same counters one level deeper, and
 * refuses at {@link #MAX_DEPTH} so a recursive plan fails with a reason instead of a stack. The object is safe to spend
 * from several threads because a run's nodes can legitimately finish on different ones.</p>
 */
public final class RunBudget {

    /** How deep one run may nest workflows. Deep enough for a plan of plans, short of a runaway. */
    public static final int MAX_DEPTH = 8;

    private final AtomicInteger stepsLeft;
    private final long deadlineNanos;
    private final int depth;
    private final String owner;

    private RunBudget(int steps, long deadlineNanos, int depth, String owner) {
        this.stepsLeft = new AtomicInteger(Math.max(0, steps));
        this.deadlineNanos = deadlineNanos;
        this.depth = depth;
        this.owner = owner;
    }

    /**
     * A budget for a top-level run.
     *
     * @param steps how many nodes the whole run may execute, nesting included
     * @param time  how long it may take; zero or negative means "no deadline"
     */
    public static RunBudget of(int steps, Duration time, String owner) {
        long deadline = Long.MAX_VALUE;
        if (time != null && !time.isNegative() && !time.isZero()) {
            try {
                deadline = System.nanoTime() + time.toNanos();
            } catch (ArithmeticException beyondClockRange) {
                // Durations beyond the monotonic clock's range impose no measurable deadline.
            }
        }
        return new RunBudget(steps, deadline, 0, owner == null || owner.isBlank() ? "run" : owner);
    }

    /** An unbounded budget, for calls that are not part of a run. */
    public static RunBudget unlimited() {
        return new RunBudget(Integer.MAX_VALUE, Long.MAX_VALUE, 0, "unbounded");
    }

    /**
     * The same counters, one nesting level deeper.
     *
     * @return null when this run is already at {@link #MAX_DEPTH}: the caller reports that, because a plan that
     *         recurses without end is a declaration bug and deserves a message, not an exception from the depths
     */
    public RunBudget enter() {
        if (depth + 1 > MAX_DEPTH) {
            return null;
        }
        return new RunBudget(stepsLeft, deadlineNanos, depth + 1, owner);
    }

    /** Bounds one node and its children without giving them a new step counter or extending the run. */
    public RunBudget limitedToSeconds(int seconds) {
        if (seconds <= 0) {
            return this;
        }
        long now = System.nanoTime();
        long limit = java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);
        if (remainingNanos() <= limit) {
            return this;
        }
        return new RunBudget(stepsLeft, now + limit, depth, owner);
    }

    /** Spends one node from the shared count. False means the run is out of steps. */
    public boolean spendStep() {
        while (true) {
            int left = stepsLeft.get();
            if (left <= 0) {
                return false;
            }
            if (stepsLeft.compareAndSet(left, left - 1)) {
                return true;
            }
        }
    }

    /** True when the deadline has passed: a run that only has time left to wait is out of time. */
    public boolean expired() {
        return remainingNanos() == 0;
    }

    public long remainingNanos() {
        return deadlineNanos == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0L, deadlineNanos - System.nanoTime());
    }

    /** True for the placeholder a call outside a run carries: it bounds nothing. */
    public boolean isUnlimited() {
        return stepsLeft.get() == Integer.MAX_VALUE && deadlineNanos == Long.MAX_VALUE;
    }

    public int stepsLeft() {
        return Math.max(0, stepsLeft.get());
    }

    public int depth() {
        return depth;
    }

    /** Who owns the run, for the message a refusal carries. */
    public String owner() {
        return owner;
    }

    /** A one-line account for a failure: what ran out, and how much was left when it did. */
    public String describeExhaustion() {
        if (expired()) {
            return "run '" + owner + "' ran out of time";
        }
        return "run '" + owner + "' ran out of steps";
    }

    private RunBudget(AtomicInteger shared, long deadlineNanos, int depth, String owner) {
        this.stepsLeft = shared;
        this.deadlineNanos = deadlineNanos;
        this.depth = depth;
        this.owner = owner;
    }
}
