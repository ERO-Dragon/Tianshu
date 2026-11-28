package com.rheinmetal.tianshu.protocol.runtime;

import com.rheinmetal.tianshu.protocol.BrokerType;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.protocol.adapter.AbstractProtocolAdapter;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModuleGameEventTest {
    @Test
    void aContentModuleCanPublishItsOwnFactToTheGameEventStream() throws Exception {
        try (ProtocolRuntime runtime = ProtocolBootstrap.create(Runnable::run)) {
            var producer = new Module("example_maid", runtime);
            var consumer = new Module("observer", runtime);
            var received = consumer.nextGameEvent();
            var event = new WorldEventPayload("example_maid:stamina_changed", "", "minecraft:overworld",
                    Map.of("entityUuid", "maid-1", "stamina", "15"), 123L);

            producer.publishFact(event);

            var envelope = received.get(5, TimeUnit.SECONDS);
            assertEquals(producer.sourceId(), envelope.header().sourceId());
            assertEquals(event, envelope.payload());
        }
    }

    private static final class Module extends AbstractProtocolAdapter {
        Module(String id, ModuleRuntimeAccess runtime) {
            super(id, id, runtime, AdapterDefaults.standard());
        }

        void publishFact(WorldEventPayload event) {
            publishTopic(WorldEventPayload.TOPIC, PayloadType.CUSTOM, event);
        }

        CompletableFuture<TianshuEnvelope> nextGameEvent() {
            var received = new CompletableFuture<TianshuEnvelope>();
            subscribeTopic(WorldEventPayload.TOPIC, PayloadType.CUSTOM, WorldEventPayload.class,
                    BrokerType.BOUNDED_QUEUE, Set.of(PacketType.EVENT), Priority.LOW,
                    (envelope, context) -> received.complete(envelope));
            return received;
        }
    }
}
