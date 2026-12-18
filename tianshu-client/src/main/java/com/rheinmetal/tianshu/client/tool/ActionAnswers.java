package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

/** Maps every body action to the tool protocol before a workflow decides whether to advance. */
final class ActionAnswers {

    private ActionAnswers() {
    }

    static ActionResult settled(ActionResult result) {
        return settled(result, result.outcome(), result.detail(), result.report());
    }

    static MoveResult settled(MoveResult result) {
        return settled(result, result.outcome(), result.detail(), result.report());
    }

    private static <T> T settled(T result, ActionOutcome outcome, String detail, ActionReport report) {
        return switch (outcome) {
            case DONE, NO_EFFECT -> result;
            case STOPPED -> throw ToolException.carrying(ToolError.CANCELLED, detail, report);
            case TIMED_OUT -> throw ToolException.carrying(ToolError.TIMEOUT, detail, report);
            case REJECTED, FAILED -> throw ToolException.carrying(ToolError.FAILED, detail, report);
        };
    }
}
