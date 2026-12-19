package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Per-body operation state: at most one long world-writing operation per body, plus the cancellation signal of the
 * call that owns it.
 *
 * <p>Long operations (walking, mining, item use) acquire before touching the world and
 * release when their future finishes. Adapters poll {@link #cancelled(String)} inside their tick loops, which is how
 * a client-side cancel or timeout reaches a server-side loop.</p>
 *
 * <p>A lock older than five minutes is treated as leaked and reclaimed: futures can be dropped without completing
 * when a connection dies, and a body must not stay permanently busy.</p>
 *
 * <p>Each grant owns a cancellation signal and one expiry timer. Completion removes its timer immediately.
 * Late completion can only release the original grant.</p>
 */
public final class BodyOperations {

    private static final long STALE_NANOS = TimeUnit.MINUTES.toNanos(5);

    private static final Map<String, Slot> ACTIVE = new ConcurrentHashMap<>();
    private static final ScheduledThreadPoolExecutor EXPIRY = expiryExecutor();

    private static ScheduledThreadPoolExecutor expiryExecutor() {
        var executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "tianshu-body-expiry");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setKeepAliveTime(1, TimeUnit.MINUTES);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** Elapsed time measures the budget consumed. Only actions with a measured fraction report progress. */
    public record Status(String tool, long elapsedMillis, long limitMillis, boolean cancelable,
                         boolean stopRequested, Double progress) {
    }

    private static final class Slot {
        private final long startedAt = System.nanoTime();
        private final ActionWaits.Wait budget;
        private final String tool;
        private volatile CancellationSignal signal;
        private volatile double progress = Double.NaN;
        private ScheduledFuture<?> expiry;

        private Slot(CancellationSignal signal, ActionWaits.Wait budget, String tool) {
            this.signal = signal;
            this.budget = budget;
            this.tool = tool;
        }
    }

    private BodyOperations() {
    }

    private static Optional<ToolException> acquire(String actorId, Slot slot) {
        if (actorId == null || actorId.isBlank()) {
            return Optional.empty();
        }
        Slot winner = ACTIVE.computeIfAbsent(actorId, id -> {
            slot.expiry = EXPIRY.schedule(() -> releaseOwned(id, slot), STALE_NANOS, TimeUnit.NANOSECONDS);
            return slot;
        });
        return winner == slot ? Optional.empty() : Optional.of(new ToolException(ToolError.BUSY,
                "this body is already running an operation"));
    }

    public static Optional<ToolException> acquire(String actorId) {
        return acquire(actorId, new Slot(null, null, ""));
    }

    /** The carrier owns this slot across calls and returns it on release, interruption or unload. */
    public static Runnable reserveItemHold(String actorId) {
        Slot slot = new Slot(null, ActionWaits.ITEM_USE, BodyItemHoldTool.ID.name());
        acquire(actorId, slot).ifPresent(error -> { throw error; });
        return () -> releaseOwned(actorId, slot);
    }

    public static Optional<Status> current(String actorId) {
        Slot slot = ACTIVE.get(actorId);
        if (slot == null) {
            return Optional.empty();
        }
        CancellationSignal signal = slot.signal;
        double progress = slot.progress;
        return Optional.of(new Status(slot.tool, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - slot.startedAt),
                slot.budget == null ? 0 : slot.budget.actionMillis(), slot.budget != null && slot.budget.cancelable(),
                signal != null && signal.isCancelled(), Double.isFinite(progress) ? progress : null));
    }

    public static void progress(String actorId, ActionWaits.Wait budget, double fraction) {
        Slot slot = ACTIVE.get(actorId);
        if (slot != null && budget != null && slot.tool.equals(budget.tool()) && fraction >= 0 && fraction <= 1) {
            slot.progress = fraction;
        }
    }

    public static void release(String actorId) {
        Slot slot = actorId == null ? null : ACTIVE.remove(actorId);
        if (slot != null) {
            slot.signal = null;
            slot.expiry.cancel(false);
        }
    }

    private static void releaseOwned(String actorId, Slot slot) {
        if (actorId != null && ACTIVE.remove(actorId, slot)) {
            slot.signal = null;
            slot.expiry.cancel(false);
        }
    }

    public static void bindCancellation(String actorId, CancellationSignal signal) {
        if (actorId != null && signal != null) {
            ACTIVE.computeIfPresent(actorId, (id, slot) -> {
                slot.signal = signal;
                return slot;
            });
        }
    }

    public static boolean cancelled(String actorId) {
        Slot slot = actorId == null ? null : ACTIVE.get(actorId);
        CancellationSignal signal = slot == null ? null : slot.signal;
        return signal != null && signal.isCancelled();
    }

    /**
     * Acquires, binds the call's cancellation signal, runs {@code operation} and releases on completion.
     * The supplier runs while the slot is held, so two concurrent calls cannot both touch the world.
     */
    public static <T> CompletableFuture<T> guarded(String actorId, CancellationSignal cancellation,
                                                   Supplier<CompletableFuture<T>> operation) {
        return guarded(actorId, cancellation, null, operation);
    }

    public static <T> CompletableFuture<T> guarded(String actorId, CancellationSignal cancellation,
                                                   ActionWaits.Wait budget, Supplier<CompletableFuture<T>> operation) {
        if (cancellation != null && cancellation.isCancelled()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.CANCELLED, "the call was cancelled"));
        }
        Slot slot = new Slot(cancellation, budget, budget == null ? "" : budget.tool());
        Optional<ToolException> refusal = acquire(actorId, slot);
        if (refusal.isPresent()) {
            return CompletableFuture.failedFuture(refusal.get());
        }
        CompletableFuture<T> future;
        try {
            future = operation.get();
        } catch (RuntimeException failure) {
            releaseOwned(actorId, slot);
            return CompletableFuture.failedFuture(failure);
        }
        if (future == null) {
            releaseOwned(actorId, slot);
            return CompletableFuture.failedFuture(new IllegalStateException("no operation started"));
        }
        // The caller must see the slot released before it can start a follow-up action.
        return future.whenComplete((value, failure) -> releaseOwned(actorId, slot)).copy();
    }
}
