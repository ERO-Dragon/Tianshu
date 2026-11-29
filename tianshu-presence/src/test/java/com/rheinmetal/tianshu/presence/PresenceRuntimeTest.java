package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.presence.protocol.PresencePayloadTypes;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.api.assembly.TickSignals;
import com.rheinmetal.tianshu.api.client.host.hud.HudAnchorEditor;
import com.rheinmetal.tianshu.api.client.host.hud.HudHost;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayer;
import com.rheinmetal.tianshu.core.lifecycle.TianshuModuleHost;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRegistrationContext;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolBootstrap;
import com.rheinmetal.tianshu.presence.capture.PresenceEventCollector;
import com.rheinmetal.tianshu.presence.context.PresenceContextGroup;
import com.rheinmetal.tianshu.presence.context.PresenceContextQueryCoordinator;
import com.rheinmetal.tianshu.presence.context.PresenceContextResponder;
import com.rheinmetal.tianshu.presence.model.PresenceContextSnapshot;
import com.rheinmetal.tianshu.presence.status.PresenceActivityTracker;
import com.rheinmetal.tianshu.presence.status.PresenceHudDisplay;
import com.rheinmetal.tianshu.protocol.AckPolicy;
import com.rheinmetal.tianshu.protocol.CancellationScope;
import com.rheinmetal.tianshu.protocol.DeliveryPolicy;
import com.rheinmetal.tianshu.protocol.EnvelopeHeader;
import com.rheinmetal.tianshu.protocol.FailurePolicy;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.presence.protocol.PresenceContextFactIds;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.TargetMode;
import com.rheinmetal.tianshu.protocol.ThreadPolicy;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.presence.payload.PresenceContextQueryPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceContextSnapshotPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresenceRuntimeTest {
    @Test
    void chatLinesArePublishedAsOneWindowedWorldEventOnlyInsideASession() {
        AtomicLong now = new AtomicLong(1_000L);
        List<PresenceWorldEventPayload> published = new ArrayList<>();
        PresenceEventCollector collector = collectorWithClock(now, published);

        collector.recordWorldEvent(chat("outside", "uuid-player", "Player"));
        assertTrue(published.isEmpty());

        collector.startWorldSession();
        collector.recordWorldEvent(chat("inside", "uuid-player", "Player"));
        collector.flushWorldEvents();
        assertTrue(published.isEmpty(), "a window is only published once its second has elapsed");

        now.set(2_000L);
        collector.flushWorldEvents();

        assertEquals(1, published.size());
        assertEquals(PresenceWorldEventPayload.EVENT_CHAT_MESSAGE, published.get(0).eventType());
        assertEquals("inside", published.get(0).values().get(PresenceWorldEventPayload.VALUE_TEXT));
        assertEquals(1, published.get(0).totalCount());
    }

    @Test
    void worldEventsStopWithTheSession() {
        AtomicLong now = new AtomicLong(1_000L);
        List<PresenceWorldEventPayload> published = new ArrayList<>();
        PresenceEventCollector collector = collectorWithClock(now, published);
        WorldEventPayload first = worldEvent("first");

        collector.recordWorldEvent(first);
        collector.startWorldSession();
        collector.recordWorldEvent(null);
        collector.recordWorldEvent(first);
        collector.stopWorldSession();
        now.set(2_000L);
        collector.flushWorldEvents();
        assertTrue(published.isEmpty(), "a window that ended with its world is dropped, never published late");

        collector.startWorldSession();
        collector.recordWorldEvent(first);
        now.set(3_000L);
        collector.flushWorldEvents();

        assertEquals(1, published.size());
        assertEquals("first", published.get(0).values().get("id"));
        assertEquals(1, published.get(0).totalCount());
    }

    @Test
    void oneBatchReadsEachRequestedGroupOnce() {
        FakeGameContextPort port = new FakeGameContextPort();
        PresenceContextQueryCoordinator coordinator = new PresenceContextQueryCoordinator(port, null);
        RecordingResponder responder = new RecordingResponder();
        coordinator.bindResponder(responder);
        coordinator.startWorldSession();

        coordinator.handleQuery(envelope(query("request-1", PresenceContextFactIds.PLAYER_INVENTORY)),
                new RecordingProtocolContext(), query("request-1", PresenceContextFactIds.PLAYER_INVENTORY));
        coordinator.handleQuery(envelope(query("request-2", PresenceContextFactIds.PLAYER_STATUS)),
                new RecordingProtocolContext(), query("request-2", PresenceContextFactIds.PLAYER_STATUS));

        coordinator.processPending();

        assertEquals(List.of("interaction", "status", "inventory"), port.captures(),
                "one batch reads each requested group once, and nothing else");
        assertEquals(List.of("request-1", "request-2"), responder.requestIds);
        assertTrue(responder.factsByRequest.get(0).isEmpty(), "an empty capture contributes no fact");
    }

    @Test
    void requestWithoutFactGroupsAnswersWithoutReadingTheGame() {
        FakeGameContextPort port = new FakeGameContextPort();
        PresenceContextQueryCoordinator coordinator = new PresenceContextQueryCoordinator(port, null);
        RecordingResponder responder = new RecordingResponder();
        coordinator.bindResponder(responder);
        coordinator.startWorldSession();
        PresenceContextQueryPayload payload = query("request-empty");
        RecordingProtocolContext context = new RecordingProtocolContext();

        coordinator.handleQuery(envelope(payload), context, payload);
        coordinator.processPending();

        assertTrue(port.captures().isEmpty());
        assertEquals(0, context.failureCodes.size());
        assertEquals(List.of("request-empty"), responder.requestIds);
        assertTrue(responder.factsByRequest.get(0).isEmpty());
    }

    @Test
    void captureFailureFailsTheRequestInsteadOfEscapingTheTick() {
        FakeGameContextPort port = new FakeGameContextPort().failWith(new IllegalStateException("boom"));
        PresenceContextQueryCoordinator coordinator = new PresenceContextQueryCoordinator(port, null);
        coordinator.startWorldSession();
        PresenceContextQueryPayload payload = query("request-1", PresenceContextFactIds.PLAYER_STATUS);
        RecordingProtocolContext context = new RecordingProtocolContext();

        coordinator.handleQuery(envelope(payload), context, payload);
        coordinator.processPending();

        assertEquals(List.of("PRESENCE_CAPTURE_FAILED"), context.failureCodes);
    }

    @Test
    void queuedQueryIsFailedWhenWorldStopsAndCannotContinueAfterRestart() {
        PresenceContextQueryCoordinator coordinator = new PresenceContextQueryCoordinator(
                new FakeGameContextPort(), null);
        coordinator.startWorldSession();
        PresenceContextQueryPayload payload = query("request-1", PresenceContextFactIds.PLAYER_INVENTORY);
        RecordingProtocolContext context = new RecordingProtocolContext();

        coordinator.handleQuery(envelope(payload), context, payload);
        coordinator.stopWorldSession();
        coordinator.startWorldSession();
        coordinator.processPending();

        assertEquals(List.of("PRESENCE_WORLD_STOPPED"), context.failureCodes);
        assertEquals(0, context.completedCount);
        assertTrue(context.responseSubmissions.isEmpty());
    }

    @Test
    void pendingQueriesAreBoundedAndTheRemainderIsAnsweredOnTheNextTick() {
        FakeGameContextPort port = new FakeGameContextPort();
        PresenceContextQueryCoordinator coordinator = new PresenceContextQueryCoordinator(port, null);
        coordinator.startWorldSession();
        for (int index = 0; index < 9; index++) {
            PresenceContextQueryPayload payload = query("request-" + index, PresenceContextFactIds.PLAYER_INVENTORY);
            coordinator.handleQuery(envelope(payload), new RecordingProtocolContext(), payload);
        }

        coordinator.processPending();
        assertEquals(1, port.captures().size());

        coordinator.processPending();
        assertEquals(2, port.captures().size());
    }

    @Test
    void hudIsHiddenOutsideAnActiveWorldSession() {
        PresenceClientRuntime runtime = new PresenceClientRuntime(
                new FakeGameContextPort(),
                PresenceTextProvider.NOOP
        );

        assertFalse(runtime.currentHudDisplay().visible());

        runtime.startWorldSession();
        PresenceHudDisplay firstDisplay = runtime.currentHudDisplay();
        assertTrue(firstDisplay.visible());
        assertSame(firstDisplay, runtime.currentHudDisplay());

        runtime.stopWorldSession();
        assertFalse(runtime.currentHudDisplay().visible());
    }

    @Test
    void activityTrackerStartsIdleForAnUnknownSession() {
        PresenceActivityTracker tracker = new PresenceActivityTracker();
        assertEquals(
                com.rheinmetal.tianshu.presence.model.PresencePrimaryState.IDLE,
                tracker.snapshot().primaryState()
        );
    }

    @Test
    void malformedHudConfigIsReadOnceAndSettingsChangesReachTheRenderer(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        List<String> warnings = new ArrayList<>();
        LogSink log = new LogSink() {
            public void info(String message) { }
            public void warn(String message) { warnings.add(message); }
            public void error(String message, Throwable cause) { throw new AssertionError(message, cause); }
        };
        var store = new com.rheinmetal.tianshu.core.config.PropertyModuleConfigStore(
                directory.resolve("presence.properties"), log);
        store.setString("hud.icon.size", "invalid");
        var config = new PresenceModuleConfig(store);
        for (int frame = 0; frame < 120; frame++) {
            assertEquals(PresenceModuleConfig.DEFAULT_ICON_SIZE_PIXELS, config.iconSizePixels());
        }
        assertEquals(1, warnings.size());
        config.setIconSizePixels(48);
        config.save();
        assertEquals(48, config.iconSizePixels());
        assertEquals(48, new PresenceModuleConfig(store).iconSizePixels());
    }

    @Test
    void failedRegistrationReleasesBothTheLayerAndTheTickSubscription() {
        var game = new FakeGameContextPort();
        var session = new PresenceClientRuntime(game, PresenceTextProvider.NOOP);
        List<String> layers = new ArrayList<>();
        HudHost hud = new HudHost() {
            public void addLayer(HudLayer layer) {
                layers.add(layer.id());
                throw new IllegalStateException("injected HUD registration failure");
            }
            public void removeLayer(String id) { layers.remove(id); }
            public HudAnchorEditor anchorEditor() { return null; }
        };
        try (var protocol = ProtocolBootstrap.create(Runnable::run)) {
            var adapter = new PresenceProtocolAdapter(protocol);
            adapter.registerOwnedTopics(protocol);
            var host = new TianshuModuleHost(null);
            session.moduleInstaller(adapter, hud, null).install(host, null);
            var module = host.managedModules().iterator().next();
            var context = new ModuleRegistrationContext(protocol, null);
            assertThrows(IllegalStateException.class, () -> module.register(context));
            module.destroy();
            assertTrue(layers.isEmpty());
            TickSignals.publish(TickSignals.TICK, System.currentTimeMillis());
            assertTrue(game.captures().isEmpty());
            assertFalse(session.currentHudDisplay().visible());
        } finally {
            session.stopWorldSession();
        }
    }

    private static PresenceEventCollector collectorWithClock(
            AtomicLong now,
            List<PresenceWorldEventPayload> published
    ) {
        PresenceEventCollector collector = new PresenceEventCollector(
                LogSink.NOOP,
                new com.rheinmetal.tianshu.presence.capture.PresenceWorldEventAggregator(now::get)
        );
        collector.setWorldEventSink(published::add);
        return collector;
    }

    private static WorldEventPayload chat(String messageText, String senderId, String senderName) {
        return WorldEventPayload.chatMessage(senderId, senderName, messageText);
    }

    private static WorldEventPayload worldEvent(String id) {
        return new WorldEventPayload("test", "player", "dimension", Map.of("id", id), 1L);
    }

    private static PresenceContextQueryPayload query(String requestId, String... factIds) {
        return new PresenceContextQueryPayload(
                requestId,
                "session-1",
                "turn-1",
                "player",
                "world-a",
                "minecraft:overworld",
                "",
                List.of(),
                System.currentTimeMillis(),
                List.of(factIds)
        );
    }

    private static TianshuEnvelope envelope(PresenceContextQueryPayload payload) {
        long now = System.currentTimeMillis();
        return new TianshuEnvelope(new EnvelopeHeader(
                "envelope-" + payload.requestId(),
                "trace-1",
                "",
                "module.test",
                TargetMode.CAPABILITY,
                "PRESENCE.QUERY_CONTEXT",
                DeliveryPolicy.WAIT_IN_QUEUE,
                PacketType.REQUEST,
                PresencePayloadTypes.CONTEXT_QUERY,
                AckPolicy.EXPECT_SUCCESS_OR_FAILURE,
                Priority.NORMAL,
                ThreadPolicy.ASYNC_WORKER,
                now,
                now + 10_000L,
                now + 10_000L,
                CancellationScope.SELF_ONLY,
                FailurePolicy.PROPAGATE_CANCEL
        ), payload);
    }

    private static final class RecordingResponder implements PresenceContextResponder {
        private final List<String> requestIds = new ArrayList<>();
        private final List<List<PresenceContextSnapshotPayload.FactPayload>> factsByRequest = new ArrayList<>();

        @Override
        public void respond(
                TianshuEnvelope request,
                String requestId,
                List<PresenceContextSnapshotPayload.FactPayload> facts,
                ProtocolContext context
        ) {
            requestIds.add(requestId);
            factsByRequest.add(List.copyOf(facts));
            context.complete(request.envelopeId());
        }
    }

    private static final class RecordingProtocolContext implements ProtocolContext {
        private final List<String> failureCodes = new ArrayList<>();
        private int completedCount;
        private final List<TianshuEnvelope> responseSubmissions = new ArrayList<>();

        @Override
        public void submit(TianshuEnvelope envelope) {
            responseSubmissions.add(envelope);
        }

        @Override
        public void complete(String envelopeId) {
            completedCount++;
        }

        @Override
        public void fail(String envelopeId, String reasonCode, String message, Throwable throwable) {
            failureCodes.add(reasonCode);
        }

        @Override
        public void cancel(String envelopeId, String reasonCode, String message) {
        }

        @Override
        public boolean isCancelled(String envelopeId) {
            return false;
        }

        @Override
        public void onCancel(String envelopeId, Consumer<TianshuEnvelope> callback) {
        }
    }
}
