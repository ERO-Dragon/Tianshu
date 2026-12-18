package com.rheinmetal.tianshu.api.tool;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.Objects;

/** A typed failure of a tool call; {@link #code()} is the stable, wire-level reason. */
public class ToolException extends RuntimeException {

    private final ToolError code;
    private final ActionReport report;

    public ToolException(ToolError code, String message) {
        this(code, message, null, null);
    }

    public ToolException(ToolError code, String message, Throwable cause) {
        this(code, message, cause, null);
    }

    private ToolException(ToolError code, String message, Throwable cause, ActionReport report) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
        this.report = report;
    }

    /**
     * The same failure, carrying what the action had already done.
     *
     * <p>A refused or stopped action still leaves a world behind — a half-mined block, a body somewhere other than it
     * set out for. Throwing that away would make the next decision read like nothing happened, which is exactly the
     * case a caller needs the report for.</p>
     */
    public static ToolException carrying(ToolError code, String message, ActionReport report) {
        return new ToolException(code, message, null, report);
    }

    /** What the action left behind, or null when it never started. */
    public ActionReport report() {
        return report;
    }

    /** Message carried by the tool protocol. Domain errors can supply a stable reason identifier. */
    public String wireMessage() {
        return getMessage();
    }

    public ToolError code() {
        return code;
    }
}
