package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.Objects;

/**
 * Where a move ended. {@code position} is the body's position after the attempt, even when it did not arrive.
 *
 * <p>{@code report} carries the state the walk left behind — the health a fall cost, most of all. A walk that reports
 * only its final position leaves the damage it took to be discovered later, by a query the caller has to know to make.</p>
 */
public record MoveResult(ActionOutcome outcome, ActorPosition position, String detail, ActionReport report) {

    public MoveResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(detail, "detail");
    }

    public MoveResult(ActionOutcome outcome, ActorPosition position, String detail) {
        this(outcome, position, detail, null);
    }

    public MoveResult withReport(ActionReport report) {
        return new MoveResult(outcome, position, detail, report);
    }
}
