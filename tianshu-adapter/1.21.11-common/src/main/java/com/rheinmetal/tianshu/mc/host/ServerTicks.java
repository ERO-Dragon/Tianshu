package com.rheinmetal.tianshu.mc.host;

import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.assembly.SignalFailures;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The adapter's tick source for one server session.
 *
 * <p>Owned by that session and closed with it: a closed instance stays closed, so sharing one across sessions
 * would hand the next world a scheduler that silently drops everything queued on it. A later world gets a new one.</p>
 *
 * <p>Tasks scheduled while the queue is being drained wait for the next tick, so a self-rescheduling task can never
 * spin inside one tick.</p>
 *
 * <p>A task that throws is contained here. The queue carries work the platform does not own — a walk, a mine, a held
 * use — and letting one of them throw would abandon everything else queued for that tick and throw into the loader's
 * tick handler, where the failure is invisible and the caller's future is simply never completed.</p>
 */
public final class ServerTicks implements ServerTickPort {

    public interface PendingAction extends Runnable {
        void serverStopped();
    }

    private static final Runnable END_OF_TICK = () -> {};
    private final ConcurrentLinkedQueue<Runnable> pending = new ConcurrentLinkedQueue<>();
    private final Object lifecycle = new Object();
    private boolean closed;


    public ServerTicks() {
    }

    @Override
    public Runnable onNextTick(Runnable task) {
        if (task == null) {
            throw new IllegalArgumentException("task is required");
        }
        synchronized (lifecycle) {
            if (!closed) {
                pending.add(task);
                return () -> pending.remove(task);
            }
        }
        stopIfPending(task);
        return () -> { };
    }

    /** Called by the loader once per server tick, on the server thread. */
    public void fire() {
        synchronized (lifecycle) {
            if (closed || pending.isEmpty()) {
                return;
            }
            // A callback may cancel another pending task. Its replacement still belongs to the next tick.
            pending.add(END_OF_TICK);
        }
        Runnable task;
        while ((task = pending.poll()) != null && task != END_OF_TICK) {
            try {
                task.run();
            } catch (RuntimeException failure) {
                // Reported, not rethrown: the queue keeps draining and the tick keeps running.
                SignalFailures.report("tick", "server", failure);
            }
        }
    }

    /** Closes this session permanently and completes every queued action as stopped. */
    public void close() {
        List<Runnable> abandoned = new ArrayList<>();
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            closed = true;
            Runnable task;
            while ((task = pending.poll()) != null) {
                if (task != END_OF_TICK) {
                    abandoned.add(task);
                }
            }
        }
        abandoned.forEach(ServerTicks::stopIfPending);
    }

    private static void stopIfPending(Runnable task) {
        if (task instanceof PendingAction action) {
            try {
                action.serverStopped();
            } catch (RuntimeException failure) {
                SignalFailures.report("tick", "server", failure);
            }
        }
    }
}
