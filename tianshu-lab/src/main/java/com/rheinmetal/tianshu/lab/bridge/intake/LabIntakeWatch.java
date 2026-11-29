package com.rheinmetal.tianshu.lab.bridge.intake;

import com.rheinmetal.tianshu.ia.contract.DialogueSessionEventPayload;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.intake.AsrModuleRuntimeControl;
import com.rheinmetal.tianshu.lab.LabModuleControl;
import com.rheinmetal.tianshu.lab.LabProtocolAdapter;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Connects the bench to Intake's two broadcast topics and hands the result to a {@link LabDialogueProbe}.
 *
 * <p>It lives beside the probe rather than inside the bench module for one reason: the module's own surface stays
 * one field wide. Everything that knows about Intake — the topic names, the payload classes, the subscription
 * policy — is in this package, so a change on the Intake side lands here and nowhere else.</p>
 *
 * <p>Subscriptions are made lazily, on the first acceptance case that needs a turn, because Intake registers its
 * topics during its own registration: subscribing before that would fail for a reason that says nothing about the
 * bench. A failure is reported as the probe's unavailable reason, which the case then prints as its skip note.</p>
 */
public final class LabIntakeWatch {

    private LabIntakeWatch() {
    }

    /** Builds the probe and publishes it to the cases; call from the module's start. */
    public static void install(LabProtocolAdapter adapter,
                               LabModuleControl control,
                               Supplier<Optional<AsrModuleRuntimeControl>> injection,
                               ToIntFunction<String> deliveries) {
        if (adapter == null || control == null) {
            return;
        }
        LabDialogueProbe probe = new LabDialogueProbe(control, injection, () -> subscribe(adapter), deliveries);
        LabDialogueProbe.install(probe);
    }

    /** Drops the probe; call from the module's destroy. */
    public static void clear() {
        LabDialogueProbe.clear();
    }

    private static void subscribe(LabProtocolAdapter adapter) {
        LabDialogueProbe probe = LabDialogueProbe.acquire().orElse(null);
        if (probe == null) {
            return;
        }
        adapter.subscribeIrResults((envelope, context) -> recordRepair(probe, envelope));
        adapter.subscribeSessionEvents((envelope, context) -> recordSession(probe, envelope));
    }

    private static void recordRepair(LabDialogueProbe probe, TianshuEnvelope envelope) {
        if (envelope.payload() instanceof IrResultPayload payload) {
            probe.onRepair(payload);
        }
    }

    private static void recordSession(LabDialogueProbe probe, TianshuEnvelope envelope) {
        if (envelope.payload() instanceof DialogueSessionEventPayload payload) {
            probe.onSession(payload);
        }
    }
}