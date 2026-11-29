package com.rheinmetal.tianshu.lab.bridge.intake;

import com.rheinmetal.tianshu.ia.contract.DialogueSessionEventPayload;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.intake.AsrModuleRuntimeControl;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionEventType;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LabDialogueProbeTest {

    @Test
    void awaitRepairOnlySeesWhatArrivedAfterTheMark() {
        LabDialogueProbe probe = probe(() -> Optional.of(control()), () -> { });
        probe.onRepair(repair("before"));
        long mark = probe.repairMark();

        probe.onRepair(repair("after"));

        assertEquals("after", probe.awaitRepair(mark, payload -> true, 500L).orElseThrow().repairedText());
    }

    @Test
    void awaitRepairGivesUpInsteadOfReturningAStaleEntry() {
        LabDialogueProbe probe = probe(() -> Optional.of(control()), () -> { });
        probe.onRepair(repair("before"));
        long mark = probe.repairMark();

        assertTrue(probe.awaitRepair(mark, payload -> true, 50L).isEmpty(),
                "a stale entry must not satisfy a wait that started after it");
    }

    @Test
    void awaitSessionMatchesOnWhatTheCaseAsksFor() {
        LabDialogueProbe probe = probe(() -> Optional.of(control()), () -> { });
        long mark = probe.sessionMark();
        probe.onSession(event("HARD_CLAIM", DialogueSessionEventType.CONVERSATION_CLAIMED));
        probe.onSession(event("LEASE_CONTINUED", DialogueSessionEventType.CONVERSATION_CLAIMED));

        DialogueSessionEventPayload continued = probe.awaitSession(mark,
                payload -> "LEASE_CONTINUED".equals(payload.reasonCode()), 500L).orElseThrow();

        assertEquals("LEASE_CONTINUED", continued.reasonCode());
    }

    @Test
    void injectionReachesTheModule() {
        AtomicInteger injected = new AtomicInteger();
        LabDialogueProbe probe = probe(() -> Optional.of(control(injected)), () -> { });

        assertTrue(probe.inject("伽马你好"));
        assertEquals(1, injected.get());
    }

    @Test
    void withoutTheServiceTheReasonSaysWhichPartIsMissing() {
        LabDialogueProbe probe = probe(Optional::empty, () -> { });

        assertTrue(probe.unavailableReason().contains("runtime control"),
                "a skip reason must name the missing part, not just say unavailable");
    }

    @Test
    void aFailingSubscriptionIsReportedAndNotRetriedOnEveryCase() {
        AtomicInteger attempts = new AtomicInteger();
        LabDialogueProbe probe = probe(() -> Optional.of(control()), () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("topic not registered");
        });

        String first = probe.unavailableReason();
        String second = probe.unavailableReason();

        assertTrue(first.contains("could not subscribe"), first);
        assertTrue(first.contains("topic not registered"), "the failure itself must survive into the skip reason");
        assertEquals(first, second);
        assertEquals(1, attempts.get(), "one attempt per probe: retrying would log the same failure for every case");
    }

    @Test
    void everyParticipantStartsWithNoDeliveries() {
        LabDialogueProbe probe = probe(() -> Optional.of(control()), () -> { });

        assertFalse(probe.deliveries("gamma") > 0);
    }

    // ------------------------------------------------------------------ fixtures

    private static LabDialogueProbe probe(java.util.function.Supplier<Optional<AsrModuleRuntimeControl>> service,
                                          Runnable subscribe) {
        return new LabDialogueProbe(null, service, subscribe, id -> 0);
    }

    private static AsrModuleRuntimeControl control() {
        return control(new AtomicInteger());
    }

    private static AsrModuleRuntimeControl control(AtomicInteger injected) {
        return new AsrModuleRuntimeControl() {
            @Override
            public void releaseInputResources() {
            }

            @Override
            public void reconfigureAudioPipeline() {
            }

            @Override
            public boolean injectRecognizedText(String text) {
                injected.incrementAndGet();
                return text != null && !text.isBlank();
            }
        };
    }

    private static IrResultPayload repair(String text) {
        return new IrResultPayload(text, text, text, List.of(), List.of(), 1, 1L, 0L);
    }

    private static DialogueSessionEventPayload event(String reasonCode, DialogueSessionEventType type) {
        return new DialogueSessionEventPayload(
                "session-1", "local", "module.lab", "gamma",
                DialogueSessionState.CLAIMED, type, null, reasonCode, 0L);
    }
}