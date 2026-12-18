package com.rheinmetal.tianshu.presence.context;

import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.presence.context.PresenceContextGroup;
import com.rheinmetal.tianshu.presence.capture.PresenceContextSnapshotAssembler;
import com.rheinmetal.tianshu.presence.model.PresenceContextSnapshot;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;

import java.util.EnumSet;
import java.util.Objects;

/**
 * Publishes {@code PRESENCE.INTERACTION_CONTEXT} whenever the claim-relevant interaction changes.
 *
 * <p>It captures only the {@link com.rheinmetal.tianshu.presence.context.PresenceContextGroup#INTERACTION_CONTEXT}
 * group — the crosshair target, held and equipped items, interaction keys and the open screen. Every other
 * group (inventory, effects, environment) stays out of this path, so the per-tick cost is reading values the
 * client already has, and a push only leaves when the comparison says the situation really changed.</p>
 *
 * <p>A failing platform read is swallowed: a broken capture must degrade this channel, not the client tick. The last
 * successful sample and its timestamp stay intact, while the availability changes to {@code CAPTURE_FAILED} so
 * consumers can retain the previous context without treating it as a fresh no-hit.</p>
 */
public final class PresenceInteractionContextWatcher {
    private final ClientGameContextPort platform;
    private final PresenceContextSnapshotAssembler assembler;
    private PresenceInteractionContextSink sink = PresenceInteractionContextSink.NOOP;
    private PresenceInteractionContextPayload lastPublished;
    private PresenceInteractionContextPayload lastValid;
    private boolean stopped;

    public PresenceInteractionContextWatcher(ClientGameContextPort platform) {
        this(platform, new PresenceContextSnapshotAssembler());
    }

    public PresenceInteractionContextWatcher(ClientGameContextPort platform, PresenceContextSnapshotAssembler assembler) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.assembler = assembler == null ? new PresenceContextSnapshotAssembler() : assembler;
    }

    public void setSink(PresenceInteractionContextSink sink) {
        this.sink = sink == null ? PresenceInteractionContextSink.NOOP : sink;
    }

    /** Forgets what was published, so the next {@link #poll()} publishes even when nothing changed. */
    public void reset() {
        lastPublished = null;
        lastValid = null;
        stopped = false;
    }

    /** One client tick: capture, compare with the last push, publish on change. */
    public void poll() {
        if (stopped) {
            return;
        }
        PresenceInteractionContextPayload next;
        try {
            PresenceContextSnapshot snapshot = assembler.assemble(platform, EnumSet.of(PresenceContextGroup.INTERACTION_CONTEXT));
            if (snapshot.playerId().isBlank()) {
                lastValid = null;
                next = PresenceInteractionContextPayload.empty("", PresenceContextAvailability.WORLD_UNAVAILABLE,
                        snapshot.capturedAtMillis());
            } else {
                next = PresenceInteractionContextPayload.from(snapshot, PresenceContextAvailability.AVAILABLE);
                lastValid = next;
            }
        } catch (RuntimeException failure) {
            next = captureFailed();
        }
        publishIfChanged(next);
    }

    /** Publishes the world boundary once, then drops every value from the ended session. */
    public void stopWorldSession() {
        if (stopped) {
            return;
        }
        String playerId = lastValid != null
                ? lastValid.playerId()
                : lastPublished == null ? "" : lastPublished.playerId();
        PresenceInteractionContextPayload unavailable = PresenceInteractionContextPayload.empty(
                playerId,
                PresenceContextAvailability.WORLD_UNAVAILABLE,
                System.currentTimeMillis()
        );
        try {
            publishIfChanged(unavailable);
        } finally {
            lastPublished = null;
            lastValid = null;
            stopped = true;
        }
    }

    private PresenceInteractionContextPayload captureFailed() {
        if (lastPublished != null
                && lastPublished.availability() == PresenceContextAvailability.WORLD_UNAVAILABLE
                && lastValid == null) {
            return lastPublished;
        }
        if (lastValid != null) {
            return lastValid.withAvailability(PresenceContextAvailability.CAPTURE_FAILED);
        }
        if (lastPublished != null) {
            return lastPublished.withAvailability(PresenceContextAvailability.CAPTURE_FAILED);
        }
        return PresenceInteractionContextPayload.empty(safePlayerId(), PresenceContextAvailability.CAPTURE_FAILED,
                System.currentTimeMillis());
    }

    private String safePlayerId() {
        try {
            return platform.playerId();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private void publishIfChanged(PresenceInteractionContextPayload next) {
        if (lastPublished != null && lastPublished.sameInteraction(next)) {
            return;
        }
        lastPublished = next;
        sink.publish(next);
    }

    /** Where a changed interaction goes; the adapter binds it to the protocol topic. */
    @FunctionalInterface
    public interface PresenceInteractionContextSink {
        PresenceInteractionContextSink NOOP = payload -> {
        };

        void publish(PresenceInteractionContextPayload payload);
    }
}
