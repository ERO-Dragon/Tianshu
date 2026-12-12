package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.SignalFailures;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The adapter's tick source: one process-wide queue that the loader drains once per server tick.
 *
 * <p>Tasks scheduled while the queue is being drained wait for the next tick, so a self-rescheduling task can never
 * spin inside one tick.</p>
 *
 * <p>A task that throws is contained here. The queue carries work the platform does not own — a walk, a mine, a held
 * use — and letting one of them throw would abandon everything else queued for that tick and throw into the loader's
 * tick handler, where the failure is invisible and the caller's future is simply never completed.</p>
 */
public final class ServerTicks implements ServerTickPort {

    public static final ServerTicks INSTANCE = new ServerTicks();

    public interface PendingAction extends Runnable {
        void serverStopped();
    }

    private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();

    private ServerTicks() {
    }

    @Override
    public Runnable onNextTick(Runnable task) {
        if (task == null) {
            throw new IllegalArgumentException("task is required");
        }
        pending.add(task);
        return () -> pending.remove(task);
    }

    /** Called by the loader once per server tick, on the server thread. */
    public void fire() {
        for (int remaining = pending.size(); remaining > 0; remaining--) {
            Runnable task = pending.poll();
            if (task == null) {
                continue;
            }
            try {
                task.run();
            } catch (RuntimeException failure) {
                // Reported, not rethrown: the queue keeps draining and the tick keeps running.
                SignalFailures.report("tick", "server", failure);
            }
        }
    }

    /** Drops everything queued; used when the server stops so a later server does not inherit stale work. */
    public void clear() {
        Runnable task;
        while ((task = pending.poll()) != null) {
            if (task instanceof PendingAction action) {
                action.serverStopped();
            }
        }
    }
}