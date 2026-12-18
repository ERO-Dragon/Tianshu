package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.presence.payload.PresenceReplyPayload;

import com.rheinmetal.tianshu.presence.hud.ReplyFeed;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.RuntimeGates;
import com.rheinmetal.tianshu.api.assembly.TickSignals;
import com.rheinmetal.tianshu.api.client.host.hud.HudHost;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayer;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.presence.capture.PresenceContextSnapshotAssembler;
import com.rheinmetal.tianshu.presence.capture.PresenceEventCollector;
import com.rheinmetal.tianshu.presence.context.PresenceContextFactMapper;
import com.rheinmetal.tianshu.presence.context.PresenceContextQueryCoordinator;
import com.rheinmetal.tianshu.presence.context.PresenceInteractionContextWatcher;
import com.rheinmetal.tianshu.presence.hud.PresenceHudLayer;
import com.rheinmetal.tianshu.presence.hud.PresenceHudSettings;
import com.rheinmetal.tianshu.presence.model.PresenceActivitySnapshot;
import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;
import com.rheinmetal.tianshu.presence.partner.PresencePartnerSnapshot;
import com.rheinmetal.tianshu.presence.partner.PresencePartnerStore;
import com.rheinmetal.tianshu.presence.status.PresenceActivityTracker;
import com.rheinmetal.tianshu.presence.status.PresenceHudDisplay;
import com.rheinmetal.tianshu.core.lifecycle.module.TianshuModuleInstaller;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.Objects;

/**
 * The client half of presence: one instance per assembled session.
 *
 * <p>It owns the world-session boundary and everything that lives inside it — the activity aggregator, the query
 * coordinator, the partner store and the tick subscription — and it is the only place that knows the session is
 * active. Registration opens the session. Stop and registration rollback close it. Protocol callbacks feed
 * events and activities, the client tick reads the world, and the HUD reads the resulting display.</p>
 */
public final class PresenceClientRuntime {
    private static final TickSignals.Subscription NO_TICK = () -> {
    };

    private final PresenceActivityTracker activityTracker = new PresenceActivityTracker();
    private final PresenceContextQueryCoordinator contextQueryCoordinator;
    private final PresenceInteractionContextWatcher interactionContextWatcher;
    private final PresencePartnerStore partnerStore = new PresencePartnerStore();
    private final PresenceEventCollector eventCollector;
    private final ReplyFeed replies = new ReplyFeed();
    private PresenceHudSettings hudSettings = PresenceHudSettings.ENABLED;
    private boolean acceptingReplies;
    private volatile PresenceActivitySnapshot displayedActivitySnapshot;
    private volatile PresenceHudDisplay cachedHudDisplay = PresenceHudDisplay.HIDDEN;
    private volatile boolean worldSessionActive;
    /** The clock subscription while a world session is running; presence is ticked by the shared clock signal. */
    private TickSignals.Subscription tickSubscription = NO_TICK;
    /** Last value handed to {@link RuntimeGates}; the gate is written only on change. */
    private boolean inputBlocked;

    public PresenceClientRuntime(ClientGameContextPort platform) {
        this(platform, LogSink.NOOP);
    }

    public PresenceClientRuntime(ClientGameContextPort platform, LogSink logSink) {
        PresenceContextSnapshotAssembler assembler = new PresenceContextSnapshotAssembler();
        this.contextQueryCoordinator = new PresenceContextQueryCoordinator(
                Objects.requireNonNull(platform, "platform"),
                assembler,
                new PresenceContextFactMapper()
        );
        this.interactionContextWatcher = new PresenceInteractionContextWatcher(platform, assembler);
        this.eventCollector = new PresenceEventCollector(logSink);
    }

    /** Opens the world session. */
    public synchronized void startWorldSession() {
        if (worldSessionActive) {
            return;
        }
        worldSessionActive = true;
        syncReplyGate(System.currentTimeMillis());
        activityTracker.startWorldSession();
        contextQueryCoordinator.startWorldSession();
        interactionContextWatcher.reset();
        partnerStore.clear();
        eventCollector.startWorldSession();
        publishInputGate();
        tickSubscription = TickSignals.subscribe(TickSignals.TICK, ignored -> tick());
    }

    /** Closes the world session. */
    public synchronized void stopWorldSession() {
        if (!worldSessionActive) {
            return;
        }
        worldSessionActive = false;
        syncReplyGate(System.currentTimeMillis());
        tickSubscription.close();
        tickSubscription = NO_TICK;
        interactionContextWatcher.stopWorldSession();
        partnerStore.clear();
        eventCollector.stopWorldSession();
        activityTracker.stopWorldSession();
        publishInputGate();
        contextQueryCoordinator.stopWorldSession();
    }

    /**
     * The module as the platform installs it.
     *
     * <p>The adapter is built by the provider, because presence registers its own protocol vocabulary (topics and
     * payload kinds) while the session is assembled, before any module can publish. The installer still owns the HUD
     * layer's lifetime: the layer appears when the module registers and disappears when it stops, so a disabled module
     * costs the render loop nothing at all.</p>
     */
    public TianshuModuleInstaller moduleInstaller(
            PresenceProtocolAdapter adapter,
            HudHost hud,
            PresenceHudSettings settings
    ) {
        contextQueryCoordinator.bindResponder(adapter::respondContextFacts);
        interactionContextWatcher.setSink(adapter::publishInteractionContext);
        eventCollector.setWorldEventSink(adapter::publishWorldEvent);
        hudSettings = settings == null ? PresenceHudSettings.ENABLED : settings;
        HudLayer layer = hudLayer(hudSettings);
        return new PresenceModuleInstaller(adapter, activityTracker, contextQueryCoordinator, partnerStore,
                this::recordExternalEvent, this, hud, layer);
    }

    /**
     * The HUD as one platform layer.
     *
     * <p>The runtime owns the two suppliers — the cached display and the partner marker — and the platform decides where
     * the layer is registered. Presence therefore never needs to know the platform's render loop, and the platform never
     * needs to know what a frame contains.</p>
     */
    public PresenceHudLayer hudLayer(PresenceHudSettings settings) {
        return new PresenceHudLayer(
                settings,
                this::currentHudDisplay,
                () -> currentPartner(System.currentTimeMillis()), replies
        );
    }

    /**
     * Feeds one raw platform event into the aggregation window.
     *
     * <p>The platform produces single occurrences (and knows only {@code WorldEventTypes}); the window, the
     * grouping and the re-publication are presence's, which is why the conversion lives on the presence side and
     * the host never sees an aggregated payload.</p>
     */
    public void recordExternalEvent(WorldEventPayload event) {
        eventCollector.recordWorldEvent(event);
    }

    synchronized void receiveReply(String source, PresenceReplyPayload update) {
        long now = System.currentTimeMillis();
        syncReplyGate(now);
        if (acceptingReplies) replies.accept(source, update, now);
    }

    private void syncReplyGate(long now) {
        boolean enabled = worldSessionActive && hudSettings.hudEnabled() && hudSettings.repliesEnabled();
        if (enabled == acceptingReplies) return;
        acceptingReplies = enabled;
        if (enabled) replies.open(now);
        else replies.close();
    }

    public synchronized void tick() {
        if (worldSessionActive) {
            long now = System.currentTimeMillis();
            syncReplyGate(now);
            if (acceptingReplies) replies.expire(now, hudSettings.replyHoldMillis());
            contextQueryCoordinator.processPending();
            interactionContextWatcher.poll();
            eventCollector.flushWorldEvents();
            publishInputGate();
        }
    }

    /**
     * Keeps the platform's input gate in step with the aggregated product state.
     *
     * <p>The platform must not ask presence whether it is loading — that would name the module — so presence pushes
     * the answer into {@link RuntimeGates} instead. It is written only when the answer changes, so a steady state
     * costs nothing.</p>
     */
    private void publishInputGate() {
        boolean blocked = isLoading();
        if (blocked != inputBlocked) {
            inputBlocked = blocked;
            RuntimeGates.setInputBlocked(blocked);
        }
    }

    /**
     * Whether the player-visible state is "loading": some module is really starting up and cannot serve yet.
     *
     * <p>The platform reads this to keep module keys unavailable during startup, so the gate and the HUD can never
     * disagree — both come from the same aggregated state.</p>
     */
    public boolean isLoading() {
        return worldSessionActive && activityTracker.snapshot().primaryState() == PresencePrimaryState.LOADING;
    }

    /**
     * The partner marker to draw at {@code nowMillis}.
     *
     * <p>Only the ring is resolved against the clock here. Whether the icon is on screen at all stays the
     * arbiter's decision — see {@link PresencePartnerStore#at(long)} — so a lease running out never makes the
     * marker fly off on its own. Nothing is drawn outside a world session.</p>
     */
    public PresencePartnerSnapshot currentPartner(long nowMillis) {
        return worldSessionActive ? partnerStore.at(nowMillis) : PresencePartnerSnapshot.HIDDEN;
    }

    /** Reuses the HUD display while the aggregated snapshot is unchanged. */
    public PresenceHudDisplay currentHudDisplay() {
        if (!worldSessionActive) {
            return PresenceHudDisplay.HIDDEN;
        }
        PresenceActivitySnapshot snapshot = activityTracker.snapshot();
        if (snapshot != displayedActivitySnapshot) {
            cachedHudDisplay = new PresenceHudDisplay(true, snapshot.primaryState(),
                    snapshot.backgroundTask(), snapshot.primarySourceId());
            displayedActivitySnapshot = snapshot;
        }
        return cachedHudDisplay;
    }
}
