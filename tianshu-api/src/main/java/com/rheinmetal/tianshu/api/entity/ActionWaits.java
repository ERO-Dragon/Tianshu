package com.rheinmetal.tianshu.api.entity;

import java.util.List;
import java.util.Locale;

/**
 * How long each long body action may take, in one table.
 *
 * <p>The same numbers have to hold in three places that cannot see each other: the tool policy on the client (how long
 * a caller waits), the executor on the server (when the action gives up), and the reference document a model reads
 * (what it is told). Kept in one place because they drifted once already, and because the rule between them is not
 * obvious: <strong>the action's own budget must run out first</strong>. That ordering is what makes the terminal state
 * truthful — the action reports {@code TIMED_OUT} with its report, instead of the caller's wait cutting the call off
 * with nothing attached.</p>
 *
 * <p>These are engineering budgets, not measured p99s: they cover the slowest common cases with headroom (a block
 * mined with a proper tool, a walk of a few tens of blocks, a held use) and leave the difference as the margin in which
 * a report can still be built and delivered.</p>
 */
public final class ActionWaits {

    /** One action's budget, plus the wait that must outlast it. */
    public record Wait(String tool, long actionMillis, long toolMillis, boolean cancelable) {

        public Wait {
            if (tool == null || tool.isBlank()) {
                throw new IllegalArgumentException("an action budget names its tool");
            }
            if (actionMillis <= 0) {
                throw new IllegalArgumentException("an action budget must be positive: " + actionMillis);
            }
            if (toolMillis <= actionMillis) {
                // The whole point: the caller must still be waiting when the action decides it ran out of time.
                throw new IllegalArgumentException("the wait must outlast the action budget: "
                        + toolMillis + " <= " + actionMillis);
            }
        }

        /** The budget in server ticks, which is what the executor counts. */
        public int actionTicks() {
            return (int) (actionMillis / 50L);
        }

        /** The budget in whole seconds, which is what a document says. */
        public long actionSeconds() {
            return actionMillis / 1_000L;
        }

        /** The wait in whole seconds. */
        public long waitSeconds() {
            return toolMillis / 1_000L;
        }

        /** The sentence a reference document uses, so the number in prose comes from this table too. */
        public String documentedWait() {
            return String.format(Locale.ROOT, "工具等待上限为 %d 秒", waitSeconds());
        }
    }

    /** Breaking one block: the slowest harvestable blocks with a proper tool, with room for the report. */
    public static final Wait MINE = new Wait("entity.mine", 60_000L, 70_000L, true);

    /** One walk to a destination; longer journeys belong to a route, not to a single move. */
    public static final Wait MOVE = new Wait("entity.move", 30_000L, 35_000L, true);

    /** One held use; vanilla holds last about a second, so this is a ceiling rather than an expectation. */
    public static final Wait ITEM_USE = new Wait("entity.item.use", 20_000L, 25_000L, true);

    /** Every action with a budget, so a test can walk the whole table instead of listing it again. */
    public static final List<Wait> ALL = List.of(MINE, MOVE, ITEM_USE);

    private ActionWaits() {
    }
}
