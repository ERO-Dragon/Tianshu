package com.rheinmetal.tianshu.api.server;

import com.rheinmetal.tianshu.api.game.ActionReport;

/**
 * The outcome of one server-side action request.
 *
 * <p>{@code report} describes the state the command left behind, under the same shape the body actions use: a
 * {@code setblock} reports the block it changed, {@code give} the inventory it landed in. Null when the request was
 * refused before anything ran.</p>
 */
public record ServerActionResult(Status status, String message, ActionReport report) {

    public enum Status {
        /** Executed. */
        OK,
        /** The player is not allowed to run this action. */
        DENIED,
        /** The action is switched off in the server configuration. */
        DISABLED,
        /** The parameters were invalid; nothing was executed. */
        INVALID,
        /** The action was attempted and failed. */
        FAILED,
        /** The current world does not provide a resource required by the action. */
        UNAVAILABLE
    }

    public ServerActionResult {
        status = status == null ? Status.FAILED : status;
        message = message == null ? "" : message.trim();
    }

    public static ServerActionResult ok(String message) {
        return new ServerActionResult(Status.OK, message);
    }

    public static ServerActionResult of(Status status, String message) {
        return new ServerActionResult(status, message);
    }

    public ServerActionResult(Status status, String message) {
        this(status, message, null);
    }

    public ServerActionResult withReport(ActionReport report) {
        return new ServerActionResult(status, message, report);
    }
}
