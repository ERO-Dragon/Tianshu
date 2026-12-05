package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import java.util.List;

/** Opaque provider state bound to the originating endpoint and model. Pass it back with the assistant turn. */
public record LLMContinuation(String origin, List<String> reasoningItems, List<SignedPart> signatures)
        implements ITianshuPayload {
    public LLMContinuation {
        origin = origin == null ? "" : origin;
        reasoningItems = reasoningItems == null ? List.of() : List.copyOf(reasoningItems);
        signatures = signatures == null ? List.of() : List.copyOf(signatures);
    }

    public record SignedPart(String toolCallId, String text, boolean thought, String signature) implements ITianshuPayload {
        public SignedPart {
            toolCallId = toolCallId == null ? "" : toolCallId;
            text = text == null ? "" : text;
            signature = signature == null ? "" : signature;
        }
    }
}
