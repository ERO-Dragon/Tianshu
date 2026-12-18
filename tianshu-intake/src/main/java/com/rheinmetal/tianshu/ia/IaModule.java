package com.rheinmetal.tianshu.ia;

import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRegistrationContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRuntimeContext;
import com.rheinmetal.tianshu.core.lifecycle.module.TianshuManagedModule;
import com.rheinmetal.tianshu.ia.claim.DialogueClaimEngine;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextFrame;
import com.rheinmetal.tianshu.presence.model.PresenceContextAvailability;
import com.rheinmetal.tianshu.ia.context.DialogueInteractionContextMapper;
import com.rheinmetal.tianshu.ia.control.DialogueSessionControlDecision;
import com.rheinmetal.tianshu.ia.control.DialogueSessionControlPolicy;
import com.rheinmetal.tianshu.ia.diagnostics.DialogueDiagnosticsView;
import com.rheinmetal.tianshu.ia.event.DialogueArbitrationEventOrchestrator;
import com.rheinmetal.tianshu.ia.event.DialogueEventPublisher;
import com.rheinmetal.tianshu.ia.gateway.DialogueMessageGateway;
import com.rheinmetal.tianshu.ia.model.DialogueArbitrationInput;
import com.rheinmetal.tianshu.ia.partner.DialoguePartnerTracker;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueArbitrationDecision;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueClaim;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueParticipantDescriptor;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueReleaseReason;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSession;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionControlAction;
import com.rheinmetal.tianshu.protocol.dialogue.model.DialogueSessionEventType;
import com.rheinmetal.tianshu.ia.contract.DialogueArbitrationRequestPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueArbitrationResultPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueInterruptRequestPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueInterruptRequestedPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueParticipantRegisterPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueParticipantUnregisterPayload;
import com.rheinmetal.tianshu.ia.contract.DialogueSessionControlPayload;
import com.rheinmetal.tianshu.ia.policy.DialogueArbitrationPolicy;
import com.rheinmetal.tianshu.ia.policy.DialogueDefaultOwnerResolver;
import com.rheinmetal.tianshu.ia.registry.DialogueParticipantContractValidator;
import com.rheinmetal.tianshu.ia.registry.DialogueParticipantRegistry;
import com.rheinmetal.tianshu.ia.runtime.DialogueTriggerSynchronizer;
import com.rheinmetal.tianshu.ia.runtime.DialogueLifecycleSweeper;
import com.rheinmetal.tianshu.ia.runtime.DialogueParticipantLifecycleCoordinator;
import com.rheinmetal.tianshu.ia.security.DialogueAccessController;
import com.rheinmetal.tianshu.ia.security.DialogueAccessDecision;
import com.rheinmetal.tianshu.ia.session.DialogueContextFreezeStore;
import com.rheinmetal.tianshu.ia.session.DialogueSessionStore;
import com.rheinmetal.tianshu.ia.settings.IaDefaultOwnerSettings;
import com.rheinmetal.tianshu.intake.AsrProtocolAdapter;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.ia.contract.AsrSpeechActivityPayload;
import com.rheinmetal.tianshu.ia.contract.IrResultPayload;
import com.rheinmetal.tianshu.presence.payload.PresenceInteractionContextPayload;
import com.rheinmetal.tianshu.presence.payload.PresencePartnerPayload;
import com.rheinmetal.tianshu.protocol.runtime.ExecutionLane;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolContext;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskHandle;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolTaskSpec;
import com.rheinmetal.tianshu.protocol.registry.ValidationResult;
import com.rheinmetal.tianshu.protocol.status.ModuleStatuses;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

public final class IaModule implements TianshuManagedModule {
    private static final Duration SPEECH_CONTEXT_RETENTION = Duration.ofSeconds(30L);
    /**
     * The id used until presence has pushed its first digest.
     *
     * <p>Presence names the player with the game account id; a client-only module can speak before that first
     * push has arrived. The fallback is a client scope, not a player: it exists so the request contract stays
     * satisfied, and the first digest replaces it for every later turn.</p>
     */
    private static final String LOCAL_PLAYER_ID_FALLBACK = "local";

    private final IaProtocolAdapter adapter;
    private final DialogueParticipantRegistry participantRegistry;
    private final DialogueSessionStore sessionStore;
    private final DialogueContextFreezeStore contextFreezeStore;
    private final DialogueClaimEngine claimEngine;
    private final DialogueArbitrationPolicy arbitrationPolicy;
    private final DialogueSessionControlPolicy sessionControlPolicy;
    private final DialogueAccessController accessController;
    private final DialogueEventPublisher eventPublisher;
    private final DialogueArbitrationEventOrchestrator arbitrationEventOrchestrator;
    private final DialogueMessageGateway messageGateway;
    private final DialogueLifecycleSweeper lifecycleSweeper;
    private final DialogueParticipantLifecycleCoordinator participantLifecycleCoordinator;
    private final DialogueParticipantContractValidator participantContractValidator;
    private final DialogueDiagnosticsView diagnosticsView;
    private final IaModuleService moduleService;
    /**
     * The last partner marker written, in single-player terms for the same reason as {@link #interactionContext}.
     *
     * <p>Keeping one slot, not a map, is what stops the same local player from being tracked under two ids while
     * the account id is still being discovered: the marker is redrawn for whichever id the current turn uses, and
     * an older entry can never be refreshed again.</p>
     */
    private volatile PresencePartnerPayload lastPartnerPayload;
    private final DialogueInteractionContextMapper interactionContextMapper = new DialogueInteractionContextMapper();
    private final DialoguePartnerTracker partnerTracker = new DialoguePartnerTracker();
    private final IaDefaultOwnerSettings defaultOwnerSettings;
    private final DialogueDefaultOwnerResolver defaultOwnerResolver;
    private final ModuleRuntimeAccess runtime;
    private final DialogueTriggerSynchronizer triggerSynchronizer;
    private final IrResultArbitrationMapper irResultMapper;
    private final AtomicLong runtimeGeneration = new AtomicLong(1L);
    /**
     * The local player's latest interaction digest; one slot, not per-player.
     *
     * <p>{@code tianshu-intake} is installed on the client only — the server jar carries the host and no module
     * assembly, so a runtime never sees more than the one player sitting at this keyboard. Keep it that way: if
     * the arbiter is ever hosted for several players at once, this has to become a per-player map first.</p>
     */
    private volatile PresenceInteractionContextPayload interactionContext;
    private volatile ProtocolTaskHandle partnerExpiryHandle;
    private final AtomicLong partnerExpiryGeneration = new AtomicLong();
    private final Object partnerExpiryLock = new Object();
    private ModuleRuntimeContext runtimeContext;
    private volatile boolean runtimeAccepting = true;
    private volatile long lifecycleStatusGeneration;
    private volatile boolean lifecycleActive;
    private com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink diagnostics = com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP;

    public IaModule(ModuleRuntimeAccess runtime) {
        this(runtime, IaDefaultOwnerSettings.UNCONFIGURED);
    }

    public IaModule(ModuleRuntimeAccess runtime, IaDefaultOwnerSettings defaultOwnerSettings) {
        this.runtime = runtime;
        this.defaultOwnerSettings = defaultOwnerSettings == null ? IaDefaultOwnerSettings.UNCONFIGURED : defaultOwnerSettings;
        this.defaultOwnerResolver = new DialogueDefaultOwnerResolver();
        this.adapter = new IaProtocolAdapter(runtime);
        this.participantRegistry = new DialogueParticipantRegistry();
        this.sessionStore = new DialogueSessionStore();
        this.contextFreezeStore = new DialogueContextFreezeStore(SPEECH_CONTEXT_RETENTION);
        this.claimEngine = new DialogueClaimEngine();
        this.arbitrationPolicy = new DialogueArbitrationPolicy();
        this.sessionControlPolicy = new DialogueSessionControlPolicy();
        this.accessController = new DialogueAccessController();
        this.eventPublisher = new DialogueEventPublisher(adapter, accessController);
        this.arbitrationEventOrchestrator = new DialogueArbitrationEventOrchestrator(eventPublisher);
        this.messageGateway = new DialogueMessageGateway(adapter, accessController);
        this.lifecycleSweeper = new DialogueLifecycleSweeper(sessionStore, eventPublisher);
        this.participantLifecycleCoordinator = new DialogueParticipantLifecycleCoordinator(participantRegistry, sessionStore, eventPublisher);
        this.participantContractValidator = new DialogueParticipantContractValidator(runtime);
        this.diagnosticsView = new DialogueDiagnosticsView(participantRegistry, sessionStore);
        this.moduleService = new IaModuleService(participantRegistry, diagnosticsView, participantLifecycleCoordinator, participantContractValidator,
                this::handleParticipantsChanged, this::refreshPartnersOnDefaultOwnerChange);
        this.triggerSynchronizer = new DialogueTriggerSynchronizer();
        this.irResultMapper = new IrResultArbitrationMapper();
    }

    @Override
    public String moduleId() {
        return IaProtocolAdapter.MODULE_ID;
    }

    @Override
    public void register(ModuleRegistrationContext context) {
        adapter.registerOwnedTopics(context.protocol());
        adapter.registerArbitrationCapability(this::handleArbitration);
        adapter.registerParticipantCapability(this::handleParticipantRegister);
        adapter.registerParticipantUnregisterCapability(this::handleParticipantUnregister);
        adapter.registerSessionControlCapability(this::handleSessionControl);
        adapter.registerInterruptCapability(this::handleInterruptRequest);
        adapter.subscribeAsrSpeechActivity(this::handleAsrSpeechActivity);
        adapter.subscribeIrResult(this::handleIrResult);
        adapter.subscribeInteractionContext(this::handleInteractionContext);
        context.services().register(DialogueParticipantRegistry.class, participantRegistry);
        context.services().register(DialogueDiagnosticsView.class, diagnosticsView);
        context.services().register(IaModuleService.class, moduleService);
    }

    @Override
    public synchronized void prepare(ModuleRuntimeContext context) {
        ModuleRuntimeContext nextContext = Objects.requireNonNull(context, "context");
        lifecycleStatusGeneration = runtimeGeneration.get() + 1L;
        runtimeGeneration.incrementAndGet();
        lifecycleActive = true;
        adapter.publishModuleStatus(ModuleStatuses.lifecycleStarting(moduleId(), lifecycleStatusGeneration));
        if (runtimeContext != null) {
            deactivateRuntime();
        }
        runtimeContext = nextContext;
        runtimeAccepting = true;
        diagnostics = nextContext.diagnostics();
        eventPublisher.bindDiagnostics(diagnostics);
        triggerSynchronizer.bind(nextContext.triggers(), participantRegistry.snapshot());
        nextContext.runtimeState().capabilities().markReady(IaRuntimeCapabilities.ARBITRATION, moduleId());
        adapter.publishModuleStatus(ModuleStatuses.lifecycleReady(moduleId(), lifecycleStatusGeneration));
    }

    @Override
    public synchronized void stop() {
        deactivateRuntime();
        long now = System.currentTimeMillis();
        participantLifecycleCoordinator.unregisterModule(null, moduleId(), now);
        if (lifecycleActive) {
            lifecycleActive = false;
            adapter.publishModuleStatus(ModuleStatuses.lifecycleStopped(moduleId(), lifecycleStatusGeneration));
        }
    }

    @Override
    public synchronized void destroy() {
        deactivateRuntime();
        participantRegistry.clear();
        sessionStore.clear();
        contextFreezeStore.clear();
        lastPartnerPayload = null;
        partnerTracker.clear();
        interactionContext = null;
        runtimeContext = null;
    }

    private void deactivateRuntime() {
        runtimeAccepting = false;
        runtimeGeneration.incrementAndGet();
        cancelPartnerExpiry();
        partnerTracker.clear();
        lastPartnerPayload = null;
        interactionContext = null;
        contextFreezeStore.clear();
        triggerSynchronizer.unbind();
        if (runtimeContext != null) {
            runtimeContext.runtimeState().capabilities().remove(IaRuntimeCapabilities.ARBITRATION);
        }
        diagnostics = com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP;
        // The publisher is used by the lifecycle sweepers after stop as well; releasing its sink here keeps
        // a stopped session from writing into a log whose owner has moved on.
        eventPublisher.bindDiagnostics(com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink.NOOP);
    }

    private void handleParticipantRegister(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof DialogueParticipantRegisterPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Dialogue participant payload is invalid", null);
            return;
        }
        ValidationResult validation = participantContractValidator.validate(payload.descriptor());
        if (!validation.accepted()) {
            diagnostics.publish(DiagnosticEvent.now(
                    moduleId(),
                    "PARTICIPANT_REGISTER_REJECTED",
                    DiagnosticSeverity.WARN,
                    DiagnosticPrivacy.REDACTED,
                    Map.of(
                            "module", payload.descriptor().moduleId(),
                            "participant", payload.descriptor().participantId(),
                            "code", validation.code()
                    )
            ));
            context.fail(envelope.envelopeId(), validation.code(), validation.message(), null);
            return;
        }
        participantRegistry.register(payload.descriptor());
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                "PARTICIPANT_REGISTERED",
                DiagnosticSeverity.INFO,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "module", payload.descriptor().moduleId(),
                        "participant", payload.descriptor().participantId(),
                        "priority", Integer.toString(payload.descriptor().priority())
                )
        ));
        handleParticipantsChanged();
        context.complete(envelope.envelopeId());
    }

    private void handleParticipantUnregister(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof DialogueParticipantUnregisterPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Dialogue participant unregister payload is invalid", null);
            return;
        }
        long now = System.currentTimeMillis();
        if (payload.allParticipants()) {
            participantLifecycleCoordinator.unregisterModule(envelope, payload.moduleId(), now);
        } else {
            participantLifecycleCoordinator.unregisterParticipant(envelope, payload.moduleId(), payload.participantId(), now);
        }
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                "PARTICIPANT_UNREGISTERED",
                DiagnosticSeverity.INFO,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "module", payload.moduleId(),
                        "participant", payload.allParticipants() ? "" : payload.participantId(),
                        "all", Boolean.toString(payload.allParticipants())
                )
        ));
        handleParticipantsChanged();
        context.complete(envelope.envelopeId());
    }

    private void handleArbitration(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof DialogueArbitrationRequestPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Dialogue arbitration payload is invalid", null);
            return;
        }
        processArbitration(envelope, context, payload);
    }

    private void handleIrResult(TianshuEnvelope envelope, ProtocolContext context) {
        if (!(envelope.payload() instanceof IrResultPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "IR result payload is invalid", null);
            return;
        }
        // Reaching this handler means the turn now has an outcome, whatever it is: the arbiter is the one that
        // closes the listening state the speech module opened, so the player is never marked as still speaking after
        // the turn has been resolved (or rejected, or dropped because this module is not running).
        endListeningTurn(payload.sessionId());
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (payload.repairedText().isBlank() && payload.normalizedText().isBlank()) {
            context.complete(envelope.envelopeId());
            return;
        }
        processArbitration(envelope, context, irResultMapper.map(envelope, payload, currentPlayerId()));
    }

    private void endListeningTurn(long sourceSessionId) {
        if (sourceSessionId > 0L) {
            adapter.publishListeningEnded(sourceSessionId);
        }
    }

    private void processArbitration(TianshuEnvelope envelope, ProtocolContext context, DialogueArbitrationRequestPayload payload) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        long now = System.currentTimeMillis();
        lifecycleSweeper.sweep(envelope, now);
        if (payload.expiredAt(now)) {
            contextFreezeStore.abandon(payload.sourceSessionId());
            DialogueSession rejected = sessionStore.reject(payload.playerId(), payload.turnId(), now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_REJECTED, DialogueReleaseReason.EXPIRED, "REQUEST_EXPIRED", now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, DialogueReleaseReason.EXPIRED, "REQUEST_EXPIRED", now);
            respondArbitrationResultIfRequested(envelope, rejectedResult(payload, rejected, "REQUEST_EXPIRED"));
            context.complete(envelope.envelopeId());
            return;
        }
        List<DialogueParticipantDescriptor> participants = participantRegistry.snapshot();
        DialogueContextFrame frame = contextForArbitration(payload, now);
        if (participants.isEmpty()) {
            continueArbitration(
                    envelope,
                    context,
                    payload,
                    frame,
                    now
            );
            return;
        }
        continueArbitration(envelope, context, payload, frame, now);
    }

    private void continueArbitration(
            TianshuEnvelope envelope,
            ProtocolContext context,
            DialogueArbitrationRequestPayload payload,
            DialogueContextFrame contextFrame,
            long now
    ) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        lifecycleSweeper.sweep(envelope, now);
        if (payload.expiredAt(now)) {
            contextFreezeStore.abandon(payload.sourceSessionId());
            DialogueSession rejected = sessionStore.reject(payload.playerId(), payload.turnId(), now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_REJECTED, DialogueReleaseReason.EXPIRED, "REQUEST_EXPIRED", now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, DialogueReleaseReason.EXPIRED, "REQUEST_EXPIRED", now);
            respondArbitrationResultIfRequested(envelope, rejectedResult(payload, rejected, "REQUEST_EXPIRED"));
            context.complete(envelope.envelopeId());
            return;
        }
        List<DialogueParticipantDescriptor> participants = participantRegistry.snapshot();
        if (participants.isEmpty()) {
            DialogueArbitrationInput input = DialogueArbitrationInput.from(
                    payload,
                    withPlayerId(contextFrame, payload.playerId())
            );
            completeArbitration(
                    envelope,
                    context,
                    payload,
                    input,
                    List.of(),
                    Optional.empty(),
                    List.of(),
                    now
            );
            return;
        }
        Optional<DialogueSession> activeSession = sessionStore.activeForPlayer(payload.playerId(), now);
        DialogueArbitrationInput input = DialogueArbitrationInput.from(payload, withPlayerId(contextFrame, payload.playerId()));
        List<DialogueClaim> hardClaims = claimEngine.collectLocalClaims(participants, input);
        completeArbitration(envelope, context, payload, input, participants, activeSession, hardClaims, now);
    }

    private void completeArbitration(
            TianshuEnvelope envelope,
            ProtocolContext context,
            DialogueArbitrationRequestPayload payload,
            DialogueArbitrationInput input,
            List<DialogueParticipantDescriptor> participants,
            Optional<DialogueSession> activeSession,
            List<DialogueClaim> hardClaims,
            long now
    ) {
        Optional<DialogueParticipantDescriptor> defaultOwner = resolveDefaultOwner(participants);
        Optional<DialogueParticipantDescriptor> leaseHolder = partnerTracker.holder(now);
        DialogueArbitrationDecision decision = arbitrationPolicy.decide(
                participants, hardClaims, leaseHolder, defaultOwner);
        Map<String, String> arbitrationAttributes = new LinkedHashMap<>();
        arbitrationAttributes.put("requestId", payload.requestId());
        arbitrationAttributes.put("playerId", payload.playerId());
        arbitrationAttributes.put("turnId", payload.turnId());
        arbitrationAttributes.put("repairedText", payload.repairedText());
        arbitrationAttributes.put("normalizedText", payload.normalizedText());
        arbitrationAttributes.put("owner", participantKey(decision.owner()));
        arbitrationAttributes.put("claims", formatClaims(hardClaims));
        arbitrationAttributes.put("defaultOwner", participantKey(defaultOwner.orElse(null)));
        arbitrationAttributes.put("leaseHolder", participantKey(leaseHolder.orElse(null)));
        arbitrationAttributes.put("reason", decision.reason() == null ? "" : decision.reason());
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                decision.accepted() ? "ARBITRATION_ACCEPTED" : "ARBITRATION_REJECTED",
                decision.accepted() ? DiagnosticSeverity.INFO : DiagnosticSeverity.DEBUG,
                DiagnosticPrivacy.REDACTED,
                arbitrationAttributes
        ));
        if (!decision.accepted()) {
            publishPartner(PresencePartnerPayload.empty(payload.playerId(), now));
            DialogueSession rejected = sessionStore.reject(payload.playerId(), payload.turnId(), now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_REJECTED, DialogueReleaseReason.REJECTED, decision.reason(), now);
            eventPublisher.publish(envelope, rejected, DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, DialogueReleaseReason.REJECTED, decision.reason(), now);
            respondArbitrationResultIfRequested(envelope, rejectedResult(payload, rejected, decision.reason()));
            context.complete(envelope.envelopeId());
            return;
        }
        DialogueParticipantDescriptor owner = decision.owner();
        DialogueSession session = claimSession(payload, owner, now);
        // Authorization first: a turn that cannot be delivered must not grant a lease, repaint the partner
        // marker, or preempt the turn that is still running. The claimed session is the only thing created
        // before this point, and releasing it restores the previous player index entry.
        DialogueAccessDecision deliveryDecision = messageGateway.authorizeToOwner(session, owner);
        if (!deliveryDecision.allowed()) {
            releaseClaimedSession(envelope, session, activeSession, deliveryDecision.reasonCode(), now);
            context.fail(envelope.envelopeId(), deliveryDecision.reasonCode(), deliveryDecision.message(), null);
            return;
        }
        boolean leaseContinued = DialogueArbitrationPolicy.REASON_LEASE_CONTINUED.equals(decision.reason());
        if (decision.claim() != null || leaseContinued) {
            partnerTracker.grant(owner, now);
        } else {
            partnerTracker.clear();
        }
        publishPartner(partnerFor(payload.playerId(), owner, decision.claim() == null && !leaseContinued, now));
        schedulePartnerExpiry(now);
        releasePreviousTurnIfPresent(envelope, activeSession, session, now);
        arbitrationEventOrchestrator.publishAccepted(envelope, session, ownerChanged(activeSession, owner), decision.reason(), now);
        DialogueAccessDecision delivered = messageGateway.deliverToOwner(envelope, session, owner, input);
        if (!delivered.allowed()) {
            // The provider disappeared between the check and the delivery; undo what this turn did.
            partnerTracker.clear();
            releaseClaimedSession(envelope, session, Optional.empty(), delivered.reasonCode(), now);
            context.fail(envelope.envelopeId(), delivered.reasonCode(), delivered.message(), null);
            return;
        }
        sessionStore.activate(session.sessionId(), now);
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                "DIALOGUE_DELIVERED",
                DiagnosticSeverity.INFO,
                DiagnosticPrivacy.RAW_CONTENT,
                Map.of(
                        "sessionId", session.sessionId(),
                        "owner", participantKey(owner),
                        "turnId", input.turnId(),
                        "text", input.repairedText()
                )
        ));
        // The turn is over, so the marker must describe what speaking *next* would target. The latest digest
        // was recorded throughout the frozen turn (a mid-turn item or crosshair change is already in it), and
        // without this refresh the marker would stay on the frame frozen at key press until another presence
        // update happens to arrive — which may never come when the player stops changing state.
        refreshPartner(payload.playerId(), now);
        respondArbitrationResultIfRequested(envelope, acceptedResult(payload, session, owner, decision.reason()));
        context.complete(envelope.envelopeId());
    }

    /** {@code module:participant}; the empty string when there is no participant to name. */
    private static String participantKey(DialogueParticipantDescriptor participant) {
        return participant == null ? "" : participant.moduleId() + ":" + participant.participantId();
    }

    /** One compact claim list: {@code module:participant(source,priority)}, which is what the decision weighed. */
    private static String formatClaims(List<DialogueClaim> claims) {
        return claims.stream()
                .map(claim -> claim.qualifiedKey() + "(" + claim.source() + "," + claim.priority() + ")")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /**
     * Releases the session a failed turn created and announces it.
     *
     * <p>A failed turn never preempted anything, but claiming the session moved the player's active index
     * onto it. Releasing it removes that index entry, so the previous turn — which is still running — is put
     * back where it was instead of becoming an active session nothing can reach.</p>
     */
    private void releaseClaimedSession(
            TianshuEnvelope envelope,
            DialogueSession session,
            Optional<DialogueSession> previous,
            String reasonCode,
            long now
    ) {
        sessionStore.release(session.sessionId(), DialogueReleaseReason.ACCESS_DENIED, now)
                .ifPresent(released -> {
                    eventPublisher.publish(envelope, released, DialogueSessionEventType.CONVERSATION_RELEASED, DialogueReleaseReason.ACCESS_DENIED, reasonCode, now);
                    eventPublisher.publish(envelope, released, DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, DialogueReleaseReason.ACCESS_DENIED, reasonCode, now);
                });
        previous.filter(candidate -> !candidate.sessionId().equals(session.sessionId()))
                .ifPresent(sessionStore::restoreActiveSession);
    }

    private synchronized void handleAsrSpeechActivity(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof AsrSpeechActivityPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "ASR speech activity payload is invalid", null);
            return;
        }
        long now = payload.occurredAtMillis() > 0L ? payload.occurredAtMillis() : System.currentTimeMillis();
        // A frozen frame belongs to one speech turn; sweeping here is what keeps failed, expired and
        // participant-less turns from leaving their frames behind until the next arbitration.
        contextFreezeStore.sweep(now);
        if (payload.speaking()) {
            if (payload.sessionId() > 0L) {
                contextFreezeStore.freeze(
                        payload.sessionId(),
                        withSpeechStart(currentInteractionFrame(), payload.occurredAtMillis()),
                        now
                );
                diagnostics.publish(DiagnosticEvent.now(
                        moduleId(),
                        "SPEECH_CONTEXT_FROZEN",
                        DiagnosticSeverity.INFO,
                        DiagnosticPrivacy.REDACTED,
                        Map.of("sessionId", Long.toString(payload.sessionId()))
                ));
            }
        } else {
            // A silent mark means the turn ended without an arbiter: empty or failed recognition, a
            // cancellation, or a stop gesture. There is no arbitration coming to consume the frame, so
            // release it now and let the marker follow the live frame again.
            contextFreezeStore.abandon(payload.sessionId());
            diagnostics.publish(DiagnosticEvent.now(
                    moduleId(),
                    "SPEECH_CONTEXT_ABANDONED",
                    DiagnosticSeverity.INFO,
                    DiagnosticPrivacy.REDACTED,
                    Map.of("sessionId", Long.toString(payload.sessionId()))
            ));
            refreshPartner(currentPlayerId(), now);
        }
        context.complete(envelope.envelopeId());
    }

    /**
     * The frame a turn is arbitrated against: the newest interaction digest, never a fresh capture.
     *
     * <p>The marker on screen was computed from this same digest, so pinning the turn to it is what keeps "the
     * participant shown" and "the participant that gets the turn" from drifting apart. A capture taken at this
     * instant would be fresher than the screen and could therefore name somebody the player is not looking at.</p>
     *
     * <p>Before the first push of a session there is no digest, and the frame is empty — which is also exactly
     * what the screen shows at that moment.</p>
     */
    private DialogueContextFrame currentInteractionFrame() {
        PresenceInteractionContextPayload digest = interactionContext;
        return digest == null ? DialogueContextFrame.empty("") : interactionContextMapper.toFrame(digest);
    }

    /**
     * The player id a spoken turn is attributed to.
     *
     * <p>Presence is the only side that knows the account id, so a turn takes it from the latest digest.
     * Before the first digest arrives there is nothing to read while the request contract still requires a
     * non-blank id; the client-scope fallback covers that window without inventing a player.</p>
     */
    private String currentPlayerId() {
        PresenceInteractionContextPayload digest = interactionContext;
        String playerId = digest == null ? "" : digest.playerId();
        return playerId.isBlank() ? LOCAL_PLAYER_ID_FALLBACK : playerId;
    }

    private DialogueContextFrame contextForArbitration(DialogueArbitrationRequestPayload payload, long now) {
        if (payload.sourceSessionId() <= 0L) {
            return unavailableOrUnknownContext(payload.playerId());
        }
        contextFreezeStore.sweep(now);
        Optional<DialogueContextFrame> frozen = contextFreezeStore.consume(payload.sourceSessionId(), now);
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                frozen.isPresent() ? "SPEECH_CONTEXT_CONSUMED" : "SPEECH_CONTEXT_MISSING",
                frozen.isPresent() ? DiagnosticSeverity.INFO : DiagnosticSeverity.DEBUG,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "requestedSessionId", Long.toString(payload.sourceSessionId()),
                        "framePresent", Boolean.toString(frozen.isPresent())
                )
        ));
        return frozen.map(frame -> withPlayerId(frame, payload.playerId()))
                .orElseGet(() -> unavailableOrUnknownContext(payload.playerId()));
    }

    private DialogueContextFrame unavailableOrUnknownContext(String playerId) {
        DialogueContextFrame current = currentInteractionFrame();
        if (current.contextSnapshot().availability() == DialogueContextAvailability.WORLD_UNAVAILABLE) {
            return withPlayerId(current, playerId);
        }
        return DialogueContextFrame.empty(playerId);
    }

    private DialogueContextFrame withSpeechStart(DialogueContextFrame frame, long speechStartedAtMillis) {
        DialogueContextFrame effectiveFrame = frame == null ? DialogueContextFrame.empty("") : frame;
        return effectiveFrame.withSpeechStartedAtMillis(speechStartedAtMillis);
    }

    /** One diagnostic line per marker push, so "what the arbiter told presence" is observable in a test. */
    private void publishPartnerDiagnostic(PresencePartnerPayload payload) {
        if (payload == null || payload.playerId().isBlank()) {
            return;
        }
        String kind = payload.defaultOwner() ? "default" : payload.hasLease() ? "lease" : "pre";
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                "PARTNER_MARKER",
                DiagnosticSeverity.INFO,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "module", payload.moduleId(),
                        "participant", payload.participantId(),
                        "kind", kind,
                        "holdUntil", Long.toString(payload.holdUntilMillis())
                )
        ));
    }

    private void handleParticipantsChanged() {
        triggerSynchronizer.synchronize(participantRegistry.snapshot());
        refreshPartners(System.currentTimeMillis());
    }

    private boolean rejectWhenInactive(TianshuEnvelope envelope, ProtocolContext context) {
        if (runtimeAccepting) {
            return false;
        }
        if (context != null && envelope != null) {
            context.complete(envelope.envelopeId());
        }
        return true;
    }

    private DialogueContextFrame withPlayerId(DialogueContextFrame frame, String playerId) {
        DialogueContextFrame effectiveFrame = frame == null ? DialogueContextFrame.empty(playerId) : frame;
        return new DialogueContextFrame(
                effectiveFrame.interactionHints(),
                effectiveFrame.contextSnapshot().withPlayerId(playerId),
                // The names travel with the frame: they are what a delivery shows instead of registry ids.
                effectiveFrame.displayNames()
        );
    }

    private void respondArbitrationResultIfRequested(TianshuEnvelope envelope, DialogueArbitrationResultPayload result) {
        if (envelope.header().packetType() == PacketType.REQUEST) {
            adapter.respondArbitrationResult(envelope, result);
        }
    }

    private synchronized void handleInteractionContext(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof PresenceInteractionContextPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Interaction context payload is invalid", null);
            return;
        }
        PresenceInteractionContextPayload current = interactionContext;
        if (current != null && payload.occurredAtMillis() < current.occurredAtMillis()) {
            context.complete(envelope.envelopeId());
            return;
        }
        interactionContext = payload;
        if (payload.availability() == PresenceContextAvailability.WORLD_UNAVAILABLE) {
            contextFreezeStore.sweep(System.currentTimeMillis());
            contextFreezeStore.markWorldUnavailable(interactionContextMapper.toFrame(payload));
        }
        // The marker is recomputed from the frame resolver, not from this digest directly: while a turn is in
        // flight the resolver pins the frozen frame, so an update cannot repaint the pre-winner mid-turn.
        long now = System.currentTimeMillis();
        diagnostics.publish(DiagnosticEvent.now(
                moduleId(),
                "INTERACTION_CONTEXT",
                DiagnosticSeverity.DEBUG,
                DiagnosticPrivacy.REDACTED,
                Map.of(
                        "heldItemId", payload.heldItemId(),
                        "crosshairTypeId", payload.crosshairEntityTypeId(),
                        "screen", payload.screenKind().name(),
                        "frozen", Boolean.toString(contextFreezeStore.active(now).isPresent())
                )
        ));
        refreshPartner(payload.playerId(), now);
        context.complete(envelope.envelopeId());
    }

    /**
     * The participant a turn spoken right now would go to.
     *
     * <p>This is the same rule the partner marker shows: a context claim first, then a live lease, then the
     * default owner. It needs neither text nor a session, which is what lets an interrupt use it: the target of
     * "stop" is whoever the player is currently addressing, not whoever happened to own the previous turn.</p>
     */
    private synchronized DialogueArbitrationDecision decideCurrentTarget(String playerId, long now) {
        List<DialogueParticipantDescriptor> participants = participantRegistry.snapshot();
        pruneLease(participants, now);
        DialogueContextFrame frame = markerFrame(playerId, now);
        List<DialogueClaim> contextClaims = claimEngine.collectLocalClaims(
                participants, frame.interactionHints(), frame.contextSnapshot());
        Optional<DialogueParticipantDescriptor> defaultOwner = resolveDefaultOwner(participants);
        return arbitrationPolicy.decide(
                participants, contextClaims, partnerTracker.holder(now), defaultOwner);
    }

    /**
     * The one frame the player-facing pre-winner is derived from.
     *
     * <p>This is the structural half of the freeze contract: callers do not need to remember whether a turn
     * is in flight, because the answer to "what is the player pointing at right now" is the frozen frame
     * while the turn is unresolved, and the latest digest otherwise. Pinning it here also keeps an interrupt
     * aimed at the turn's target instead of whatever the player turned to after pressing the key.</p>
     */
    private DialogueContextFrame markerFrame(String playerId, long now) {
        String effectivePlayerId = playerId == null ? "" : playerId;
        Optional<DialogueContextFrame> frozen = contextFreezeStore.active(now);
        if (frozen.isPresent()) {
            return withPlayerId(frozen.get(), effectivePlayerId);
        }
        return withPlayerId(currentInteractionFrame(), effectivePlayerId);
    }

    /**
     * Recomputes the marker from the latest digest without a round having happened.
     *
     * <p>The decision comes from the shared current-target computation, so the marker and an interrupt request
     * can never disagree about who is addressed. A lease holder that also happens to be the pre-winner keeps its
     * lease fields, so the countdown does not disappear just because the player looked at it.</p>
     */
    private synchronized void refreshPartner(String playerId, long now) {
        if (playerId == null || playerId.isBlank()) {
            return;
        }
        DialogueArbitrationDecision decision = decideCurrentTarget(playerId, now);
        if (decision.accepted()) {
            boolean defaultOwner = DialogueArbitrationPolicy.REASON_DEFAULT_OWNER.equals(decision.reason());
            publishPartner(partnerFor(playerId, decision.owner(), defaultOwner, now));
        } else {
            publishPartner(PresencePartnerPayload.empty(playerId, now));
        }
        schedulePartnerExpiry(now);
    }

    /**
     * A user stop gesture: resolve the current target and broadcast the request; change nothing else.
     *
     * <p>The arbiter does not cancel on the sender's behalf. It names the participant to stop, and that
     * participant decides what stopping means and whether to release its own session.</p>
     */
    private void handleInterruptRequest(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof DialogueInterruptRequestPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Dialogue interrupt request payload is invalid", null);
            return;
        }
        if (!AsrProtocolAdapter.MODULE_ID.equals(envelope.header().sourceId())) {
            context.fail(envelope.envelopeId(), "DIALOGUE_INTERRUPT_NOT_TRUSTED",
                    "Only the speech input module may request a dialogue interrupt", null);
            return;
        }
        long now = Math.max(payload.occurredAtMillis(), System.currentTimeMillis());
        String playerId = currentPlayerId();
        DialogueArbitrationDecision decision = decideCurrentTarget(playerId, now);
        if (!decision.accepted()) {
            // No participant can be addressed right now, so there is nothing to stop.
            diagnostics.publish(DiagnosticEvent.now(
                    moduleId(),
                    "DIALOGUE_INTERRUPT_UNRESOLVED",
                    DiagnosticSeverity.DEBUG,
                    DiagnosticPrivacy.REDACTED,
                    Map.of("playerId", playerId, "reason", decision.reason() == null ? "" : decision.reason())
            ));
            context.complete(envelope.envelopeId());
            return;
        }
        adapter.publishInterruptRequested(new DialogueInterruptRequestedPayload(
                playerId, decision.owner().moduleId(), decision.owner().participantId(), now));
        context.complete(envelope.envelopeId());
    }

    /** Builds the marker payload; the lease fields only travel when the shown participant owns the lease. */
    private PresencePartnerPayload partnerFor(
            String playerId,
            DialogueParticipantDescriptor owner,
            boolean defaultOwner,
            long now
    ) {
        if (owner == null) {
            return PresencePartnerPayload.empty(playerId, now);
        }
        boolean showLease = !defaultOwner
                && partnerTracker.holds(owner, now);
        return new PresencePartnerPayload(
                playerId,
                owner.moduleId(),
                owner.participantId(),
                owner.hasPartnerIcon() ? owner.icon() : "",
                defaultOwner,
                showLease ? partnerTracker.leaseUntilMillis(now) : 0L,
                showLease ? partnerTracker.leaseDurationMillis(now) : 0L,
                now
        );
    }

    private void publishPartner(PresencePartnerPayload payload) {
        if (payload == null || payload.playerId().isBlank()) {
            return;
        }
        if (payload.sameDisplay(lastPartnerPayload)) {
            return;
        }
        lastPartnerPayload = payload;
        adapter.publishPartner(payload);
        publishPartnerDiagnostic(payload);
    }

    /** Drops a lease whose participant is gone, so the marker cannot point at an unregistered participant. */
    private void pruneLease(List<DialogueParticipantDescriptor> participants, long now) {
        partnerTracker.holder(now).ifPresent(holder -> {
            boolean registered = participants.stream()
                    .anyMatch(participant -> holder.moduleId().equals(participant.moduleId())
                            && holder.participantId().equals(participant.participantId()));
            if (!registered) {
                partnerTracker.clear();
            }
        });
    }

    /**
     * Redraws the marker that is already on screen, after a participant change or a settings edit.
     *
     * <p>Nothing is published when no marker has ever been shown and no digest has arrived yet: a refresh is
     * about what the player already sees, and inventing a marker at assembly time would put one on screen
     * before the world session exists.</p>
     */
    private synchronized void refreshPartners(long now) {
        if (interactionContext == null && lastPartnerPayload == null) {
            return;
        }
        refreshPartner(currentPlayerId(), now);
    }

    /**
     * Recomputes the marker after the player changed the default owner.
     *
     * <p>Nothing else in the marker depends on that setting, so a single refresh is enough: the arbitration reads
     * the setting on its own when the next turn arrives.</p>
     */
    private void refreshPartnersOnDefaultOwnerChange() {
        refreshPartners(System.currentTimeMillis());
    }

    /**
     * Who owns a turn that no claim and no lease selected, according to the player's setting.
     *
     * <p>Resolved on every decision instead of cached: the setting can change while a world is open, and a cached
     * answer would keep sending turns to the module the player just replaced.</p>
     */
    private Optional<DialogueParticipantDescriptor> resolveDefaultOwner(List<DialogueParticipantDescriptor> participants) {
        return defaultOwnerResolver.resolve(participants, defaultOwnerSettings);
    }

    private void schedulePartnerExpiry(long now) {
        synchronized (partnerExpiryLock) {
            cancelPartnerExpiryLocked();
            if (runtimeContext == null || !partnerTracker.leaseAlive(now)) {
                return;
            }
            long delay = Math.max(1L, partnerTracker.leaseUntilMillis(now) - now);
            long generation = partnerExpiryGeneration.incrementAndGet();
            partnerExpiryHandle = runtime.schedule(
                    ProtocolTaskSpec.builder()
                            .moduleId(moduleId())
                            .lane(ExecutionLane.SCHEDULED)
                            .taskId("ia.partner-lease-expiry")
                            .build(),
                    () -> onPartnerLeaseExpired(generation),
                    Duration.ofMillis(delay)
            );
        }
    }

    private void cancelPartnerExpiry() {
        synchronized (partnerExpiryLock) {
            cancelPartnerExpiryLocked();
        }
    }

    /**
     * Cancels the pending expiry and invalidates the generation.
     *
     * <p>The generation bump covers a task that is already running: cancelling its handle does not stop a
     * body that has started, and that body must not repaint a marker after a newer lease was scheduled.</p>
     */
    private void cancelPartnerExpiryLocked() {
        ProtocolTaskHandle handle = partnerExpiryHandle;
        partnerExpiryHandle = null;
        partnerExpiryGeneration.incrementAndGet();
        if (handle != null && !handle.isDone()) {
            handle.cancel("IA_PARTNER_LEASE_RENEWED");
        }
    }

    private void onPartnerLeaseExpired(long generation) {
        if (generation != partnerExpiryGeneration.get() || !runtimeAccepting) {
            return;
        }
        refreshPartner(currentPlayerId(), System.currentTimeMillis());
    }

    private void handleSessionControl(TianshuEnvelope envelope, ProtocolContext context) {
        if (rejectWhenInactive(envelope, context)) {
            return;
        }
        if (!(envelope.payload() instanceof DialogueSessionControlPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "Dialogue session control payload is invalid", null);
            return;
        }
        long now = System.currentTimeMillis();
        lifecycleSweeper.sweep(envelope, now);
        Optional<DialogueSession> optionalSession = sessionStore.find(payload.sessionId());
        if (optionalSession.isEmpty()) {
            context.fail(envelope.envelopeId(), "SESSION_NOT_FOUND", "Dialogue session not found", null);
            return;
        }
        DialogueSession session = optionalSession.get();
        DialogueAccessDecision accessDecision = accessController.authorizeSessionControl(session, payload.requesterModuleId(), payload.requesterParticipantId());
        if (!accessDecision.allowed()) {
            context.fail(envelope.envelopeId(), accessDecision.reasonCode(), accessDecision.message(), null);
            return;
        }
        DialogueSessionControlDecision controlDecision = sessionControlPolicy.decide(session, payload.action(), now);
        if (!controlDecision.allowed()) {
            context.fail(envelope.envelopeId(), controlDecision.reasonCode(), controlDecision.message(), null);
            return;
        }
        if (payload.action() == DialogueSessionControlAction.EXTEND_PROCESSING) {
            Optional<DialogueParticipantDescriptor> owner = participantRegistry.find(session.ownerModuleId(), session.ownerParticipantId());
            if (owner.isEmpty()) {
                context.fail(envelope.envelopeId(), "SESSION_OWNER_NOT_FOUND", "Dialogue session owner is not registered", null);
                return;
            }
            if (!owner.get().turnProcessingPolicy().extendable()) {
                context.fail(envelope.envelopeId(), "SESSION_PROCESSING_EXTENSION_NOT_ALLOWED", "Dialogue session owner does not allow processing extension", null);
                return;
            }
            Optional<DialogueSession> extended = sessionStore.extendProcessing(
                    session.sessionId(),
                    now,
                    owner.get().turnProcessingPolicy().extendDeadlineAt(session.createdAtMillis(), now, payload.requestedProcessingMillis())
            );
            if (extended.isEmpty()) {
                failSessionChangedState(context, envelope);
                return;
            }
            eventPublisher.publish(envelope, extended.get(), DialogueSessionEventType.CONVERSATION_CLAIMED, null, "PROCESSING_EXTENDED", now);
        } else if (payload.action() == DialogueSessionControlAction.INTERRUPT_ACK) {
            Optional<DialogueSession> interrupted = sessionStore.interrupting(session.sessionId(), now);
            if (interrupted.isEmpty()) {
                failSessionChangedState(context, envelope);
                return;
            }
            eventPublisher.publish(envelope, interrupted.get(), DialogueSessionEventType.CONVERSATION_INTERRUPTED, null, "INTERRUPT_ACK", now);
        } else {
            DialogueReleaseReason reason = payload.reason() == null ? DialogueReleaseReason.OWNER_COMPLETED : payload.reason();
            Optional<DialogueSession> released = sessionStore.release(session.sessionId(), reason, now);
            if (released.isEmpty()) {
                failSessionChangedState(context, envelope);
                return;
            }
            eventPublisher.publish(envelope, released.get(), DialogueSessionEventType.CONVERSATION_RELEASED, reason, payload.action().name(), now);
            eventPublisher.publish(envelope, released.get(), DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, reason, payload.action().name(), now);
        }
        context.complete(envelope.envelopeId());
    }

    /** The control was authorized but the session reached another state first; the caller gets a reason. */
    private void failSessionChangedState(ProtocolContext context, TianshuEnvelope envelope) {
        context.fail(envelope.envelopeId(), "SESSION_STATE_CHANGED",
                "Dialogue session changed state before the control was applied", null);
    }

    private DialogueSession claimSession(DialogueArbitrationRequestPayload payload, DialogueParticipantDescriptor owner, long now) {
        return sessionStore.createClaimed(payload.playerId(), payload.turnId(), owner, now);
    }

    private boolean ownerChanged(Optional<DialogueSession> activeSession, DialogueParticipantDescriptor owner) {
        return activeSession.isPresent() && !activeSession.get().ownedBy(owner.moduleId(), owner.participantId());
    }

    private void releasePreviousTurnIfPresent(TianshuEnvelope envelope, Optional<DialogueSession> activeSession, DialogueSession currentSession, long now) {
        if (activeSession.isEmpty()) {
            return;
        }
        DialogueSession previous = activeSession.get();
        if (previous.sessionId().equals(currentSession.sessionId())) {
            return;
        }
        sessionStore.release(previous.sessionId(), DialogueReleaseReason.PREEMPTED, now)
                .ifPresent(released -> {
                    eventPublisher.publish(envelope, released, DialogueSessionEventType.CONVERSATION_RELEASED, DialogueReleaseReason.PREEMPTED, "TURN_SUPERSEDED", now);
                    eventPublisher.publish(envelope, released, DialogueSessionEventType.CONVERSATION_SESSION_FINISHED, DialogueReleaseReason.PREEMPTED, "TURN_SUPERSEDED", now);
                });
    }

    private DialogueArbitrationResultPayload acceptedResult(DialogueArbitrationRequestPayload request, DialogueSession session, DialogueParticipantDescriptor owner, String reason) {
        return new DialogueArbitrationResultPayload(request.requestId(), session.sessionId(), true, owner.moduleId(), owner.participantId(), owner.routeCapability(), reason, session.processingDeadlineMillis());
    }

    private DialogueArbitrationResultPayload rejectedResult(DialogueArbitrationRequestPayload request, DialogueSession session, String reason) {
        return new DialogueArbitrationResultPayload(request.requestId(), session.sessionId(), false, "", "", "", reason, session.processingDeadlineMillis());
    }

}
