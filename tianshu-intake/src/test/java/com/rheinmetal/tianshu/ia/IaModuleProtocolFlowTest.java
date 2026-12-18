package com.rheinmetal.tianshu.ia;

import com.rheinmetal.tianshu.ia.protocol.IaCapabilities;

import com.rheinmetal.tianshu.intake.AsrProtocolAdapter;
import com.rheinmetal.tianshu.presence.PresenceProtocolAdapter;

import com.rheinmetal.tianshu.presence.protocol.PresenceTopics;

import com.rheinmetal.tianshu.presence.protocol.PresencePayloadTypes;

import com.rheinmetal.tianshu.testkit.FakeGameEnvironment;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRegistrationContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRuntimeContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.core.runtime.ModuleRuntimeState;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimCondition;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimProfile;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaimRule;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueHoldTier;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueParticipantDescriptor;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionEventType;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueTurnProcessingPolicy;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueTriggerGroup;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextFrame;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueTargetKind;
import com.rheinmetal.tianshu.ia.context.DialogueInteractionContextMapper;
import com.rheinmetal.tianshu.ia.contract.DialogueArbitrationRequestPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueArbitrationResultPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueDeliveryPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueInterruptRequestPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueInterruptRequestedPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueParticipantRegisterPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueSessionEventPayload;
import com.rheinmetal.tianshu.protocol.BrokerType;
import com.rheinmetal.tianshu.protocol.CompletionPolicy;
import com.rheinmetal.tianshu.protocol.EnvelopeStatus;
import com.rheinmetal.tianshu.protocol.EnvelopeBuilder;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.intake.protocol.IntakeTopics;
import com.rheinmetal.tianshu.ia.protocol.IaTopics;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.ia.contract.AsrSpeechActivityPayload;
import com.rheinmetal.tianshu.ia.contract.IrModuleMatch;
import com.rheinmetal.tianshu.ia.contract.IrObjectMatch;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.ia.settings.IaDefaultOwnerSettings;
import com.rheinmetal.tianshu.presence.model.PresenceScreenKind;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.presence.model.PresenceTargetSnapshot;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;
import com.rheinmetal.tianshu.presence.payload.PresencePartnerPayload;
import com.rheinmetal.tianshu.protocol.DeliveryPolicy;
import com.rheinmetal.tianshu.protocol.registry.TopicDescriptor;
import com.rheinmetal.tianshu.protocol.registry.CapabilityDescriptor;
import com.rheinmetal.tianshu.protocol.registry.EnvelopeHandler;
import com.rheinmetal.tianshu.protocol.registry.ModuleDescriptor;
import com.rheinmetal.tianshu.protocol.registry.TopicSubscriptionDescriptor;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolBootstrap;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolContext;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolRuntime;
import com.rheinmetal.tianshu.protocol.trigger.TriggerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IaModuleProtocolFlowTest {
    private ProtocolRuntime runtime;

    @AfterEach
    void closeRuntime() {
        if (runtime != null) {
            runtime.close();
        }
    }

    @Test
    void triggersRegisteredBeforePrepareAreSynchronizedWhenRuntimeContextArrives() {
        
        TriggerRegistry voiceResources = new TriggerRegistry();
        runtime = ProtocolBootstrap.create(Runnable::run, voiceResources);
        installPresence(runtime);
        ModuleServiceRegistry services = new ModuleServiceRegistry();
        ModuleRuntimeState runtimeState = new ModuleRuntimeState();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, services));
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());

        services.require(IaModuleService.class).registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.wake",
                        DialogueClaimCondition.wakeWord("酒狐")
                ))
        ));
        assertTrue(voiceResources.registeredWords().isEmpty());

        ia.prepare(new ModuleRuntimeContext(runtime, services, voiceResources, runtimeState));

        assertEquals(List.of("酒狐"), voiceResources.registeredWords());
    }

    @Test
    void triggersFollowRuntimeParticipantUpdatesAndUnregisters() {
        TriggerRegistry voiceResources = new TriggerRegistry();
        runtime = ProtocolBootstrap.create(Runnable::run, voiceResources);
        installPresence(runtime);
        ModuleServiceRegistry services = new ModuleServiceRegistry();
        ModuleRuntimeState runtimeState = new ModuleRuntimeState();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, services));
        ia.prepare(new ModuleRuntimeContext(runtime, services, voiceResources, runtimeState));
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());
        IaModuleService service = services.require(IaModuleService.class);

        service.registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.wake",
                        DialogueClaimCondition.wakeWord("酒狐")
                ))
        ));
        assertEquals(List.of("酒狐"), voiceResources.registeredWords());

        service.registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.wake.updated",
                        DialogueClaimCondition.wakeWord("女仆")
                ))
        ));
        assertEquals(List.of("女仆"), voiceResources.registeredWords());

        service.unregisterModule("module.maid");

        assertTrue(voiceResources.registeredWords().isEmpty());
    }

    @Test
    void aTriggerWordThatIsNotTheParticipantsWakeWordLeavesTheClaimToTheDefaultOwner() {
        TriggerRegistry voiceResources = new TriggerRegistry();
        runtime = ProtocolBootstrap.create(Runnable::run, voiceResources);
        installPresence(runtime);
        installAsrRoutes(runtime);
        ModuleServiceRegistry services = new ModuleServiceRegistry();
        ModuleRuntimeState runtimeState = new ModuleRuntimeState();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, services));
        ia.prepare(new ModuleRuntimeContext(runtime, services, voiceResources, runtimeState));
        RecordingHandler maidDelivery = new RecordingHandler();
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", maidDelivery);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        subscribeSessionEvents(new RecordingHandler());
        IaModuleService service = services.require(IaModuleService.class);

        service.registerParticipant(participantWithTriggers(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.wake",
                        DialogueClaimCondition.wakeWord("maid")
                )),
                DialogueTriggerGroup.of(List.of("maid"), List.of("farm"))
        ));
        service.registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));

        assertEquals(List.of("maid", "farm"), voiceResources.registeredWords());

        runtime.submit(EnvelopeBuilder.eventTopic(
                "module.ir",
                IntakeTopics.IR_RESULT,
                PayloadType.of("IR_RESULT"),
                new IrResultPayload(
                        "farm please",
                        "farm please",
                        "farm please",
                        List.of(),
                        List.of(new IrModuleMatch("module.maid", "farm", "farm")),
                        18,
                        910L,
                        System.currentTimeMillis()
                )
        ).build());

        DialogueDeliveryPayload delivery = axDelivery.awaitPayload(DialogueDeliveryPayload.class);
        assertEquals(List.of(new IrModuleMatch("module.maid", "farm", "farm")), delivery.moduleMatches(),
                "the evidence reaches the delivery as it was reported");
        assertTrue(maidDelivery.envelopes().isEmpty(), "a trigger word that is not the wake word must not claim the turn");
    }

    @Test
    void participantRegistrationPublishesWakeWordsToSharedVoiceResources() {
        TriggerRegistry voiceResources = new TriggerRegistry();
        runtime = ProtocolBootstrap.create(Runnable::run, voiceResources);
        installPresence(runtime);
        ModuleServiceRegistry services = new ModuleServiceRegistry();
        ModuleRuntimeState runtimeState = new ModuleRuntimeState();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, services));
        ia.prepare(new ModuleRuntimeContext(runtime, services, voiceResources, runtimeState));
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());

        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.wake",
                        DialogueClaimCondition.wakeWord("酒狐")
                ))
        ));

        await(() -> !voiceResources.registeredWords().isEmpty());
        assertEquals(List.of("酒狐"), voiceResources.registeredWords());
    }

    @Test
    void hardClaimUsesFrozenSpeechStartContextAndDeliversOnlyToOwner() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler maidDelivery = new RecordingHandler();
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", maidDelivery);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        RecordingHandler previewEvents = new RecordingHandler();
        subscribePartner(previewEvents);
        subscribeSessionEvents(new RecordingHandler());
        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.all(
                        "maid.frozen_crosshair",
                        DialogueClaimCondition.wakeWord("酒狐"),
                        DialogueClaimCondition.crosshairEntity("touhou_little_maid:maid")
                ))
        ));
        registerParticipant(participant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT", 0, DialogueClaimProfile.DEFAULT_OWNER));
        // The digest is the only context a turn is arbitrated against now, so what the player was aiming at when the
        // speech started has to arrive as a push, not as an answer to a query.
        TianshuEnvelope interaction = publishInteractionContext("local", "minecraft:overworld", "主世界", "",
                "maid-uuid", "touhou_little_maid:maid", "酒狐", 3.0D);
        awaitSubscribers(interaction);

        TianshuEnvelope speech = EnvelopeBuilder.eventTopic(
                "module.intake",
                IntakeTopics.INPUT_ASR_SPEECH_ACTIVITY,
                PayloadType.of("ASR_SPEECH_ACTIVITY"),
                AsrSpeechActivityPayload.speaking(900L)
        ).build();
        runtime.submit(speech);
        awaitSubscribers(speech);
        runtime.submit(EnvelopeBuilder.eventTopic(
                "module.ir",
                IntakeTopics.IR_RESULT,
                PayloadType.of("IR_RESULT"),
                new IrResultPayload(
                        "酒狐帮我种地",
                        "酒狐帮我种地",
                        "九狐帮我种地",
                        List.of(),
                        List.of(new IrModuleMatch("module.maid", "酒狐", "酒狐")),
                        1,
                        900L,
                        System.currentTimeMillis()
                )
        ).build());

        DialogueDeliveryPayload delivery = maidDelivery.awaitPayload(DialogueDeliveryPayload.class);
        PresencePartnerPayload partner = previewEvents.awaitPayload(PresencePartnerPayload.class, PresencePartnerPayload::hasLease);
        assertEquals("酒狐帮我种地", delivery.repairedText());
        assertEquals(List.of(new IrModuleMatch("module.maid", "酒狐", "酒狐")), delivery.moduleMatches());
        assertEquals(1, delivery.matchedEntityRefs().size());
        assertEquals("maid-uuid", delivery.matchedEntityRefs().get(0).entityId());
        assertEquals("酒狐", delivery.matchedEntityRefs().get(0).displayName());
        assertEquals("酒狐", delivery.displayNames().get("touhou_little_maid:maid"));
        assertEquals("主世界", delivery.displayNames().get("minecraft:overworld"));
        assertEquals(3.0D, delivery.interactionHints().targetDistance(), 0.001D);
        assertEquals("local", delivery.contextSnapshot().playerId());
        assertEquals("module.maid", partner.moduleId());
        assertTrue(partner.hasLease(), "winning a turn opens the participant's ten-second lease");
        assertEquals(10_000L, partner.holdDurationMillis());
        assertFalse(partner.defaultOwner());
        assertTrue(axDelivery.envelopes().isEmpty());
        assertTrue(runtime.deadLetters().snapshot(16).isEmpty());
    }

    @Test
    void defaultOwnerReceivesDeliveryWhenNoHardClaimAndRequestGetsResultResponse() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        subscribeSessionEvents(new RecordingHandler());
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));
        DialogueArbitrationRequestPayload payload = request("req-2", "player", "turn-2", 901L, "帮我记一下", List.of(), List.of());
        TianshuEnvelope requestEnvelope = EnvelopeBuilder.requestCapability(
                "module.ir",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                payload
        ).build();
        RecordingHandler resultHandler = new RecordingHandler();
        registerResponseHandler(requestEnvelope, PayloadType.of("DIALOGUE_ARBITRATION_RESULT"), DialogueArbitrationResultPayload.class, resultHandler);

        runtime.submit(requestEnvelope);

        DialogueDeliveryPayload delivery = axDelivery.awaitPayload(DialogueDeliveryPayload.class);
        DialogueArbitrationResultPayload result = resultHandler.awaitPayload(DialogueArbitrationResultPayload.class);
        assertEquals("帮我记一下", delivery.repairedText());
        assertTrue(result.accepted());
        assertEquals("module.dubhe", result.ownerModuleId());
        assertEquals("ax", result.ownerParticipantId());
        assertEquals("DEFAULT_OWNER", result.reason());
    }

    @Test
    void aTurnWithNoClaimIsRejectedWhenTheDefaultOwnerSettingIsOff() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime, new IaDefaultOwnerSettings() {
            @Override
            public boolean isDisabled() {
                return true;
            }

            @Override
            public String selection() {
                return "";
            }
        });
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        subscribeSessionEvents(new RecordingHandler());
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));
        TianshuEnvelope requestEnvelope = EnvelopeBuilder.requestCapability(
                "module.ir",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                request("req-off", "player", "turn-off", 902L, "帮我记一下", List.of(), List.of())
        ).build();
        RecordingHandler resultHandler = new RecordingHandler();
        registerResponseHandler(requestEnvelope, PayloadType.of("DIALOGUE_ARBITRATION_RESULT"), DialogueArbitrationResultPayload.class, resultHandler);

        runtime.submit(requestEnvelope);

        DialogueArbitrationResultPayload result = resultHandler.awaitPayload(DialogueArbitrationResultPayload.class);
        assertFalse(result.accepted(), "the player turned the default owner off; nobody owns an unclaimed turn");
        assertEquals("NO_OWNER", result.reason());
        assertTrue(axDelivery.envelopes().isEmpty());
    }

    @Test
    void readyArbitrationWithoutParticipantsRejectsSilently() {
        TriggerRegistry voiceResources = new TriggerRegistry();
        runtime = ProtocolBootstrap.create(Runnable::run, voiceResources);
        installPresence(runtime);
        ModuleServiceRegistry services = new ModuleServiceRegistry();
        ModuleRuntimeState runtimeState = new ModuleRuntimeState();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, services));
        ia.prepare(new ModuleRuntimeContext(runtime, services, voiceResources, runtimeState));
        subscribeSessionEvents(new RecordingHandler());
        subscribePartner(new RecordingHandler());
        DialogueArbitrationRequestPayload payload = request("req-empty", "player", "turn-empty", 903L, "无人处理", List.of(), List.of());
        TianshuEnvelope requestEnvelope = EnvelopeBuilder.requestCapability(
                "module.ir",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                payload
        ).build();
        RecordingHandler resultHandler = new RecordingHandler();
        registerResponseHandler(requestEnvelope, PayloadType.of("DIALOGUE_ARBITRATION_RESULT"), DialogueArbitrationResultPayload.class, resultHandler);

        runtime.submit(requestEnvelope);

        DialogueArbitrationResultPayload result = resultHandler.awaitPayload(DialogueArbitrationResultPayload.class);
        assertTrue(runtimeState.capabilities().isReady(IaRuntimeCapabilities.ARBITRATION));
        assertFalse(result.accepted());
        assertEquals("NO_PARTICIPANT", result.reason());
        assertTrue(runtime.deadLetters().snapshot(16).isEmpty());
    }



    private void registerParticipant(DialogueParticipantDescriptor descriptor) {
        TianshuEnvelope registration = EnvelopeBuilder.commandToCapability(
                descriptor.moduleId(),
                IaCapabilities.DIALOGUE_PARTICIPANT_REGISTER,
                PayloadType.of("DIALOGUE_PARTICIPANT_REGISTER"),
                new DialogueParticipantRegisterPayload(descriptor, System.currentTimeMillis())
        ).build();
        runtime.submit(registration);
        await(() -> runtime.lifecycle().statusOf(registration.envelopeId()) == EnvelopeStatus.COMPLETED);
    }

    private DialogueArbitrationRequestPayload request(String requestId, String playerId, String turnId, long sourceSessionId, String text, List<String> wakeWords, List<String> itemIds) {
        return request(requestId, playerId, turnId, sourceSessionId, text, wakeWords, itemIds, null);
    }

    private DialogueArbitrationRequestPayload request(
            String requestId,
            String playerId,
            String turnId,
            long sourceSessionId,
            String text,
            List<String> wakeWords,
            List<String> itemIds,
            DialogueContextFrame contextFrame
    ) {
        List<IrModuleMatch> moduleMatches = wakeWords.stream()
                .map(word -> new IrModuleMatch("module.test", word, word))
                .toList();
        List<IrObjectMatch> objectMatches = itemIds.stream()
                .map(id -> new IrObjectMatch(id, id, IrObjectMatch.KIND_ITEM, ""))
                .toList();
        return new DialogueArbitrationRequestPayload(requestId, "module.ir", playerId, turnId, sourceSessionId,
                text, text, objectMatches, moduleMatches, System.currentTimeMillis(),
                System.currentTimeMillis() + 10_000L, contextFrame);
    }

    private DialogueParticipantDescriptor participant(String participantId, String moduleId, String routeCapability, int priority, DialogueClaimProfile profile) {
        return new DialogueParticipantDescriptor(
                participantId,
                moduleId,
                participantId,
                priority,
                profile,
                DialogueTriggerGroup.EMPTY,
                routeCapability,
                DialogueTurnProcessingPolicy.DEFAULT,
                partnerIcon(participantId),
                DialogueHoldTier.TEN_SECONDS
        );
    }

    /** The participant a fresh install falls back to: it owns unclaimed turns unless the player says otherwise. */
    private DialogueParticipantDescriptor factoryDefaultOwnerParticipant(String participantId, String moduleId, String routeCapability) {
        return new DialogueParticipantDescriptor(
                participantId,
                moduleId,
                participantId,
                0,
                DialogueClaimProfile.DEFAULT_OWNER,
                DialogueTriggerGroup.EMPTY,
                routeCapability,
                DialogueTurnProcessingPolicy.DEFAULT,
                partnerIcon(participantId),
                DialogueHoldTier.TEN_SECONDS,
                true
        );
    }

    private DialogueParticipantDescriptor participantWithTriggers(String participantId, String moduleId, String routeCapability, int priority, DialogueClaimProfile profile, DialogueTriggerGroup triggerGroup) {
        return new DialogueParticipantDescriptor(
                participantId,
                moduleId,
                participantId,
                priority,
                profile,
                triggerGroup,
                routeCapability,
                DialogueTurnProcessingPolicy.DEFAULT,
                partnerIcon(participantId),
                DialogueHoldTier.TEN_SECONDS
        );
    }

    private static String partnerIcon(String participantId) {
        return "tianshu:textures/gui/partner/" + participantId + ".png";
    }

    private void registerDelivery(String moduleId, String capabilityId, RecordingHandler handler) {
        runtime.registerModule(
                descriptor(moduleId, new CapabilityDescriptor(
                        capabilityId,
                        PayloadType.of("DIALOGUE_DELIVERY"),
                        DialogueDeliveryPayload.class,
                        BrokerType.BOUNDED_QUEUE,
                        EnumSet.of(PacketType.COMMAND),
                        Priority.LOW,
                        CompletionPolicy.AUTO_COMPLETE_ON_RETURN
                )),
                handler
        );
    }

    private void registerResponseHandler(TianshuEnvelope requestEnvelope, PayloadType payloadType, Class<?> payloadClass, RecordingHandler handler) {
        runtime.registerResponseHandler(
                requestEnvelope.envelopeId(),
                descriptor("test.response." + requestEnvelope.envelopeId(), List.of()),
                new CapabilityDescriptor(
                        "response." + requestEnvelope.envelopeId() + "." + payloadType.name(),
                        payloadType,
                        payloadClass.asSubclass(com.rheinmetal.tianshu.protocol.ITianshuPayload.class),
                        BrokerType.BOUNDED_QUEUE,
                        EnumSet.of(PacketType.RESPONSE),
                        Priority.LOW,
                        CompletionPolicy.AUTO_COMPLETE_ON_RETURN
                ),
                handler
        );
    }

    private void registerInteractionContextTopic() {
        runtime.registerTopic(new TopicDescriptor(
                PresenceTopics.INTERACTION_CONTEXT,
                PresencePayloadTypes.INTERACTION_CONTEXT,
                DeliveryPolicy.LATEST_ONLY,
                20
        ));
    }

    private TianshuEnvelope publishInteractionContext(
            String playerId,
            String dimensionId,
            String dimensionDisplayName,
            String heldItemId,
            String targetId,
            String targetTypeId,
            String targetName,
            double targetDistance
    ) {
        TianshuEnvelope envelope = EnvelopeBuilder.eventTopic(
                "module.presence",
                PresenceTopics.INTERACTION_CONTEXT,
                PresencePayloadTypes.INTERACTION_CONTEXT,
                new PresenceInteractionContextPayload(
                        playerId,
                        dimensionId,
                        dimensionDisplayName,
                        PresenceScreenKind.NONE,
                        heldItemId,
                        "",
                        List.of(),
                        targetId,
                        targetTypeId,
                        targetName,
                        targetDistance,
                        !targetId.isBlank() || !targetTypeId.isBlank(),
                        false,
                        false,
                        System.currentTimeMillis()
                )
        ).build();
        runtime.submit(envelope);
        return envelope;
    }

    @Test
    void aPushedInteractionChangeMakesTheAimedParticipantThePreWinner() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        registerInteractionContextTopic();
        RecordingHandler partnerEvents = new RecordingHandler();
        subscribePartner(partnerEvents);
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.crosshair",
                        DialogueClaimCondition.crosshairEntity("touhou_little_maid:maid")
                ))
        ));
        registerParticipant(participant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT", 0, DialogueClaimProfile.DEFAULT_OWNER));

        publishInteractionContext("player", "minecraft:overworld", "", "", "maid-uuid",
                "touhou_little_maid:maid", "", 0.0D);

        PresencePartnerPayload partner = partnerEvents.awaitPayload(PresencePartnerPayload.class);
        assertEquals("module.maid", partner.moduleId());
        assertFalse(partner.hasLease(), "a pre-winner has no lease yet");
        assertFalse(partner.defaultOwner());
        assertTrue(partner.icon().contains("maid"), "the marker carries the participant's registered icon");
    }

    /**
     * The marker is pinned while a turn runs and then follows the live frame again, even when the next turn's
     * pre-winner differs from the participant that just won the lease.
     */
    @Test
    void theMarkerAfterAResolvedTurnShowsTheLivePreWinnerNotTheLeaseHolder() throws Exception {
        markerAfterResolution(1L, 1L);
    }

    /**
     * A request with the wrong session id must not inherit another turn's frozen context. The unmatched speech
     * frame remains owned by its own session until that session ends.
     */
    @Test
    void aMismatchedRequestSessionDoesNotReceiveAnotherSessionsContext() throws Exception {
        markerAfterResolution(1L, 2L);
    }

    @Test
    void aBlockTargetAndBothCaptureTimesReachOnlyTheWinningParticipant() throws Exception {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));

        RecordingHandler winnerDelivery = new RecordingHandler();
        RecordingHandler otherDelivery = new RecordingHandler();
        registerDelivery("module.lab.winner", "LAB.WINNER.DIALOGUE_INPUT", winnerDelivery);
        registerDelivery("module.lab.other", "LAB.OTHER.DIALOGUE_INPUT", otherDelivery);
        registerParticipant(participant(
                "winner",
                "module.lab.winner",
                "LAB.WINNER.DIALOGUE_INPUT",
                20,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "spoken",
                        DialogueClaimCondition.wakeWord("help")
                ))
        ));
        registerParticipant(participant(
                "other",
                "module.lab.other",
                "LAB.OTHER.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "other.spoken",
                        DialogueClaimCondition.wakeWord("else")
                ))
        ));

        long sampleTime = System.currentTimeMillis() - 100L;
        PresenceInteractionContextPayload blockContext = new PresenceInteractionContextPayload(
                "player",
                "minecraft:overworld",
                "Overworld",
                PresenceScreenKind.NONE,
                "minecraft:iron_pickaxe",
                "Iron Pickaxe",
                List.of("minecraft:iron_helmet"),
                "",
                "",
                "",
                0.0D,
                false,
                false,
                false,
                sampleTime,
                PresenceTargetSnapshot.block("minecraft:stone", "Stone", 2, 64, -3),
                PresenceContextAvailability.AVAILABLE
        );
        TianshuEnvelope interaction = EnvelopeBuilder.eventTopic(
                "module.presence",
                PresenceTopics.INTERACTION_CONTEXT,
                PresencePayloadTypes.INTERACTION_CONTEXT,
                blockContext
        ).build();
        runtime.submit(interaction);
        awaitSubscribers(interaction);

        long speechStartedAtMillis = System.currentTimeMillis() - 10_000L;
        TianshuEnvelope speech = new AsrProtocolAdapter(runtime).publishSpeechActivity(
                new AsrSpeechActivityPayload(true, 91L, speechStartedAtMillis)
        );
        awaitSubscribers(speech);

        TianshuEnvelope ir = EnvelopeBuilder.eventTopic(
                "module.ir",
                IntakeTopics.IR_RESULT,
                PayloadType.of("IR_RESULT"),
                new IrResultPayload(
                        "help me",
                        "help me",
                        "help me",
                        List.of(),
                        List.of(new IrModuleMatch("module.lab.winner", "help", "help")),
                        1,
                        91L,
                        System.currentTimeMillis()
                )
        ).build();
        runtime.submit(ir);
        await(() -> runtime.lifecycle().statusOf(ir.envelopeId()) == EnvelopeStatus.COMPLETED);

        DialogueDeliveryPayload delivery = winnerDelivery.awaitPayload(DialogueDeliveryPayload.class);
        assertTrue(otherDelivery.envelopes().isEmpty());
        assertEquals(DialogueTargetKind.BLOCK, delivery.contextSnapshot().crosshairTarget().kind());
        assertEquals("minecraft:stone", delivery.contextSnapshot().crosshairTarget().block().blockId());
        assertEquals(2, delivery.contextSnapshot().crosshairTarget().block().x());
        assertEquals(64, delivery.contextSnapshot().crosshairTarget().block().y());
        assertEquals(-3, delivery.contextSnapshot().crosshairTarget().block().z());
        assertEquals(DialogueContextAvailability.AVAILABLE, delivery.contextSnapshot().availability());
        assertEquals(sampleTime, delivery.contextSnapshot().sampledAtMillis());
        assertEquals(speechStartedAtMillis, delivery.contextSnapshot().speechStartedAtMillis());
        assertEquals("Stone", delivery.displayNames().get("minecraft:stone"));
    }

    @Test
    void leavingTheWorldClearsFrozenTargetsAndDeliversUnavailableContext() throws Exception {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));

        RecordingHandler deliveryHandler = new RecordingHandler();
        registerDelivery("module.lab.winner", "LAB.WINNER.DIALOGUE_INPUT", deliveryHandler);
        registerParticipant(participant(
                "winner",
                "module.lab.winner",
                "LAB.WINNER.DIALOGUE_INPUT",
                20,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "spoken",
                        DialogueClaimCondition.wakeWord("help")
                ))
        ));

        TianshuEnvelope oldWorldContext = publishInteractionContext(
                "player", "minecraft:overworld", "", "minecraft:stick",
                "cow-uuid", "minecraft:cow", "Cow", 2.0D);
        awaitSubscribers(oldWorldContext);
        long speechStartedAtMillis = System.currentTimeMillis();
        TianshuEnvelope speech = new AsrProtocolAdapter(runtime).publishSpeechActivity(
                new AsrSpeechActivityPayload(true, 92L, speechStartedAtMillis));
        awaitSubscribers(speech);

        long unavailableAtMillis = System.currentTimeMillis();
        TianshuEnvelope worldUnavailable = EnvelopeBuilder.eventTopic(
                "module.presence",
                PresenceTopics.INTERACTION_CONTEXT,
                PresencePayloadTypes.INTERACTION_CONTEXT,
                PresenceInteractionContextPayload.empty(
                        "player", PresenceContextAvailability.WORLD_UNAVAILABLE, unavailableAtMillis)
        ).build();
        runtime.submit(worldUnavailable);
        awaitSubscribers(worldUnavailable);

        TianshuEnvelope ir = EnvelopeBuilder.eventTopic(
                "module.ir",
                IntakeTopics.IR_RESULT,
                PayloadType.of("IR_RESULT"),
                new IrResultPayload(
                        "help me",
                        "help me",
                        "help me",
                        List.of(),
                        List.of(new IrModuleMatch("module.lab.winner", "help", "help")),
                        1,
                        92L,
                        System.currentTimeMillis()
                )
        ).build();
        runtime.submit(ir);
        await(() -> runtime.lifecycle().statusOf(ir.envelopeId()) == EnvelopeStatus.COMPLETED);

        DialogueDeliveryPayload delivery = deliveryHandler.awaitPayload(DialogueDeliveryPayload.class);
        assertEquals(DialogueContextAvailability.WORLD_UNAVAILABLE, delivery.contextSnapshot().availability());
        assertEquals(DialogueTargetKind.NONE, delivery.contextSnapshot().crosshairTarget().kind());
        assertTrue(delivery.contextSnapshot().entityRefs().isEmpty());
        assertEquals(unavailableAtMillis, delivery.contextSnapshot().sampledAtMillis());
        assertEquals(speechStartedAtMillis, delivery.contextSnapshot().speechStartedAtMillis());
    }

    /** Empty recognition ends the turn without an arbiter; its frame must be released, not held to retention. */
    @Test
    void aTurnThatEndsWithoutTextReleasesTheFrozenMarker() throws Exception {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler partnerEvents = new RecordingHandler();
        subscribePartner(partnerEvents);
        RecordingHandler alphaDelivery = new RecordingHandler();
        registerDelivery("module.lab.alpha", "LAB.ALPHA.DIALOGUE_INPUT", alphaDelivery);
        registerDelivery("module.lab.beta", "LAB.BETA.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(participantHolding("alpha", "module.lab.alpha", "LAB.ALPHA.DIALOGUE_INPUT", 30,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "crosshair", DialogueClaimCondition.crosshairEntity())),
                DialogueHoldTier.TEN_SECONDS));
        registerParticipant(participantHolding("beta", "module.lab.beta", "LAB.BETA.DIALOGUE_INPUT", 20,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "held", DialogueClaimCondition.heldItem("minecraft:diamond"))),
                DialogueHoldTier.TEN_SECONDS));

        publishInteractionContext("player", "minecraft:overworld", "", "minecraft:stick",
                "cow-uuid", "minecraft:cow", "Cow", 2.0D);
        partnerEvents.awaitPayload(PresencePartnerPayload.class,
                payload -> "alpha".equals(payload.participantId()));

        TianshuEnvelope speech = new AsrProtocolAdapter(runtime)
                .publishSpeechActivity(AsrSpeechActivityPayload.speaking(1L));
        awaitSubscribers(speech);
        TianshuEnvelope diamond = publishInteractionContext("player", "minecraft:overworld", "",
                "minecraft:diamond", "", "", "", 0.0D);
        awaitSubscribers(diamond);
        TianshuEnvelope silent = new AsrProtocolAdapter(runtime)
                .publishSpeechActivity(AsrSpeechActivityPayload.silent(1L));
        await(() -> runtime.lifecycle().statusOf(silent.envelopeId()) == EnvelopeStatus.COMPLETED);

        PresencePartnerPayload released = partnerEvents.awaitPayload(
                PresencePartnerPayload.class,
                payload -> "beta".equals(payload.participantId()));
        assertEquals("module.lab.beta", released.moduleId(),
                "the empty turn must not keep pinning the crosshair frame");
        assertTrue(alphaDelivery.envelopes().isEmpty(), "no arbitration followed the empty recognition");
    }

    private void markerAfterResolution(long speechSessionId, long requestSessionId) throws Exception {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler partnerEvents = new RecordingHandler();
        subscribePartner(partnerEvents);
        RecordingHandler alphaDelivery = new RecordingHandler();
        RecordingHandler betaDelivery = new RecordingHandler();
        registerDelivery("module.lab.alpha", "LAB.ALPHA.DIALOGUE_INPUT", alphaDelivery);
        registerDelivery("module.lab.beta", "LAB.BETA.DIALOGUE_INPUT", betaDelivery);

        registerParticipant(participantHolding("alpha", "module.lab.alpha", "LAB.ALPHA.DIALOGUE_INPUT", 30,
                DialogueClaimProfile.rules(
                        DialogueClaimRule.any("crosshair", DialogueClaimCondition.crosshairEntity()),
                        DialogueClaimRule.any("spoken", DialogueClaimCondition.wakeWord("open"))),
                DialogueHoldTier.TEN_SECONDS));
        registerParticipant(participantHolding("beta", "module.lab.beta", "LAB.BETA.DIALOGUE_INPUT", 20,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "held", DialogueClaimCondition.heldItem("minecraft:diamond"))),
                DialogueHoldTier.TEN_SECONDS));

        // Aim at the animal while holding a stick: alpha is the pre-winner.
        TianshuEnvelope initialContext = publishInteractionContext("player", "minecraft:overworld", "", "minecraft:stick",
                "cow-uuid", "minecraft:cow", "Cow", 2.0D);
        long sampledAtMillis = ((PresenceInteractionContextPayload) initialContext.payload()).occurredAtMillis();
        partnerEvents.awaitPayload(PresencePartnerPayload.class,
                payload -> "alpha".equals(payload.participantId()));

        // Press V: the frame with the crosshair is frozen. The held item changes during the turn.
        long speechStartedAtMillis = System.currentTimeMillis();
        TianshuEnvelope speech = new AsrProtocolAdapter(runtime).publishSpeechActivity(
                new AsrSpeechActivityPayload(true, speechSessionId, speechStartedAtMillis));
        awaitSubscribers(speech);
        TianshuEnvelope diamond = publishInteractionContext("player", "minecraft:overworld", "",
                "minecraft:diamond", "", "", "", 0.0D);
        awaitSubscribers(diamond);
        assertTrue(partnerEvents.envelopes().stream()
                        .map(TianshuEnvelope::payload)
                        .noneMatch(payload -> payload instanceof PresencePartnerPayload marker
                                && "beta".equals(marker.participantId())),
                "the marker must stay pinned while the turn is unresolved");

        // Release: arbitration runs against the frozen frame, so alpha wins.
        TianshuEnvelope ir = EnvelopeBuilder.eventTopic(
                "module.ir",
                IntakeTopics.IR_RESULT,
                PayloadType.of("IR_RESULT"),
                new IrResultPayload(
                        "open the box",
                        "open the box",
                        "open the box",
                        List.of(),
                        List.of(new IrModuleMatch("module.lab.alpha", "open", "open")),
                        1,
                        requestSessionId,
                        System.currentTimeMillis()
                )
        ).build();
        runtime.submit(ir);
        await(() -> runtime.lifecycle().statusOf(ir.envelopeId()) == EnvelopeStatus.COMPLETED);

        DialogueDeliveryPayload delivery = alphaDelivery.awaitPayload(DialogueDeliveryPayload.class);
        assertTrue(betaDelivery.envelopes().isEmpty());
        if (speechSessionId == requestSessionId) {
            assertEquals(DialogueTargetKind.ENTITY, delivery.contextSnapshot().crosshairTarget().kind());
            assertEquals(sampledAtMillis, delivery.contextSnapshot().sampledAtMillis());
            assertEquals(speechStartedAtMillis, delivery.contextSnapshot().speechStartedAtMillis());
        } else {
            assertEquals(DialogueTargetKind.NONE, delivery.contextSnapshot().crosshairTarget().kind());
            assertEquals(DialogueContextAvailability.UNKNOWN, delivery.contextSnapshot().availability());
            assertEquals(0L, delivery.contextSnapshot().sampledAtMillis());
            assertEquals(0L, delivery.contextSnapshot().speechStartedAtMillis());
            TianshuEnvelope silent = new AsrProtocolAdapter(runtime)
                    .publishSpeechActivity(AsrSpeechActivityPayload.silent(speechSessionId));
            awaitSubscribers(silent);
        }
        PresencePartnerPayload afterResolution = partnerEvents.awaitPayload(
                PresencePartnerPayload.class,
                payload -> "beta".equals(payload.participantId()));
        assertEquals("module.lab.beta", afterResolution.moduleId(),
                "the marker describes the next turn, where the held diamond outranks alpha's lease");
    }

    private DialogueParticipantDescriptor participantHolding(String participantId, String moduleId,
                                                              String routeCapability, int priority,
                                                              DialogueClaimProfile profile,
                                                              DialogueHoldTier holdTier) {
        return new DialogueParticipantDescriptor(
                participantId,
                moduleId,
                participantId,
                priority,
                profile,
                DialogueTriggerGroup.EMPTY,
                routeCapability,
                DialogueTurnProcessingPolicy.DEFAULT,
                partnerIcon(participantId),
                holdTier
        );
    }

    @Test
    void anInterruptRequestTargetsTheParticipantThePartnerMarkerShows() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler partnerEvents = new RecordingHandler();
        subscribePartner(partnerEvents);
        RecordingHandler interruptEvents = new RecordingHandler();
        subscribeInterruptRequested(interruptEvents);
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.crosshair",
                        DialogueClaimCondition.crosshairEntity("touhou_little_maid:maid")
                ))
        ));
        registerParticipant(participant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT", 0, DialogueClaimProfile.DEFAULT_OWNER));
        publishInteractionContext("player", "minecraft:overworld", "", "", "maid-uuid",
                "touhou_little_maid:maid", "", 0.0D);
        PresencePartnerPayload partner = partnerEvents.awaitPayload(PresencePartnerPayload.class);

        // The speech adapter is the real sender: it owns the module id the arbiter trusts.
        new AsrProtocolAdapter(runtime).requestDialogueInterrupt(
                new DialogueInterruptRequestPayload(System.currentTimeMillis()));

        DialogueInterruptRequestedPayload interrupt = interruptEvents.awaitPayload(DialogueInterruptRequestedPayload.class);
        assertEquals("player", interrupt.playerId());
        assertEquals(partner.moduleId(), interrupt.targetModuleId(),
                "the request names the participant the marker shows");
        assertEquals(partner.participantId(), interrupt.targetParticipantId());
        assertTrue(interrupt.addresses("module.maid", "maid"));
    }

    @Test
    void anInterruptWithoutAnyTargetIsNotBroadcast() throws InterruptedException {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler interruptEvents = new RecordingHandler();
        subscribeInterruptRequested(interruptEvents);
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(participant("maid", "module.maid", "MAID.DIALOGUE_INPUT", 10, DialogueClaimProfile.DISABLED));

        submitInterruptRequest("module.intake");
        Thread.sleep(200L);

        assertTrue(interruptEvents.envelopes().isEmpty(),
                "a gesture with no addressable participant must stay silent");
    }

    @Test
    void anInterruptRequestDoesNotReleaseOrChangeTheActiveSession() throws InterruptedException {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler sessionEvents = new RecordingHandler();
        subscribeSessionEvents(sessionEvents);
        RecordingHandler interruptEvents = new RecordingHandler();
        subscribeInterruptRequested(interruptEvents);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));

        runtime.submit(EnvelopeBuilder.commandToCapability(
                "module.ir",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                request("req-session", "player", "turn-session", 0L, "帮我记一下", List.of(), List.of())
        ).build());
        await(() -> !sessionEvents.envelopes().isEmpty());

        submitInterruptRequest("module.intake");
        DialogueInterruptRequestedPayload interrupt = interruptEvents.awaitPayload(DialogueInterruptRequestedPayload.class);
        assertEquals("module.dubhe", interrupt.targetModuleId());
        Thread.sleep(200L);

        for (TianshuEnvelope envelope : sessionEvents.envelopes()) {
            DialogueSessionEventPayload event = (DialogueSessionEventPayload) envelope.payload();
            assertFalse(event.eventType() == DialogueSessionEventType.CONVERSATION_INTERRUPTED
                            || event.eventType() == DialogueSessionEventType.CONVERSATION_RELEASED
                            || event.eventType() == DialogueSessionEventType.CONVERSATION_SESSION_FINISHED,
                    "an interrupt request must not change the session; only the owner may");
        }
    }

    @Test
    void onlyTheSpeechModuleMayRequestAnInterrupt() throws InterruptedException {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler interruptEvents = new RecordingHandler();
        subscribeInterruptRequested(interruptEvents);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", new RecordingHandler());
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));

        submitInterruptRequest("module.evil");
        Thread.sleep(200L);

        assertTrue(interruptEvents.envelopes().isEmpty(), "only module.intake may raise the user's stop gesture");
    }

    @Test
    void aTurnWithoutAFrozenSpeechContextDoesNotUseTheNewestDigest() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler maidDelivery = new RecordingHandler();
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", maidDelivery);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.crosshair",
                        DialogueClaimCondition.crosshairEntity("touhou_little_maid:maid")
                ))
        ));
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));
        publishInteractionContext("player", "minecraft:overworld", "主世界", "",
                "maid-uuid", "touhou_little_maid:maid", "酒狐", 3.0D);

        runtime.submit(EnvelopeBuilder.commandToCapability(
                "module.ir",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                request("req-digest", "player", "turn-digest", 0L, "看看这个", List.of(), List.of())
        ).build());

        DialogueDeliveryPayload delivery = axDelivery.awaitPayload(DialogueDeliveryPayload.class);
        assertTrue(maidDelivery.envelopes().isEmpty());
        assertEquals("看看这个", delivery.repairedText());
        assertEquals(DialogueContextAvailability.UNKNOWN, delivery.contextSnapshot().availability());
        assertEquals(DialogueTargetKind.NONE, delivery.contextSnapshot().crosshairTarget().kind());
    }

    @Test
    void anExplicitNonSpeechContextFrameIsUsedInsteadOfTheLatestDigest() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        registerInteractionContextTopic();
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler maidDelivery = new RecordingHandler();
        RecordingHandler axDelivery = new RecordingHandler();
        registerDelivery("module.maid", "MAID.DIALOGUE_INPUT", maidDelivery);
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", axDelivery);
        registerParticipant(participant(
                "maid",
                "module.maid",
                "MAID.DIALOGUE_INPUT",
                10,
                DialogueClaimProfile.rules(DialogueClaimRule.any(
                        "maid.crosshair",
                        DialogueClaimCondition.crosshairEntity("touhou_little_maid:maid")
                ))
        ));
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));
        publishInteractionContext("player", "minecraft:overworld", "Overworld", "",
                "cow-uuid", "minecraft:cow", "Cow", 3.0D);

        PresenceInteractionContextPayload capturedInputContext = new PresenceInteractionContextPayload(
                "player",
                "minecraft:overworld",
                "Overworld",
                PresenceScreenKind.NONE,
                "minecraft:stick",
                "Stick",
                List.of(),
                "",
                "",
                "",
                0.0D,
                false,
                false,
                false,
                System.currentTimeMillis(),
                PresenceTargetSnapshot.entity("maid-uuid", "touhou_little_maid:maid", "酒狐", 2.0D),
                PresenceContextAvailability.AVAILABLE
        );
        var contextFrame = new DialogueInteractionContextMapper().toFrame(capturedInputContext);
        TianshuEnvelope request = EnvelopeBuilder.commandToCapability(
                "module.intake.chat",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                request("req-chat-context", "player", "turn-chat-context", 0L, "看一下", List.of(), List.of(), contextFrame)
        ).build();
        runtime.submit(request);

        DialogueDeliveryPayload delivery = maidDelivery.awaitPayload(DialogueDeliveryPayload.class);
        assertTrue(axDelivery.envelopes().isEmpty());
        assertEquals("touhou_little_maid:maid", delivery.contextSnapshot().crosshairTarget().entity().entityTypeId());
        assertEquals("minecraft:stick", delivery.interactionHints().heldItemId());
    }

    @Test
    void aNonSpeechContextFrameForAnotherPlayerIsRejected() {
        runtime = ProtocolBootstrap.create(Runnable::run);
        installPresence(runtime);
        installAsrRoutes(runtime);
        IaModule ia = new IaModule(runtime);
        ia.register(new ModuleRegistrationContext(runtime, new ModuleServiceRegistry()));
        RecordingHandler delivery = new RecordingHandler();
        registerDelivery("module.dubhe", "DUBHE.DIALOGUE_INPUT", delivery);
        registerParticipant(factoryDefaultOwnerParticipant("ax", "module.dubhe", "DUBHE.DIALOGUE_INPUT"));

        var contextFrame = new DialogueInteractionContextMapper().toFrame(
                PresenceInteractionContextPayload.empty("another-player", PresenceContextAvailability.AVAILABLE,
                        System.currentTimeMillis())
        );
        TianshuEnvelope request = EnvelopeBuilder.commandToCapability(
                "module.intake.chat",
                IaCapabilities.DIALOGUE_ARBITRATE,
                PayloadType.of("DIALOGUE_ARBITRATION_REQUEST"),
                request("req-wrong-player-context", "player", "turn-wrong-player", 0L, "你好", List.of(), List.of(), contextFrame)
        ).build();
        runtime.submit(request);

        await(() -> runtime.lifecycle().statusOf(request.envelopeId()) == EnvelopeStatus.FAILED);
        assertTrue(delivery.envelopes().isEmpty());
    }

    /** Presence owns its topics now; the kernel no longer registers them. */
    private static void installPresence(ProtocolRuntime runtime) {
        new PresenceProtocolAdapter(runtime).registerOwnedTopics(runtime);
    }

    /** The ASR module owns the ASR/IR routes; a flow test that publishes them declares them the same way. */
    private static void installAsrRoutes(ProtocolRuntime runtime) {
        new AsrProtocolAdapter(runtime).registerOwnedTopics(runtime);
    }
    private void subscribePartner(RecordingHandler handler) {        runtime.subscribeTopic(
                descriptor("test.partner", List.of()),
                new TopicSubscriptionDescriptor(
                        PresenceTopics.PARTNER,
                        PresencePayloadTypes.PARTNER,
                        PresencePartnerPayload.class,
                        BrokerType.BOUNDED_QUEUE,
                        EnumSet.of(PacketType.EVENT),
                        Priority.LOW,
                        CompletionPolicy.AUTO_COMPLETE_ON_RETURN
                ),
                handler
        );
    }

    private void subscribeInterruptRequested(RecordingHandler handler) {
        runtime.subscribeTopic(
                descriptor("test.interrupt." + System.nanoTime(), List.of()),
                new TopicSubscriptionDescriptor(
                        IaTopics.DIALOGUE_INTERRUPT_REQUESTED,
                        PayloadType.of("DIALOGUE_INTERRUPT_REQUESTED"),
                        DialogueInterruptRequestedPayload.class,
                        BrokerType.BOUNDED_QUEUE,
                        EnumSet.of(PacketType.EVENT),
                        Priority.LOW,
                        CompletionPolicy.AUTO_COMPLETE_ON_RETURN
                ),
                handler
        );
    }

    private void submitInterruptRequest(String sourceId) {
        runtime.submit(EnvelopeBuilder.commandToCapability(
                sourceId,
                IaCapabilities.DIALOGUE_INTERRUPT,
                PayloadType.of("DIALOGUE_INTERRUPT_REQUEST"),
                new DialogueInterruptRequestPayload(System.currentTimeMillis())
        ).build());
    }

    private void subscribeSessionEvents(RecordingHandler handler) {
        runtime.subscribeTopic(
                descriptor("test.session_events." + System.nanoTime(), List.of()),
                new TopicSubscriptionDescriptor(
                        IaTopics.DIALOGUE_SESSION_EVENTS,
                        PayloadType.of("DIALOGUE_SESSION_EVENT"),
                        DialogueSessionEventPayload.class,
                        BrokerType.BOUNDED_QUEUE,
                        EnumSet.of(PacketType.EVENT),
                        Priority.LOW,
                        CompletionPolicy.AUTO_COMPLETE_ON_RETURN
                ),
                handler
        );
    }

    private ModuleDescriptor descriptor(String moduleId, CapabilityDescriptor capability) {
        return descriptor(moduleId, List.of(capability));
    }

    private ModuleDescriptor descriptor(String moduleId, List<CapabilityDescriptor> capabilities) {
        return new ModuleDescriptor(
                moduleId,
                capabilities,
                com.rheinmetal.tianshu.protocol.ThreadPolicy.ANY,
                com.rheinmetal.tianshu.protocol.CancellationScope.SELF_ONLY,
                com.rheinmetal.tianshu.protocol.FailurePolicy.REPORT_ONLY,
                com.rheinmetal.tianshu.protocol.DeliveryPolicy.WAIT_IN_QUEUE,
                false,
                false,
                1,
                32
        );
    }

    private void awaitSubscribers(TianshuEnvelope broadcast) {
        // A topic parent is completed when routed. Its deliveries finish independently.
        await(() -> {
            var deliveries = runtime.lifecycle().childrenOf(broadcast.envelopeId());
            return !deliveries.isEmpty() && deliveries.stream().allMatch(delivery ->
                    runtime.lifecycle().statusOf(delivery.envelopeId()) == EnvelopeStatus.COMPLETED);
        });
    }

    private static void await(BooleanCondition condition) {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.satisfied()) {
                return;
            }
            try {
                Thread.sleep(10L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("Timed out waiting for condition");
    }

    private interface BooleanCondition {
        boolean satisfied();
    }

    private static final class RecordingHandler implements EnvelopeHandler {
        private final List<TianshuEnvelope> envelopes = new CopyOnWriteArrayList<>();

        @Override
        public void handle(TianshuEnvelope envelope, ProtocolContext context) {
            envelopes.add(envelope);
            context.complete(envelope.envelopeId());
        }

        private List<TianshuEnvelope> envelopes() {
            return new ArrayList<>(envelopes);
        }

        private <T> T awaitPayload(Class<T> type) {
            long deadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < deadline) {
                for (TianshuEnvelope envelope : envelopes) {
                    if (type.isInstance(envelope.payload())) {
                        return type.cast(envelope.payload());
                    }
                }
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            throw new AssertionError("Timed out waiting for payload " + type.getSimpleName() + ", received " + envelopes.size() + " envelope(s)");
        }

        /** Waits for the first payload of {@code type} that matches, so a marker's later state is observable. */
        private <T> T awaitPayload(Class<T> type, java.util.function.Predicate<T> condition) {
            long deadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < deadline) {
                for (TianshuEnvelope envelope : envelopes) {
                    if (type.isInstance(envelope.payload())) {
                        T payload = type.cast(envelope.payload());
                        if (condition.test(payload)) {
                            return payload;
                        }
                    }
                }
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            throw new AssertionError("Timed out waiting for matching " + type.getSimpleName() + ", received " + envelopes.size() + " envelope(s)");
        }
    }
}
