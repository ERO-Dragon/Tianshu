package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.SignalFailures;
import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.mc.host.ServerTicks;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

/** Owns the server-thread lifetime of one action from start through its last tick. */
public final class TickAction<T> {
    private final CompletableFuture<T> result = new CompletableFuture<>();
    private Runnable cleanup;
    private UnaryOperator<T> resultMapper = UnaryOperator.identity();
    private final ActionWaits.Wait budget;
    private final LongSupplier clock;
    private final long startedAt;
    private int elapsedTicks;

    /** Start measuring before queuing work on the server. A slow tick must not extend the caller's wait. */
    public TickAction(ActionWaits.Wait budget) {
        this(budget, System::nanoTime);
    }

    TickAction(ActionWaits.Wait budget, LongSupplier clock) {
        this.budget = budget;
        this.clock = clock;
        this.startedAt = clock.getAsLong();
    }

    public CompletableFuture<T> start(Executor server, Runnable start) {
        server.execute(() -> run(start));
        return result;
    }

    /** Check before writing. A paused or overloaded server may have spent the budget in very few ticks. */
    public boolean pastDeadline() {
        return clock.getAsLong() - startedAt > TimeUnit.MILLISECONDS.toNanos(budget.actionMillis());
    }

    public int elapsedTicks() {
        return elapsedTicks;
    }

    /** Applies a result transformation after cleanup and before publishing the terminal result. */
    public void mapResult(UnaryOperator<T> mapper) {
        if (result.isDone()) {
            throw new IllegalStateException("the action result is already complete");
        }
        resultMapper = Objects.requireNonNull(mapper, "mapper");
    }

    /** Check after allowing the final tick to settle, before scheduling further work. */
    public boolean lastTick() {
        return elapsedTicks >= budget.actionTicks();
    }

    public void onClose(Runnable cleanup) {
        this.cleanup = cleanup;
    }

    public void next(ServerTickPort ticks, Runnable step) {
        ticks.onNextTick(new ServerTicks.PendingAction() {
            public void run() {
                elapsedTicks++;
                TickAction.this.run(step);
            }

            public void serverStopped() {
                fail(new CancellationException("server stopped"));
            }
        });
    }

    private void run(Runnable work) {
        try {
            if (result.isDone()) {
                close();
            } else {
                work.run();
            }
        } catch (RuntimeException failure) {
            fail(failure);
        }
    }

    public void complete(T value) {
        close();
        result.complete(resultMapper.apply(value));
    }

    private void fail(RuntimeException failure) {
        try {
            close();
        } catch (RuntimeException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
        result.completeExceptionally(failure);
        if (!(failure instanceof CancellationException)) {
            SignalFailures.report("action", budget.tool(), failure);
        }
    }

    private void close() {
        Runnable release = cleanup;
        cleanup = null;
        if (release != null) {
            release.run();
        }
    }
}
