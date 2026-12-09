package com.rheinmetal.tianshu.dubhe.agent.loop;

import com.rheinmetal.tianshu.weaving.contract.LLMContinuation;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;

import java.util.List;

/**
 * One entry of the agent's task transcript, shaped for replay as provider messages.
 *
 * <p>Native tool calling needs the assistant message that requested the calls and the tool messages that answer
 * them, so an assistant entry carries its calls and a tool result carries the id it answers. Text alone would make
 * the replay impossible.</p>
 *
 * <p>An assistant entry also keeps the reasoning the provider handed back, verbatim. It is not prose for us to
 * read: three providers disagree about whether it must be replayed, and each wants it in its own shape (DeepSeek
 * wants {@code reasoning_content} beside the content, Anthropic an unsigned-block-carrying {@code thinking} block,
 * Gemini a {@code thought_signature}). So it travels as two opaque values — the reasoning text and the provider's
 * continuation state — and the transport decides what to do with them. Trimming or re-encoding either one breaks
 * the signature or the byte-prefix the next request is matched against.</p>
 *
 * @param kind        what this entry is
 * @param text        text content; the assistant's words, the tool result, or the digest body
 * @param toolCallId  the call this result answers; blank for other kinds
 * @param toolCalls   calls requested by this assistant message; empty for other kinds
 * @param thinking    the provider's reasoning text for this assistant turn; blank when none was captured
 * @param continuation the provider's opaque continuation state for this turn; {@code null} when none
 */
public record DubheAgentEntry(
        Kind kind,
        String text,
        String toolCallId,
        List<LLMToolCallPayload> toolCalls,
        String thinking,
        LLMContinuation continuation
) {

    public enum Kind {
        /** The delegated question; compaction never evicts it. */
        BRIEF,
        /** A structured progress digest produced by compaction. */
        DIGEST,
        /** The agent's words for a step, optionally requesting tool calls. */
        ASSISTANT,
        /** A runtime note that belongs to the record, such as the wrap-up reminder (G86). */
        NOTICE,
        /** What a skill returned, clamped to the per-result ceiling. */
        TOOL_RESULT
    }

    public DubheAgentEntry {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        text = text == null ? "" : text;
        toolCallId = toolCallId == null ? "" : toolCallId.trim();
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        // Only an assistant turn has reasoning to replay; dropping it elsewhere keeps a stray value from
        // producing a message shape no provider expects.
        thinking = kind == Kind.ASSISTANT && thinking != null ? thinking : "";
        continuation = kind == Kind.ASSISTANT ? continuation : null;
    }

    public DubheAgentEntry(Kind kind, String text, String toolCallId, List<LLMToolCallPayload> toolCalls) {
        this(kind, text, toolCallId, toolCalls, "", null);
    }

    public DubheAgentEntry(Kind kind, String text) {
        this(kind, text, "", List.of());
    }

    public static DubheAgentEntry assistant(String text) {
        return new DubheAgentEntry(Kind.ASSISTANT, text, "", List.of());
    }

    public static DubheAgentEntry assistant(String text, List<LLMToolCallPayload> calls) {
        return new DubheAgentEntry(Kind.ASSISTANT, text, "", calls);
    }

    public static DubheAgentEntry assistant(
            String text, List<LLMToolCallPayload> calls, String thinking, LLMContinuation continuation) {
        return new DubheAgentEntry(Kind.ASSISTANT, text, "", calls, thinking, continuation);
    }

    public static DubheAgentEntry toolResult(String toolCallId, String text) {
        return new DubheAgentEntry(Kind.TOOL_RESULT, text, toolCallId, List.of());
    }

    /**
     * 运行时写进记录的一条提醒（G86）。它是一次性事实：进了记录就一直在，压缩也压不掉——
     * 提醒的作用是"之后每一步都记得"，被压掉就等于没提醒。
     */
    public static DubheAgentEntry notice(String text) {
        return new DubheAgentEntry(Kind.NOTICE, text);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    public int tokens() {
        // The reasoning is replayed on every later step, so it is part of what the window has to hold;
        // counting only the visible text would under-report the window exactly when reasoning is heavy.
        return DubheAgentTokenEstimator.estimate(text) + DubheAgentTokenEstimator.estimate(thinking);
    }
}