package com.rheinmetal.tianshu.api.game;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;

import java.util.List;

/**
 * Observations made while an action ran. The outcome describes execution, and changed
 * describes measured differences. A command can succeed without an observable change.
 * Gains and losses are net quantities across carried and worn slots. Ground drops are separate.
 * Check attribution before drawing conclusions from an empty list.
 */
public record ActionReport(
        ActionSubject subject,
        ActionOutcome outcome,
        ActionAttribution attribution,
        String detail,
        ActorStatus body,
        List<InventoryEntry> gained,
        List<InventoryEntry> lost,
        List<DroppedItem> drops,
        List<BlockChange> blocks,
        ItemInspectResult held,
        boolean changed) {

    public static final ActionReport NONE = of(ActionSubject.BODY, ActionOutcome.NO_EFFECT, "");

    public ActionReport {
        subject = subject == null ? ActionSubject.BODY : subject;
        outcome = outcome == null ? ActionOutcome.NO_EFFECT : outcome;
        attribution = attribution == null ? ActionAttribution.PARTIAL : attribution;
        detail = detail == null ? "" : detail;
        gained = gained == null ? List.of() : List.copyOf(gained);
        lost = lost == null ? List.of() : List.copyOf(lost);
        drops = drops == null ? List.of() : List.copyOf(drops);
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        changed = changed || !gained.isEmpty() || !lost.isEmpty() || !drops.isEmpty()
                || blocks.stream().anyMatch(BlockChange::changed);
    }

    public ActionReport(ActionSubject subject, ActionOutcome outcome, ActionAttribution attribution,
                        String detail, ActorStatus body, List<InventoryEntry> gained, List<InventoryEntry> lost,
                        List<DroppedItem> drops, List<BlockChange> blocks, ItemInspectResult held) {
        this(subject, outcome, attribution, detail, body, gained, lost, drops, blocks, held, false);
    }

    /** An outcome without observations. */
    public static ActionReport of(ActionSubject subject, ActionOutcome outcome, String detail) {
        return new ActionReport(subject, outcome, ActionAttribution.UNKNOWN, detail, null,
                List.of(), List.of(), List.of(), List.of(), null);
    }

    /** A synchronous operation can claim only effects it actually observed. */
    public ActionReport exact() {
        if (attribution != ActionAttribution.PARTIAL) {
            return this;
        }
        return new ActionReport(subject, outcome, ActionAttribution.EXACT, detail, body, gained, lost, drops,
                blocks, held, changed);
    }
}
