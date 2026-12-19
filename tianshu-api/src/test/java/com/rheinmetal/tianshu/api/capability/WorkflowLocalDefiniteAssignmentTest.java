package com.rheinmetal.tianshu.api.capability;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowLocalDefiniteAssignmentTest {

    @Test
    void rejectsAnEventLocalWhenTheDestinationAlsoHasAnOrdinaryPath() {
        var rule = event().captureAs("incident");
        var steps = List.of(
                WorkflowStep.of("start", "test:start").thenGoTo("retreat"),
                WorkflowStep.of("retreat", "test:retreat")
                        .withArg("incident", WorkflowValue.local("incident")).thenEnd());

        assertInvalid(steps, Map.of(), List.of(rule));
    }

    @Test
    void doesNotTreatAnInterruptedNodesUpdateAsWritten() {
        var steps = List.of(
                WorkflowStep.of("walk", "test:walk")
                        .withUpdate("completed", WorkflowValue.constant(true)).thenGoTo("retreat"),
                WorkflowStep.of("retreat", "test:retreat")
                        .withArg("completed", WorkflowValue.local("completed")).thenEnd());

        assertInvalid(steps, Map.of(), List.of(event().during("walk")));
    }

    @Test
    void doesNotTreatAGuardSkipAsWritingTheSkippedNodesLocal() {
        var step = WorkflowStep.of("prepare", "test:prepare")
                .guardedBy(WorkflowCondition.compare(WorkflowValue.constant(1), WorkflowCondition.Op.EQ,
                        WorkflowValue.constant(1)), "")
                .withUpdate("prepared", WorkflowValue.constant(true)).thenEnd();

        assertInvalid(List.of(step), Map.of("prepared", WorkflowValue.local("prepared")), List.of());
    }

    @Test
    void aLoopBackEdgeCannotInitializeAValueNeededOnFirstEntry() {
        var step = WorkflowStep.of("repeat", "test:repeat")
                .withArg("round", WorkflowValue.local("round"))
                .withUpdate("round", WorkflowValue.constant(1))
                .withRoute("repeat", WorkflowCondition.compare(WorkflowValue.local("round"),
                        WorkflowCondition.Op.LT, WorkflowValue.constant(2)))
                .thenEnd();

        assertInvalid(List.of(step), Map.of(), List.of());
    }

    @Test
    void anEventStreamLocalCannotAlsoBeWrittenByANode() {
        var step = WorkflowStep.of("record", "test:record")
                .withUpdate("history", WorkflowValue.constant("replaced"));
        var stream = WorkflowEventStream.duringRun("test:changed", "body", "history", ignored -> true);

        var failure = assertThrows(IllegalArgumentException.class, () -> new WorkflowDeclaration(
                CapabilityId.of("test", "stream_collision"), "reject ambiguous stream writes",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "Observed entity")),
                List.of(step), Map.of("history", WorkflowValue.local("history")), 1, true, ActorRef.Kind.BODY,
                List.of(), List.of(stream)));
        assertTrue(failure.getMessage().contains("conflicts with another local write"), failure.getMessage());
    }

    private static WorkflowEventRule event() {
        return WorkflowEventRule.duringRun("test:changed", "body", "retreat", ignored -> true);
    }

    private static void assertInvalid(List<WorkflowStep> steps, Map<String, WorkflowValue> outputs,
                                      List<WorkflowEventRule> events) {
        var inputs = List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "Observed entity"));
        var failure = assertThrows(IllegalArgumentException.class, () -> new WorkflowDeclaration(
                CapabilityId.of("test", "local_flow"), "validate local assignment", inputs, steps, outputs,
                1, true, ActorRef.Kind.BODY, events));
        assertTrue(failure.getMessage().contains("not assigned on every path"), failure.getMessage());
    }
}
