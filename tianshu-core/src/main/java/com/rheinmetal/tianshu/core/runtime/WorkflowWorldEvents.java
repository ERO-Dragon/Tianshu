package com.rheinmetal.tianshu.core.runtime;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.BrokerType;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.adapter.AbstractProtocolAdapter;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolRuntime;

import java.util.Set;
import java.util.function.Consumer;

/** One ordinary game-event subscriber shared by all interested workflows in the client world. */
final class WorkflowWorldEvents extends AbstractProtocolAdapter {
    private static final String ID = "tianshu.workflow.events";
    private final ProtocolRuntime protocol;

    private WorkflowWorldEvents(ProtocolRuntime protocol) {
        super(ID, ID, protocol, AdapterDefaults.standard());
        this.protocol = protocol;
    }

    static WorldEventSession open(ProtocolRuntime protocol) {
        return WorldEventSession.open(ToolSide.CLIENT, new WorkflowWorldEvents(protocol)::connect);
    }

    private Runnable connect(Consumer<WorldEventPayload> receive) {
        subscribeTopic(WorldEventPayload.TOPIC, PayloadType.CUSTOM, WorldEventPayload.class,
                BrokerType.BOUNDED_QUEUE, Set.of(PacketType.EVENT), Priority.LOW,
                (envelope, context) -> receive.accept((WorldEventPayload) envelope.payload()));
        return () -> protocol.unregisterModule(ID);
    }
}
