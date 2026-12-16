package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.host.ClientTextProvider;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.ia.contract.DialogueSessionEventPayload;
import com.rheinmetal.tianshu.ia.contract.IrModuleMatch;
import com.rheinmetal.tianshu.ia.contract.IrObjectMatch;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.lab.LabModuleControl;
import com.rheinmetal.tianshu.lab.bridge.intake.LabDialogueProbe;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueHoldTier;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionEventType;

import java.util.List;

/**
 * What the bench can prove about one dialogue turn without a microphone.
 *
 * <p>Every case feeds Intake one utterance through its debug injection, which publishes on the same topic a
 * recognised sentence uses, and then reads the two things Intake broadcasts for it: the repair result and the
 * arbiter's session events. That is the public contract — the bench subscribes to topics and registers participants,
 * it never reads Intake's registry or its policy.</p>
 *
 * <p>What these cases deliberately do <b>not</b> claim is capture: the microphone, the audio pipeline and the engine
 * are outside a headless bench, and a case that pretended otherwise would make the gap invisible. They are listed as
 * uncovered in the report, with the manual procedure that does cover them.</p>
 *
 * <p>Determinism comes from removing the conditions the bench cannot steer. The player's crosshair is not the bench's
 * to point, and the held item is the player's to choose, so a wake-word turn is made unambiguous by unregistering the
 * crosshair participant and by giving the held-item participant an item nobody carries. Both are restored in a
 * {@code finally}: an acceptance run that leaves the bench altered makes the next manual check a lie.</p>
 */
public final class DialogueAcceptanceCases {

    private static volatile ClientTextProvider texts = ClientTextProvider.NOOP;

    /** The wake words the bench registers for gamma; spoken in the cases that need an utterance claim. */
    private static final String GAMMA_WORDS = "伽马,gamma";
    /** A held item no player carries, so the held-item participant stays registered but never claims. */
    private static final String UNCLAIMABLE_ITEM = "minecraft:bedrock";
    /** The bench's page default; every case that changes it puts it back. */
    private static final String BENCH_HELD_ITEM = "minecraft:diamond";
    private static final long IR_TIMEOUT_MILLIS = 5_000L;
    private static final long SESSION_TIMEOUT_MILLIS = 8_000L;

    private DialogueAcceptanceCases() {
    }

    public static void bind(ClientTextProvider provider) {
        texts = provider == null ? ClientTextProvider.NOOP : provider;
    }

    public static List<AcceptanceCase> all() {
        return List.of(
                repairResolvesAnItemMention(),
                repairReportsAWakeWordHit(),
                aPlainSentenceCarriesNoEvidence(),
                anEnglishAliasResolves(),
                anEnglishWordThatOnlyLooksLikeAnAliasDoesNotMatch(),
                aWakeWordTakesTheTurn(),
                anUnclaimedTurnDoesNotGoToTheBench(),
                aLiveLeaseContinuesTheTurn(),
                onlyTheOwnerReceivesTheBody(),
                theOwnerCanExtendAndReleaseItsSession(),
                anEnglishWakeWordTakesTheTurn());
    }

    // ------------------------------------------------------------------ repair

    private static AcceptanceCase repairResolvesAnItemMention() {
        String id = "ACC-IR-1";
        String title = "both objects in the utterance resolve in mention order";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            long mark = probe.repairMark();
            String diamondName = localizedItemName("diamond");
            String chestName = localizedItemName("chest");
            String utterance = diamondName + " " + chestName;
            if (!probe.inject(utterance)) {
                return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
            }
            java.util.Optional<IrResultPayload> first = probe.awaitRepair(mark,
                    payload -> utterance.equals(payload.rawText()), IR_TIMEOUT_MILLIS);
            IrResultPayload repair = first
                    .filter(payload -> payload.objectMatches().stream().map(IrObjectMatch::registryId).toList()
                            .equals(List.of("minecraft:diamond", "minecraft:chest")))
                    .orElse(null);
            if (repair == null) {
                // What was actually resolved belongs in the failure: "expected both in mention order" alone cannot
                // tell a resolver that found neither from one that found them in the other order.
                return AcceptanceOutcome.fail(id, title, "expected both diamond and chest in mention order, saw "
                        + first.map(payload -> payload.objectMatches().stream().map(IrObjectMatch::registryId)
                                .toList().toString()).orElse("<no repair>"));
            }
            if (repair.repairedText().contains("minecraft:")) {
                return AcceptanceOutcome.fail(id, title,
                        "the registry id leaked into the sentence a prompt would show: " + repair.repairedText());
            }
            return AcceptanceOutcome.pass(id, title,
                    "matched diamond and chest, spoken=" + spoken(repair, "minecraft:chest") + " resolved to minecraft:chest, text kept as "
                            + repair.repairedText());
        });
    }

    private static AcceptanceCase repairReportsAWakeWordHit() {
        String id = "ACC-IR-2";
        String title = "the bench's wake word is reported as a wake-kind module match";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            long mark = probe.repairMark();
            try {
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                String utterance = "gamma " + localizedItemName("chest");
                if (!probe.inject(utterance)) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                IrResultPayload repair = probe.awaitRepair(mark,
                        payload -> utterance.equals(payload.rawText())
                                && payload.moduleMatches().stream().anyMatch(DialogueAcceptanceCases::isBenchWake),
                        IR_TIMEOUT_MILLIS).orElse(null);
                if (repair == null) {
                    return AcceptanceOutcome.fail(id, title,
                            "the wake word was not reported in moduleMatches; participants=" + control.registeredParticipants());
                }
                if (!repair.objectMatches().stream().map(IrObjectMatch::registryId).toList().equals(List.of("minecraft:chest"))) {
                    return AcceptanceOutcome.fail(id, title, "unexpected objects in the wake utterance: " + repair.objectMatches());
                }
                IrModuleMatch hit = repair.moduleMatches().stream()
                        .filter(DialogueAcceptanceCases::isBenchWake).findFirst().orElseThrow();
                return AcceptanceOutcome.pass(id, title,
                        "spoken=" + hit.spokenWord() + " matched registered=" + hit.registeredWord() + " as " + hit.kind());
            } finally {
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase aPlainSentenceCarriesNoEvidence() {
        String id = "ACC-IR-3";
        String title = "a sentence with nothing to match carries no evidence";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            long mark = probe.repairMark();
            if (!probe.inject("你好呀")) {
                return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
            }
            IrResultPayload repair = probe.awaitRepair(mark, payload -> true, IR_TIMEOUT_MILLIS).orElse(null);
            if (repair == null) {
                return AcceptanceOutcome.fail(id, title, "no repair result arrived");
            }
            boolean benchMatched = repair.moduleMatches().stream().anyMatch(DialogueAcceptanceCases::isBenchWake);
            boolean objectMatched = !repair.objectMatches().isEmpty();
            if (benchMatched || objectMatched) {
                return AcceptanceOutcome.fail(id, title,
                        "a plain sentence produced evidence: modules=" + repair.moduleMatches()
                                + " objects=" + repair.objectMatches());
            }
            return AcceptanceOutcome.pass(id, title, "repaired text kept, no module or object evidence");
        });
    }

    private static AcceptanceCase anEnglishAliasResolves() {
        String id = "ACC-IR-4";
        String title = "an English two-word alias resolves to its registry id";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            long mark = probe.repairMark();
            if (!probe.inject("diamond sword")) {
                return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
            }
            IrResultPayload repair = probe.awaitRepair(mark,
                    payload -> payload.objectMatches().stream()
                            .anyMatch(match -> "minecraft:diamond_sword".equals(match.registryId())),
                    IR_TIMEOUT_MILLIS).orElse(null);
            if (repair == null) {
                return AcceptanceOutcome.fail(id, title, "no repair result naming minecraft:diamond_sword arrived");
            }
            if (!"diamond sword".equals(spoken(repair, "minecraft:diamond_sword"))
                    || !"diamond sword".equals(repair.repairedText()) || repair.objectMatches().size() != 1) {
                return AcceptanceOutcome.fail(id, title, "the English alias or its evidence changed: " + repair.objectMatches());
            }
            return AcceptanceOutcome.pass(id, title, "spoken=diamond sword resolved to minecraft:diamond_sword");
        });
    }

    private static AcceptanceCase anEnglishWordThatOnlyLooksLikeAnAliasDoesNotMatch() {
        String id = "ACC-IR-5";
        String title = "a word that merely starts with an English alias does not resolve";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            long mark = probe.repairMark();
            if (!probe.inject("chestnut")) {
                return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
            }
            IrResultPayload repair = probe.awaitRepair(mark, payload -> true, IR_TIMEOUT_MILLIS).orElse(null);
            if (repair == null) {
                return AcceptanceOutcome.fail(id, title, "no repair result arrived");
            }
            boolean chestMatched = repair.objectMatches().stream()
                    .anyMatch(match -> "minecraft:chest".equals(match.registryId()));
            if (chestMatched) {
                return AcceptanceOutcome.fail(id, title,
                        "a word that only contains the alias resolved to minecraft:chest: " + repair.objectMatches());
            }
            return AcceptanceOutcome.pass(id, title, "chestnut stayed unmatched, text kept as " + repair.repairedText());
        });
    }

    // ------------------------------------------------------------------ arbitration

    private static AcceptanceCase aWakeWordTakesTheTurn() {
        String id = "ACC-DLG-1";
        String title = "a wake word claims the turn for the participant that registered it";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            try {
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                long mark = probe.sessionMark();
                if (!probe.inject("伽马，打开箱子")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                DialogueSessionEventPayload claimed = probe.awaitSession(mark,
                        event -> isBenchParticipant(event, "gamma") && event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).orElse(null);
                if (claimed == null) {
                    return AcceptanceOutcome.fail(id, title, "gamma never claimed the turn");
                }
                return AcceptanceOutcome.pass(id, title,
                        "owner=" + claimed.ownerParticipantId() + " reason=" + claimed.reasonCode()
                                + " state=" + claimed.state());
            } finally {
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase anUnclaimedTurnDoesNotGoToTheBench() {
        String id = "ACC-DLG-2";
        String title = "a turn nobody claims is never handed to a bench participant";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            try {
                // No lease either: the case is about a turn with no claim and no holder behind it.
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                control.unregisterParticipant("alpha");
                long mark = probe.sessionMark();
                if (!probe.inject("今天天气不错")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                DialogueSessionEventPayload resolved = probe.awaitSession(mark,
                        event -> event.eventType() == DialogueSessionEventType.CONVERSATION_REJECTED
                                || event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).orElse(null);
                if (resolved == null) {
                    return AcceptanceOutcome.fail(id, title, "the turn was never resolved");
                }
                if (isBenchParticipant(resolved, "alpha") || isBenchParticipant(resolved, "beta")
                        || isBenchParticipant(resolved, "gamma")) {
                    return AcceptanceOutcome.fail(id, title,
                            "an unclaimed turn went to " + resolved.ownerParticipantId());
                }
                return AcceptanceOutcome.pass(id, title,
                        "resolved as " + resolved.eventType() + " reason=" + resolved.reasonCode()
                                + " owner=" + resolved.ownerParticipantId());
            } finally {
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase aLiveLeaseContinuesTheTurn() {
        String id = "ACC-DLG-3";
        String title = "a live lease keeps a turn the participant no longer claims";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            try {
                useWakeWordOnly(control, DialogueHoldTier.TEN_SECONDS);
                long first = probe.sessionMark();
                if (!probe.inject("伽马你好")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the first utterance");
                }
                boolean claimed = probe.awaitSession(first,
                        event -> isBenchParticipant(event, "gamma")
                                && event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).isPresent();
                if (!claimed) {
                    return AcceptanceOutcome.fail(id, title, "the first turn did not establish a lease");
                }
                long second = probe.sessionMark();
                if (!probe.inject("你好")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the second utterance");
                }
                DialogueSessionEventPayload continued = probe.awaitSession(second,
                        event -> isBenchParticipant(event, "gamma")
                                && "LEASE_CONTINUED".equals(event.reasonCode()),
                        SESSION_TIMEOUT_MILLIS).orElse(null);
                if (continued == null) {
                    return AcceptanceOutcome.fail(id, title,
                            "the second turn did not continue the lease; expected reason LEASE_CONTINUED");
                }
                return AcceptanceOutcome.pass(id, title,
                        "owner=" + continued.ownerParticipantId() + " reason=" + continued.reasonCode());
            } finally {
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase onlyTheOwnerReceivesTheBody() {
        String id = "ACC-DLG-4";
        String title = "only the winner's capability receives the body";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            try {
                // beta stays registered the whole time: it simply never meets its condition.
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                int betaBefore = probe.deliveries("beta");
                int gammaBefore = probe.deliveries("gamma");
                long mark = probe.sessionMark();
                if (!probe.inject("伽马，打开箱子")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                boolean claimed = probe.awaitSession(mark,
                        event -> isBenchParticipant(event, "gamma")
                                && event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).isPresent();
                if (!claimed) {
                    return AcceptanceOutcome.fail(id, title, "gamma never claimed the turn");
                }
                // The delivery follows the claim on the same lane; give it the same budget the claim had.
                long deadline = System.currentTimeMillis() + 5_000L;
                while (System.currentTimeMillis() < deadline && probe.deliveries("gamma") == gammaBefore) {
                    Thread.sleep(25L);
                }
                int betaAfter = probe.deliveries("beta");
                int gammaAfter = probe.deliveries("gamma");
                if (gammaAfter == gammaBefore) {
                    return AcceptanceOutcome.fail(id, title, "the winner received no delivery");
                }
                if (betaAfter != betaBefore) {
                    return AcceptanceOutcome.fail(id, title,
                            "a participant that did not win still received the body (beta " + betaBefore + " -> " + betaAfter + ")");
                }
                return AcceptanceOutcome.pass(id, title,
                        "gamma " + gammaBefore + " -> " + gammaAfter + ", beta stayed " + betaBefore);
            } finally {
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase theOwnerCanExtendAndReleaseItsSession() {
        String id = "ACC-DLG-5";
        String title = "the owner can extend the processing window and release the session";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            boolean autoRelease = control.autoRelease();
            try {
                control.setAutoRelease(false);
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                int handOversBefore = probe.deliveries("gamma");
                long claimMark = probe.sessionMark();
                if (!probe.inject("伽马你好")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                DialogueSessionEventPayload claimed = probe.awaitSession(claimMark,
                        event -> isBenchParticipant(event, "gamma")
                                && event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).orElse(null);
                if (claimed == null) {
                    return AcceptanceOutcome.fail(id, title, "gamma never claimed the turn");
                }
                // The claim event is published before the body is handed over, and the bench's own session handle is
                // set by that hand-over. Extending before it lands would ask to extend a session it does not name yet.
                long handOver = System.currentTimeMillis() + 5_000L;
                while (System.currentTimeMillis() < handOver && probe.deliveries("gamma") <= handOversBefore) {
                    Thread.sleep(25L);
                }
                if (probe.deliveries("gamma") <= handOversBefore) {
                    return AcceptanceOutcome.fail(id, title, "the turn was claimed but never delivered");
                }
                String sessionId = claimed.sessionId();
                long extendMark = probe.sessionMark();
                control.extendCurrentSession();
                boolean extended = probe.awaitSession(extendMark,
                        event -> sessionId.equals(event.sessionId()) && "PROCESSING_EXTENDED".equals(event.reasonCode()),
                        SESSION_TIMEOUT_MILLIS).isPresent();
                long releaseMark = probe.sessionMark();
                control.releaseCurrentSession();
                boolean released = probe.awaitSession(releaseMark,
                        event -> sessionId.equals(event.sessionId())
                                && event.eventType() == DialogueSessionEventType.CONVERSATION_RELEASED,
                        SESSION_TIMEOUT_MILLIS).isPresent();
                if (!extended || !released) {
                    return AcceptanceOutcome.fail(id, title,
                            "extend=" + extended + " release=" + released + " for session " + sessionId);
                }
                return AcceptanceOutcome.pass(id, title,
                        "session " + sessionId + " extended while claimed, then released once");
            } finally {
                control.setAutoRelease(autoRelease);
                restoreBench(control);
            }
        });
    }

    private static AcceptanceCase anEnglishWakeWordTakesTheTurn() {
        String id = "ACC-DLG-6";
        String title = "an English wake word claims the turn for the participant that registered it";
        return AcceptanceCase.of(id, title, () -> {
            Setup setup = setup(id, title);
            if (setup.skip() != null) {
                return setup.skip();
            }
            LabDialogueProbe probe = setup.probe();
            LabModuleControl control = probe.control();
            try {
                useWakeWordOnly(control, DialogueHoldTier.NONE);
                long mark = probe.sessionMark();
                if (!probe.inject("gamma open the chest")) {
                    return AcceptanceOutcome.fail(id, title, "Intake refused the injected utterance");
                }
                DialogueSessionEventPayload claimed = probe.awaitSession(mark,
                        event -> isBenchParticipant(event, "gamma")
                                && event.eventType() == DialogueSessionEventType.CONVERSATION_CLAIMED,
                        SESSION_TIMEOUT_MILLIS).orElse(null);
                if (claimed == null) {
                    return AcceptanceOutcome.fail(id, title, "the English wake word did not claim the turn");
                }
                return AcceptanceOutcome.pass(id, title,
                        "owner=" + claimed.ownerParticipantId() + " reason=" + claimed.reasonCode());
            } finally {
                restoreBench(control);
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    /** A probe and the control over the bench, or the skip outcome that says why a case cannot run. */
    private record Setup(LabDialogueProbe probe, AcceptanceOutcome skip) {
    }

    private static Setup setup(String id, String title) {
        LabDialogueProbe probe = LabDialogueProbe.acquire().orElse(null);
        if (probe == null) {
            return new Setup(null, AcceptanceOutcome.skip(id, title, "the bench module is not running in this process"));
        }
        String unavailable = probe.unavailableReason();
        if (!unavailable.isEmpty()) {
            return new Setup(null, AcceptanceOutcome.skip(id, title, unavailable));
        }
        if (!probe.control().debugEnabled()) {
            return new Setup(null, AcceptanceOutcome.skip(id, title,
                    "the debug switch is off, so no participant is registered"));
        }
        try {
            String player = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
            if (player == null || player.isBlank()) {
                return new Setup(null, AcceptanceOutcome.skip(id, title, "no player in a world"));
            }
        } catch (RuntimeException notReady) {
            return new Setup(null, AcceptanceOutcome.skip(id, title, "the game context is unavailable: " + notReady.getMessage()));
        }
        return new Setup(probe, null);
    }

    /**
     * Leaves only the wake-word participant able to claim.
     *
     * <p>The bench cannot aim the player's crosshair, so the crosshair participant is unregistered rather than
     * fought with; the held-item participant stays registered but is pointed at an item no player carries, which is
     * what makes "the loser received nothing" a real comparison instead of a comparison with an absent participant.</p>
     *
     * <p>The tier is a parameter because it outlives the turn: a case that wins with a ten-second hold leaves a lease
     * the next case would inherit, and an "unclaimed turn" case cannot be run behind one of those.</p>
     */
    private static void useWakeWordOnly(LabModuleControl control, DialogueHoldTier tier) {
        control.setWakeWords(GAMMA_WORDS);
        control.setHeldItemId(UNCLAIMABLE_ITEM);
        control.setHoldTier(tier);
        control.registerParticipants();
        control.unregisterParticipant("alpha");
    }

    /** Puts the bench back the way the page expects to find it. */
    private static void restoreBench(LabModuleControl control) {
        control.setWakeWords(GAMMA_WORDS);
        control.setHeldItemId(BENCH_HELD_ITEM);
        control.setHoldTier(DialogueHoldTier.TEN_SECONDS);
        control.registerParticipants();
    }

    private static boolean isBenchWake(IrModuleMatch match) {
        return "module.lab".equals(match.moduleId()) && IrModuleMatch.KIND_WAKE.equals(match.kind());
    }

    private static boolean isBenchParticipant(DialogueSessionEventPayload event, String participantId) {
        return "module.lab".equals(event.ownerModuleId()) && participantId.equals(event.ownerParticipantId());
    }

    private static String spoken(IrResultPayload repair, String registryId) {
        return repair.objectMatches().stream()
                .filter(match -> registryId.equals(match.registryId()))
                .map(IrObjectMatch::spokenWord)
                .findFirst()
                .orElse("");
    }

    private static String localizedItemName(String item) {
        String itemKey = "item.minecraft." + item;
        String blockKey = "block.minecraft." + item;
        String name = AcceptanceEnvironment.readGame(context -> {
            ClientTextProvider provider = texts;
            String key = provider.hasKey(itemKey) ? itemKey : provider.hasKey(blockKey) ? blockKey : "";
            return key.isEmpty() ? "" : provider.text(UiText.key(key));
        });
        if (name == null || name.isBlank() || itemKey.equals(name) || blockKey.equals(name)) {
            throw new IllegalStateException("the current game language has no display name for minecraft:" + item);
        }
        return name.trim();
    }
}
