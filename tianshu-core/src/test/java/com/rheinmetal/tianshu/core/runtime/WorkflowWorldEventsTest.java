package com.rheinmetal.tianshu.core.runtime;

import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.protocol.adapter.AbstractProtocolAdapter;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolBootstrap;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolRuntime;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowWorldEventsTest {
    @Test
    void moduleEventsReachOnlyMatchingObserversAcrossReconnects() throws Exception {
        try (var runtime = ProtocolBootstrap.create(Runnable::run);
             var session = WorkflowWorldEvents.open(runtime)) {
            var producer = new Producer(runtime);
            var event = new WorldEventPayload("maid:stamina", "", "world", Map.of("entityUuid", "maid"), 1);
            var unrelated = new AtomicInteger();
            var other = session.subscribe(event.eventType(), "other", ignored -> unrelated.incrementAndGet());
            for (int i = 0; i < 2; i++) {
                var received = new CompletableFuture<WorldEventPayload>();
                var release = session.subscribe(event.eventType(), "maid", received::complete);
                producer.send(event);
                assertEquals(event, received.get(2, TimeUnit.SECONDS));
                release.run();
                other.run();
                assertFalse(session.hasSubscribers());
            }
            assertEquals(0, unrelated.get());
        }
    }

    private static class Producer extends AbstractProtocolAdapter {
        Producer(ProtocolRuntime runtime) {
            super("maid", "maid", runtime, AdapterDefaults.standard());
        }
        void send(WorldEventPayload event) {
            publishTopic(WorldEventPayload.TOPIC, PayloadType.CUSTOM, event);
        }
    }
}
