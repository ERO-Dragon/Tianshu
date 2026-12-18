package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.Objects;

/**
 * The result of an action that does not move the body.
 *
 * <p>{@code report} is the state the action left behind; see {@link ActionReport}. It is null where there is nothing to
 * describe (a refusal that touched nothing), and then it is left out of the wire form entirely.</p>
 */
public record ActionResult(ActionOutcome outcome, String detail, ActionReport report) {

    public ActionResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(detail, "detail");
    }

    public ActionResult(ActionOutcome outcome, String detail) {
        this(outcome, detail, null);
    }

    public ActionResult withReport(ActionReport report) {
        return new ActionResult(outcome, detail, report);
    }

    public static ActionResult done(String detail) {
        return new ActionResult(ActionOutcome.DONE, detail);
    }

    public static ActionResult rejected(String detail) {
        return new ActionResult(ActionOutcome.REJECTED, detail);
    }

    public static ActionResult failed(String detail) {
        return new ActionResult(ActionOutcome.FAILED, detail);
    }
}
