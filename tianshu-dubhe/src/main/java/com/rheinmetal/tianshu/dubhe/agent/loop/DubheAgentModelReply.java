package com.rheinmetal.tianshu.dubhe.agent.loop;

import com.rheinmetal.tianshu.weaving.contract.LLMContinuation;

import java.util.List;

/**
 * What one model step produced: words, skill calls, or the final report.
 *
 * <p>A step is either "still working" (it calls skills) or "finished" (it carries a report); the two are never
 * mixed, because a report produced alongside calls would make the run end before the calls were executed.</p>
 *
 * <p>{@code thinking} and {@code continuation} are the provider's reasoning, copied verbatim from its result. The
 * loop does not interpret them; it hands them to the transcript so the next request can replay them in the same
 * shape. A step that finishes the run carries none, because there is no later request to replay into.</p>
 */
public record DubheAgentModelReply(
        String text,
        List<DubheSkillCall> calls,
        DubheAgentReport report,
        String thinking,
        LLMContinuation continuation
) {

    public DubheAgentModelReply {
        text = text == null ? "" : text.trim();
        calls = calls == null ? List.of() : List.copyOf(calls);
        thinking = thinking == null ? "" : thinking;
        if (calls.isEmpty() && report == null) {
            throw new IllegalArgumentException("a finished reply must carry a report");
        }
        if (!calls.isEmpty() && report != null) {
            throw new IllegalArgumentException("a reply that calls skills cannot also be the final report");
        }
        if (calls.isEmpty()) {
            // The final answer is never replayed, so a continuation bound to it would only be dead weight.
            thinking = "";
            continuation = null;
        }
    }

    public DubheAgentModelReply(String text, List<DubheSkillCall> calls, DubheAgentReport report) {
        this(text, calls, report, "", null);
    }

    public static DubheAgentModelReply calls(List<DubheSkillCall> calls) {
        return new DubheAgentModelReply("", calls, null);
    }

    /** A step that calls skills, keeping the reasoning the next request has to replay. */
    public static DubheAgentModelReply calls(
            String text, List<DubheSkillCall> calls, String thinking, LLMContinuation continuation) {
        return new DubheAgentModelReply(text, calls, null, thinking, continuation);
    }

    public static DubheAgentModelReply finished(DubheAgentReport report) {
        return new DubheAgentModelReply("", List.of(), report);
    }

    public boolean finished() {
        return calls.isEmpty();
    }
}