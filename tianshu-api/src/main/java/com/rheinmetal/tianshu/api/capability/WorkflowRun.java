package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.tool.ToolError;

import java.util.List;
import java.util.Objects;

/**
 * What actually happened in one workflow run.
 *
 * <p>Carried instead of a bare envelope so a failure can say <em>where</em> it happened: "workflow X (provided by Y)
 * failed at step 2 (modA:aim_at_block): NO_PERMISSION" is actionable, "the workflow failed" is not — and the difference
 * matters most exactly when a composite is shared between modules.</p>
 *
 * <p>A run also carries its <strong>public outputs</strong> and a bounded trace of the nodes that ran. The trace is a
 * diagnostic, not a log: one entry per node with its name, capability and outcome, no parameters and no world
 * snapshots. Only the action that ended a failed or stopped run can attach a report to the run itself.</p>
 */
public record WorkflowRun(
        CapabilityId workflow,
        int executedSteps,
        int totalSteps,
        boolean completed,
        boolean cancelled,
        int failedStep,
        String failure,
        JsonObject outputs,
        List<StepRecord> records,
        ToolError errorCode,
        ActionReport report,
        boolean unconfirmed
) {

    /** How a node left the run: the reason the trace is readable without parsing the detail text. */
    public enum Exit {
        /** Ran and answered. */
        RAN,
        /** Ran and was refused, or could not be dispatched. */
        FAILED,
        /** Passed over because its guard did not hold. */
        SKIPPED,
        /** Asked to stop by a watch, and the run went where the plan said. */
        INTERRUPTED
    }

    /** One node of the trace. */
    public record StepRecord(int index, String node, CapabilityId capability, boolean ok, String detail,
                             Exit exit) {

        /** A record whose exit follows from {@code ok}: ran when it worked, failed otherwise. */
        public StepRecord(int index, String node, CapabilityId capability, boolean ok, String detail) {
            this(index, node, capability, ok, detail, ok ? Exit.RAN : Exit.FAILED);
        }
    }

    public WorkflowRun(CapabilityId workflow, int executedSteps, int totalSteps, boolean completed,
                       boolean cancelled, int failedStep, String failure, JsonObject outputs, List<StepRecord> records,
                       ToolError errorCode, ActionReport report) {
        this(workflow, executedSteps, totalSteps, completed, cancelled, failedStep, failure, outputs, records,
                errorCode, report, false);
    }

    public WorkflowRun(CapabilityId workflow, int executedSteps, int totalSteps, boolean completed,
                       boolean cancelled, int failedStep, String failure, JsonObject outputs, List<StepRecord> records,
                       ToolError errorCode) {
        this(workflow, executedSteps, totalSteps, completed, cancelled, failedStep, failure, outputs, records,
                errorCode, null);
    }

    public WorkflowRun(CapabilityId workflow, int executedSteps, int totalSteps, boolean completed,
                       boolean cancelled, int failedStep, String failure, JsonObject outputs, List<StepRecord> records) {
        this(workflow, executedSteps, totalSteps, completed, cancelled, failedStep, failure, outputs, records,
                completed || cancelled ? null : ToolError.FAILED);
    }

    public WorkflowRun {
        Objects.requireNonNull(workflow, "workflow");
        if (unconfirmed && (completed || cancelled || report != null)) {
            throw new IllegalArgumentException("an unconfirmed action has no terminal receipt");
        }
        failure = failure == null ? "" : failure;
        outputs = outputs == null ? new JsonObject() : outputs;
        records = records == null ? List.of() : List.copyOf(records);
    }

    static WorkflowRun finished(CapabilityId workflow, int executed, int total, JsonObject outputs,
                                List<StepRecord> records) {
        return new WorkflowRun(workflow, executed, total, true, false, -1, "", outputs, records);
    }

    static WorkflowRun failedAt(CapabilityId workflow, int executed, int total, int step, String failure,
                                JsonObject outputs, List<StepRecord> records, ToolError code,
                                ActionReport report, boolean unconfirmed) {
        return new WorkflowRun(workflow, executed, total, false, false, step, failure, outputs, records, code,
                report, unconfirmed);
    }

    static WorkflowRun stoppedAt(CapabilityId workflow, int executed, int total, JsonObject outputs,
                                 List<StepRecord> records, ActionReport report) {
        return new WorkflowRun(workflow, executed, total, false, true, -1, "cancelled after step " + executed,
                outputs, records, ToolError.CANCELLED, report);
    }

    /** The call was refused before any node was dispatched: the world is untouched and the message says why. */
    static WorkflowRun rejected(CapabilityId workflow, int total, String reason) {
        return new WorkflowRun(workflow, 0, total, false, false, -1, reason, new JsonObject(), List.of(), ToolError.INVALID_ARGS);
    }

    /** True when the run needs nobody's attention: either finished, or cancelled on purpose. */
    public boolean ok() {
        return completed || cancelled;
    }

    /** True when the refusal happened before the first node ran. */
    public boolean rejected() {
        return !completed && !cancelled && executedSteps == 0 && failedStep < 0;
    }
}
