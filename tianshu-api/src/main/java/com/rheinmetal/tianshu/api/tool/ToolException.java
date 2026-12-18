package com.rheinmetal.tianshu.api.tool;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.Objects;

/** A typed failure of a tool call; {@link #code()} is the stable, wire-level reason. */
public class ToolException extends RuntimeException {

    private final ToolError code;
    private final ActionReport report;
    private final boolean unconfirmed;

    public ToolException(ToolError code, String message) {
        this(code, message, null, null, false);
    }

    public ToolException(ToolError code, String message, Throwable cause) {
        this(code, message, cause, null, false);
    }

    private ToolException(ToolError code, String message, Throwable cause, ActionReport report, boolean unconfirmed) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
        this.report = report;
        this.unconfirmed = unconfirmed;
    }

    /**
     * The same failure, carrying what the action had already done.
     *
     * <p>A refused or stopped action still leaves a world behind — a half-mined block, a body somewhere other than it
     * set out for. Throwing that away would make the next decision read like nothing happened, which is exactly the
     * case a caller needs the report for.</p>
     */
    public static ToolException carrying(ToolError code, String message, ActionReport report) {
        return new ToolException(code, message, null, report, false);
    }

    /**
     * The caller stopped waiting, and nobody knows whether the work finished.
     *
     * <p>An action reporting its own expiry can supply a final report. When the outcome is unknown,
     * check the world before repeating a write, even if the original request id is available.</p>
     */
    public static ToolException unconfirmed(ToolError code, String message) {
        return new ToolException(code, message, null, null, true);
    }

    /** True when the outcome of this call is unknown rather than failed. */
    public boolean unconfirmed() {
        return unconfirmed;
    }

    /** What the action left behind, or null when no report is available. */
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
