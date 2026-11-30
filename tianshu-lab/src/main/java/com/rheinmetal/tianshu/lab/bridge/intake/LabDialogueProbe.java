package com.rheinmetal.tianshu.lab.bridge.intake;

import com.rheinmetal.tianshu.ia.contract.DialogueSessionEventPayload;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.intake.AsrModuleRuntimeControl;
import com.rheinmetal.tianshu.lab.LabModuleControl;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * What the bench can see of one dialogue turn: the utterance it fed in, the repair output, and the arbiter's
 * session events.
 *
 * <p>The probe exists so the acceptance suite can assert on <em>why</em> a turn went where it did. A delivered
 * sentence only says who won; the lease case needs the reason, and the repair cases need the two match lists. Both
 * are already published by Intake on its own topics, so watching them is the public contract, not a second path.</p>
 *
 * <p>Two limits are stated here rather than hidden in a case. First, the only way a headless bench can produce a
 * turn is Intake's debug text injection, which publishes on the same topic a recognised sentence uses: the cases
 * therefore exercise repair and arbitration, <b>not</b> microphone capture. Second, the probe keeps a bounded
 * history — a case that falls more than {@value #HISTORY} events behind is told so by a miss, never by a stale
 * match.</p>
 */
public final class LabDialogueProbe {

    /** Enough for every case in one run; a case only ever looks back one or two events. */
    static final int HISTORY = 32;

    private static volatile LabDialogueProbe current;

    private final LabModuleControl control;
    private final Supplier<Optional<AsrModuleRuntimeControl>> injection;
    private final Runnable subscribe;
    private final ToIntFunction<String> deliveries;

    /** Guards the histories and is the monitor {@link #awaitRepair} waits on. */
    private final Object lock = new Object();
    /** Separate monitor: subscribing talks to the runtime and must not be done under the wait's lock. */
    private final Object subscribeLock = new Object();

    private final Deque<Repair> repairs = new ArrayDeque<>();
    private final Deque<Event> sessions = new ArrayDeque<>();
    private long repairsSeen;
    private long sessionsSeen;
    private Long lastInjectedNanos;
    private boolean subscribeAttempted;
    private boolean subscribed;
    private String subscribeFailure = "";

    public LabDialogueProbe(LabModuleControl control,
                            Supplier<Optional<AsrModuleRuntimeControl>> injection,
                            Runnable subscribe,
                            ToIntFunction<String> deliveries) {
        this.control = control;
        this.injection = injection;
        this.subscribe = subscribe;
        this.deliveries = deliveries;
    }

    public static void install(LabDialogueProbe probe) {
        current = probe;
    }

    public static void clear() {
        current = null;
    }

    public static Optional<LabDialogueProbe> acquire() {
        return Optional.ofNullable(current);
    }

    public LabModuleControl control() {
        return control;
    }

    /**
     * @return {@code ""} when a case can drive a turn, otherwise why it cannot; a case that cannot run must report
     *         this as its skip reason instead of passing quietly
     */
    public String unavailableReason() {
        if (injection.get().isEmpty()) {
            return "Intake's runtime control is not registered";
        }
        synchronized (subscribeLock) {
            if (!subscribed && !subscribeAttempted) {
                subscribeAttempted = true;
                try {
                    subscribe.run();
                    subscribed = true;
                    subscribeFailure = "";
                } catch (RuntimeException failure) {
                    subscribeFailure = failure.getClass().getSimpleName()
                            + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
                }
            }
            if (!subscribed) {
                return "could not subscribe to Intake's topics (" + subscribeFailure + ")";
            }
        }
        return "";
    }

    /** Position in the repair history before an utterance; pass it back to {@link #awaitRepair}. */
    public long repairMark() {
        synchronized (lock) {
            return repairsSeen;
        }
    }

    /** Position in the session-event history before an utterance; pass it back to {@link #awaitSession}. */
    public long sessionMark() {
        synchronized (lock) {
            return sessionsSeen;
        }
    }

    /** Feeds one utterance through Intake's debug injection, i.e. through repair and arbitration. */
    public synchronized boolean inject(String text) {
        Optional<AsrModuleRuntimeControl> bound = injection.get();
        if (bound.isEmpty()) return false;
        // A synthetic utterance fans out into several lifecycle events. Give successive utterances
        // distinct rate windows so a functional case does not inadvertently run a burst-load test.
        if (lastInjectedNanos != null) {
            long remaining = TimeUnit.SECONDS.toNanos(1) - (System.nanoTime() - lastInjectedNanos);
            try {
                TimeUnit.NANOSECONDS.sleep(remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        lastInjectedNanos = System.nanoTime();
        return bound.get().injectRecognizedText(text);
    }

    /** Waits for the first repair published after {@code mark} that matches; empty on timeout. */
    public Optional<IrResultPayload> awaitRepair(long mark, Predicate<IrResultPayload> match, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        synchronized (lock) {
            while (true) {
                for (Repair entry : repairs) {
                    if (entry.sequence() > mark && match.test(entry.payload())) {
                        return Optional.of(entry.payload());
                    }
                }
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    return Optional.empty();
                }
                try {
                    lock.wait(Math.min(remaining, 100L));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return Optional.empty();
                }
            }
        }
    }

    /** Waits for the first session event published after {@code mark} that matches; empty on timeout. */
    public Optional<DialogueSessionEventPayload> awaitSession(long mark,
                                                              Predicate<DialogueSessionEventPayload> match,
                                                              long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        synchronized (lock) {
            while (true) {
                for (Event entry : sessions) {
                    if (entry.sequence() > mark && match.test(entry.payload())) {
                        return Optional.of(entry.payload());
                    }
                }
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    return Optional.empty();
                }
                try {
                    lock.wait(Math.min(remaining, 100L));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return Optional.empty();
                }
            }
        }
    }

    /** How many times this participant received a delivery; the "only the owner gets the body" case reads it. */
    public int deliveries(String participantId) {
        return deliveries.applyAsInt(participantId == null ? "" : participantId);
    }

    /** Called by the module's topic subscription; never from a case. */
    public void onRepair(IrResultPayload payload) {
        if (payload == null) {
            return;
        }
        synchronized (lock) {
            repairs.addLast(new Repair(++repairsSeen, payload));
            while (repairs.size() > HISTORY) {
                repairs.removeFirst();
            }
            lock.notifyAll();
        }
    }

    /** Called by the module's topic subscription; never from a case. */
    public void onSession(DialogueSessionEventPayload payload) {
        if (payload == null) {
            return;
        }
        synchronized (lock) {
            sessions.addLast(new Event(++sessionsSeen, payload));
            while (sessions.size() > HISTORY) {
                sessions.removeFirst();
            }
            lock.notifyAll();
        }
    }

    private record Repair(long sequence, IrResultPayload payload) {
    }

    private record Event(long sequence, DialogueSessionEventPayload payload) {
    }
}