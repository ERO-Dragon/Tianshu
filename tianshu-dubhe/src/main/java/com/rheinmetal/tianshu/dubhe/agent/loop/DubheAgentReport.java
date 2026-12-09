package com.rheinmetal.tianshu.dubhe.agent.loop;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What the agent hands back for one task (G52).
 *
 * <p>Four fields, no enum: the state is derived from which of them is present. The prompt asks for brevity; the
 * only hard rule here is a token ceiling that exists to stop a runaway answer from flooding speech and history,
 * not to shape normal answers.</p>
 *
 * <p>{@code handoff} is not a fourth kind of answer: it means "this task is not mine" and the runtime moves the
 * same task to another specialist (G84). It is never spoken to the player — the specialist that finally does the
 * work produces the only report the player hears.</p>
 *
 * @param result    what was accomplished; self-contained and checkable
 * @param block     why it could not be done (a human sentence), or blank
 * @param need      a decision the player must make, or blank
 * @param truncated whether the ceiling cut the text; a truncation is a model failure worth logging
 * @param handoff   the specialist id this task belongs to instead, or blank
 */
public record DubheAgentReport(String result, String block, String need, boolean truncated, String handoff) {

    /** Ceiling for the whole report; normal answers are far below it. */
    public static final int MAX_TOKENS = 400;
    /** A handoff carries an id, not prose; anything longer than this is the model rambling. */
    private static final int MAX_HANDOFF = 64;

    public DubheAgentReport {
        result = result == null ? "" : result.trim();
        block = block == null ? "" : block.trim();
        need = need == null ? "" : need.trim();
        // An id, not a sentence: keep the first token so a chatty model cannot smuggle prose through.
        handoff = handoff == null ? "" : handoff.trim();
        if (handoff.length() > MAX_HANDOFF || handoff.indexOf(' ') >= 0) {
            handoff = handoff.isEmpty() ? "" : handoff.split("\\s+", 2)[0];
        }
        if (handoff.length() > MAX_HANDOFF) {
            handoff = handoff.substring(0, MAX_HANDOFF);
        }
        // A handoff is a statement in itself: no result, no reason, but not an empty report either.
        if (result.isEmpty() && block.isEmpty() && need.isEmpty() && handoff.isEmpty()) {
            throw new IllegalArgumentException("a report must say something: result, block, need or handoff");
        }
    }

    public DubheAgentReport(String result, String block, String need) {
        this(result, block, need, false, "");
    }

    public boolean hasResult() {
        return !result.isEmpty();
    }

    public boolean hasBlock() {
        return !block.isEmpty();
    }

    /** 这次不是我的活，该交给 {@link #handoff()} 那个专席（G84）。 */
    public boolean hasHandoff() {
        return !handoff.isEmpty();
    }

    /**
     * The one line Chat speaks and appends to history: the result, or the block reason when nothing was done,
     * with the pending decision appended when there is one.
     */
    public String speech() {
        StringBuilder line = new StringBuilder(hasResult() ? result : block);
        if (!need.isEmpty()) {
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(need);
        }
        return line.toString();
    }

    /** Applies the ceiling per field; the flag records that a model failure had to be cut. */
    public DubheAgentReport clamped() {
        String boundedResult = clamp(result);
        String boundedBlock = clamp(block);
        String boundedNeed = clamp(need);
        boolean cut = !boundedResult.equals(result) || !boundedBlock.equals(block) || !boundedNeed.equals(need);
        return cut ? new DubheAgentReport(boundedResult, boundedBlock, boundedNeed, true, handoff) : this;
    }

    /**
     * Parses the final answer. A model may wrap the JSON in prose or fences; the first object is taken, and a
     * payload with none of the keys fails instead of becoming an empty success.
     */
    public static DubheAgentReport fromJson(String raw) {
        String text = raw == null ? "" : raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("no report object in the answer");
        }
        JsonObject body = JsonParser.parseString(text.substring(start, end + 1)).getAsJsonObject();
        return new DubheAgentReport(
                string(body, "result"), string(body, "block"), string(body, "need"), false, string(body, "handoff"));
    }

    private static String string(JsonObject body, String key) {
        JsonElement value = body.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static String clamp(String text) {
        if (DubheAgentTokenEstimator.estimate(text) <= MAX_TOKENS) {
            return text;
        }
        // Coarse head trim: the report is short by design, so a cut here already means the model misbehaved.
        int end = text.length();
        while (end > 0 && DubheAgentTokenEstimator.estimate(text.substring(0, end)) > MAX_TOKENS) {
            end -= Math.max(1, end / 20);
        }
        return text.substring(0, end).trim();
    }
}