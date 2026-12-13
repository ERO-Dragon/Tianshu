package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.SignalFailures;
import com.rheinmetal.tianshu.mc.host.ServerTicks;


import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.concurrent.Executor;

/** Owns the server-thread lifetime of one action from start through its last tick. */
public final class TickAction<T> {
    private final CompletableFuture<T> result = new CompletableFuture<>();
    private Runnable cleanup;
    private final String name;

    private TickAction(String name) {
        this.name = name;
    }

    public static <T> CompletableFuture<T> start(Executor server, String name, Consumer<TickAction<T>> start) {
        TickAction<T> action = new TickAction<>(name);
        server.execute(() -> action.run(() -> start.accept(action)));
        return action.result;
    }

    public void onClose(Runnable cleanup) {
        this.cleanup = cleanup;
    }

    public void next(ServerTickPort ticks, Runnable step) {
        ticks.onNextTick(new ServerTicks.PendingAction() {
            public void run() {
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
        result.complete(value);
    }

    private void fail(RuntimeException failure) {
        try {
            close();
        } catch (RuntimeException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
        result.completeExceptionally(failure);
        if (!(failure instanceof CancellationException)) {
            SignalFailures.report("action", name, failure);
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
