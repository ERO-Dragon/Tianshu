package com.rheinmetal.tianshu.dubhe.agent.loop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The task memo written by compaction (G92): three plain-language lines, not JSON.
 *
 * <p>Why prose sections and not a JSON object: the agent reads this block on every step, so braces and field
 * names are pure overhead, and a model that sees {@code {"done":[...]}} treats it as data it must decode rather
 * than as "what I already did". Three labelled lines are cheaper to read and cheaper to write.</p>
 *
 * <p>The memo is not a history: a todo that is finished leaves, and when nothing is left the whole memo
 * disappears. Facts are kept only while they relate to an open todo — that is what keeps it from growing
 * without bound across tasks.</p>
 *
 * @param todo     what is still to be done; the first entry is the task's headline goal
 * @param progress what is already done or blocked, results only, never the process
 * @param facts    what is known and relevant to the open todo
 */
public record DubheAgentDigest(
        List<String> todo,
        List<String> progress,
        List<String> facts
) {

    /** Section labels in both shipped languages; parsing accepts either, rendering uses the first. */
    private static final List<String> TODO_LABELS = List.of("待办", "TODO");
    private static final List<String> PROGRESS_LABELS = List.of("进度", "PROGRESS");
    private static final List<String> FACT_LABELS = List.of("关键事实", "FACTS");
    private static final String SEPARATOR = "；";
    private static final String NOTHING = "无";

    public DubheAgentDigest {
        todo = clean(todo);
        progress = clean(progress);
        facts = clean(facts);
    }

    /** No open work: nothing left to remember, so the memo is dropped instead of carried. */
    public boolean hasOpenWork() {
        return !todo.isEmpty();
    }

    /** The block the agent sees, one line per section; an empty section renders as 无 rather than disappearing. */
    public String render() {
        return TODO_LABELS.get(0) + "：" + join(todo) + "\n"
                + PROGRESS_LABELS.get(0) + "：" + join(progress) + "\n"
                + FACT_LABELS.get(0) + "：" + join(facts);
    }

    public int tokens() {
        return DubheAgentTokenEstimator.estimate(render());
    }

    /** Parses the memo the compaction prompt produced; input with no recognizable section throws. */
    public static DubheAgentDigest fromText(String text) {
        List<String> todo = new ArrayList<>();
        List<String> progress = new ArrayList<>();
        List<String> facts = new ArrayList<>();
        boolean seen = false;
        for (String rawLine : (text == null ? "" : text).split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (take(line, TODO_LABELS, todo)) {
                seen = true;
            } else if (take(line, PROGRESS_LABELS, progress)) {
                seen = true;
            } else if (take(line, FACT_LABELS, facts)) {
                seen = true;
            }
        }
        if (!seen) {
            throw new IllegalArgumentException("memo has no todo/progress/facts section");
        }
        return new DubheAgentDigest(todo, progress, facts);
    }

    private static boolean take(String line, List<String> labels, List<String> into) {
        for (String label : labels) {
            if (line.regionMatches(true, 0, label, 0, label.length())) {
                String rest = line.substring(label.length()).replaceFirst("^[:：]", "");
                into.addAll(split(rest));
                return true;
            }
        }
        return false;
    }

    private static List<String> split(String value) {
        List<String> items = new ArrayList<>();
        for (String part : value.split("[；;\\n]")) {
            String item = part.trim();
            while (item.startsWith("-") || item.startsWith("•")) {
                item = item.substring(1).trim();
            }
            if (!item.isEmpty() && !NOTHING.equals(item) && !"none".equals(item.toLowerCase(Locale.ROOT))) {
                items.add(item);
            }
        }
        return items;
    }

    private static String join(List<String> values) {
        return values.isEmpty() ? NOTHING : String.join(SEPARATOR, values);
    }

    private static List<String> clean(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String item = value == null ? "" : value.trim();
            if (!item.isEmpty()) {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }
}