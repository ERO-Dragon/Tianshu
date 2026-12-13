package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;

import java.util.ArrayList;
import java.util.List;

/**
 * The facts of one server tick, in production order.
 *
 * <p>This is the transport-neutral half of the batch: it owns ordering, the immutability of the list, the
 * per-fact timestamps and the split into bounded packets. {@link GameFactBatchPacket} only adds the Minecraft
 * payload wrapper, so the ordering rules are testable without a game classpath.</p>
 */
public record GameFactBatch(List<GameFact> facts) {

    /** One tick's burst is split into packets of at most this many facts; bounded so one packet stays small. */
    public static final int MAX_FACTS = 64;

    /** The largest packet this build accepts from a peer, checked before any list or map is allocated. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    // A clientbound custom payload allows 1 MiB. Up to 64 facts need one count byte.
    static final int MAX_FACT_BYTES = 1024 * 1024 - 1;

    public GameFactBatch {
        facts = facts == null ? List.of() : List.copyOf(facts);
    }

    /** The protocol shapes every consumer already reads, in production order. */
    public List<WorldEventPayload> toWorldEvents(String playerId) {
        return facts.stream().map(fact -> fact.toWorldEvent(playerId)).toList();
    }

    /** Splits the batch into pieces of at most {@code maxFacts}; a batch that already fits yields itself. */
    public List<GameFactBatch> split(int maxFacts) {
        if (maxFacts < 1 || maxFacts > MAX_FACTS) {
            throw new IllegalArgumentException("invalid game fact packet count: " + maxFacts);
        }
        List<GameFactBatch> pieces = new ArrayList<>();
        int start = 0;
        int bytes = 0;
        for (int index = 0; index < facts.size(); index++) {
            int next = facts.get(index).packetBytes();
            if (index - start == maxFacts || bytes + next > MAX_FACT_BYTES) {
                pieces.add(new GameFactBatch(facts.subList(start, index)));
                start = index;
                bytes = 0;
            }
            bytes += next;
        }
        if (start == 0) return List.of(this);
        pieces.add(new GameFactBatch(facts.subList(start, facts.size())));
        return pieces;
    }
}
