package com.rheinmetal.tianshu.lab.bridge.presence;

import com.rheinmetal.tianshu.presence.PresenceActivityPublisher;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;

import java.util.function.BooleanSupplier;

/**
 * Drives the HUD through every primary state, one state at a time, so a run can photograph them.
 *
 * <p>Presence does not decide on its own what the player is doing: states arrive as activity reports from the
 * modules that own them. Listening comes from speech, thinking and responding from the partner that processes the
 * turn. A bench that only presses the talk key therefore reaches listening and nothing else — the two states the
 * design spends most of its animation budget on stay unreachable without the whole chain.</p>
 *
 * <p>This sweep takes the place of those producers: it reports each kind the way a module would, holds it long
 * enough to be seen, and logs the moment of every switch. The log line and the screenshot timestamps are what let
 * an operator say "this frame is THINKING" without guessing. It never stops cycling: an operator takes screenshots
 * whenever the client is up, so the sweep waits for them rather than the other way round.</p>
 */
public final class LabHudSweep {
    private static final System.Logger LOG = System.getLogger("tianshu.lab.hud");
    /** Order chosen so a single pass also shows the two transitions worth watching (loading→listening, error→reconnect). */
    private static final PresenceActivityPublisher.Kind[] ORDER = {
            PresenceActivityPublisher.Kind.LOADING,
            PresenceActivityPublisher.Kind.LISTENING,
            PresenceActivityPublisher.Kind.THINKING,
            PresenceActivityPublisher.Kind.RESPONDING,
            PresenceActivityPublisher.Kind.ERROR,
            PresenceActivityPublisher.Kind.RECONNECTING
    };
    private static final long HOLD_MILLIS = 5_000L;
    

    /**
     * Starts the sweep on its own thread once a world exists.
     *
     * <p>A thread rather than a scheduler task: the sweep spans tens of seconds and must not stall a client tick
     * while it waits between states.</p>
     */
    public static void start(ModuleRuntimeAccess runtime, String sourceId, BooleanSupplier inWorld, long waitMillis) {
        Thread worker = new Thread(() -> {
            long deadline = System.currentTimeMillis() + waitMillis;
            while (System.currentTimeMillis() < deadline && !inWorld.getAsBoolean()) {
                sleep(250L);
            }
            if (!inWorld.getAsBoolean()) {
                LOG.log(System.Logger.Level.INFO, "[lab][hud] sweep aborted: no world");
                return;
            }
            PresenceActivityPublisher publisher = new PresenceActivityPublisher(runtime, sourceId);
            sleep(3_000L);
            for (int pass = 0; pass >= 0; pass++) {
                for (PresenceActivityPublisher.Kind kind : ORDER) {
                    publisher.publish(activityId(kind), kind, true, HOLD_MILLIS + 1_500L);
                    LOG.log(System.Logger.Level.INFO, "[lab][hud] state=" + kind.name()
                            + " pass=" + pass + " at=" + System.currentTimeMillis());
                    sleep(HOLD_MILLIS);
                }
            }
            LOG.log(System.Logger.Level.INFO, "[lab][hud] cycle done at=" + System.currentTimeMillis());
        }, "tianshu-lab-hud-sweep");
        worker.setDaemon(true);
        worker.start();
    }

    private static String activityId(PresenceActivityPublisher.Kind kind) {
        return "lab.hud." + kind.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private LabHudSweep() {
    }
}