package com.rheinmetal.tianshu.lab.bridge.echo;

import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.echo.TtsModelService;
import com.rheinmetal.tianshu.echo.TtsModuleId;
import com.rheinmetal.tianshu.echo.TtsModuleService;
import com.rheinmetal.tianshu.echo.TtsVoiceLibraryService;
import com.rheinmetal.tianshu.echo.contract.TtsAudioAckPayload;
import com.rheinmetal.tianshu.echo.contract.TtsAudioPayload;
import com.rheinmetal.tianshu.echo.contract.TtsControlPayload;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackPlacement;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackStatusPayload;
import com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload;
import com.rheinmetal.tianshu.echo.contract.TtsSpeakPayload;
import com.rheinmetal.tianshu.echo.contract.TtsSynthesisRequestPayload;
import com.rheinmetal.tianshu.echo.contract.TtsTextInputMode;
import com.rheinmetal.tianshu.echo.contract.TtsVoiceOptions;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.echo.protocol.TtsCapabilities;
import com.rheinmetal.tianshu.echo.protocol.TtsTopics;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeSnapshot;
import com.rheinmetal.tianshu.echo.voice.TtsVoiceCloneRegistry;
import com.rheinmetal.tianshu.protocol.BrokerType;
import com.rheinmetal.tianshu.protocol.CompletionPolicy;
import com.rheinmetal.tianshu.protocol.EnvelopeBuilder;
import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import com.rheinmetal.tianshu.protocol.PacketType;
import com.rheinmetal.tianshu.protocol.PayloadType;
import com.rheinmetal.tianshu.protocol.Priority;
import com.rheinmetal.tianshu.protocol.ProtocolTopics;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.protocol.adapter.AdapterDefaults;
import com.rheinmetal.tianshu.protocol.payload.ModuleStatusPayload;
import com.rheinmetal.tianshu.protocol.registry.CapabilityDescriptor;
import com.rheinmetal.tianshu.protocol.registry.EnvelopeHandler;
import com.rheinmetal.tianshu.protocol.registry.ModuleDescriptor;
import com.rheinmetal.tianshu.protocol.registry.TopicSubscriptionDescriptor;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Drives echo through the public protocol runtime, exactly the way an unrelated module would.
 *
 * <p>Nothing here reaches into the module's handlers or its runtime: a request is an envelope submitted
 * to a capability id, a response is an envelope delivered to a handler this probe registered for that
 * request's envelope id, and status is observed on the module's published topics. The payload records in
 * {@code com.rheinmetal.tianshu.echo.contract} and the ids in {@code .protocol} are the published wire
 * contract, which is what an external caller compiles against.</p>
 *
 * <p>The probe is deliberately synchronous. The acceptance suite runs on its own worker thread, so waiting
 * on a response here never blocks a game thread.</p>
 */
public final class LabEchoProbe {

    /** The module id echo registers its capabilities, topics and services under. */
    public static final String ECHO_MODULE = TtsModuleId.VALUE;
    /** The id this bench submits under; it is also the owner of any voice this probe imports. */
    public static final String PROBE_SOURCE = "module.lab";

    /** The capability ids an external caller may use; each must be registered exactly once. */
    public static final List<String> CAPABILITIES = List.of(
            TtsCapabilities.TTS_SPEAK,
            TtsCapabilities.TTS_SYNTHESIZE,
            TtsCapabilities.TTS_CONTROL,
            TtsCapabilities.TTS_AUDIO_ACK);

    private static final String RESPONSE_MODULE = "module.lab.responses";
    private static final AdapterDefaults RESPONSE_DEFAULTS = AdapterDefaults.standard()
            .withConcurrency(Math.max(2, Runtime.getRuntime().availableProcessors()), 4_096);

    private final ModuleRuntimeAccess runtime;
    private final ModuleServiceRegistry services;
    private final List<ModuleStatus> statuses = new CopyOnWriteArrayList<>();
    private final List<TtsRequestStatusPayload> requestStatuses = new CopyOnWriteArrayList<>();
    private final List<TtsPlaybackStatusPayload> playbackStatuses = new CopyOnWriteArrayList<>();
    private final AtomicBoolean statusWatch = new AtomicBoolean();
    private final AtomicBoolean topicWatch = new AtomicBoolean();

    public LabEchoProbe(ModuleRuntimeAccess runtime, ModuleServiceRegistry services) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.services = Objects.requireNonNull(services, "services");
    }

    // ---------------------------------------------------------------- availability

    /** Whether every capability is declared on this side, exactly once. */
    public boolean capabilitiesInstalled() {
        return CAPABILITIES.stream().allMatch(id -> providerCount(id) == 1);
    }

    public int providerCount(String capabilityId) {
        return runtime.capabilityRegistrations(capabilityId).size();
    }

    /** The module row for one capability id; empty when nobody declares it. */
    public Optional<com.rheinmetal.tianshu.protocol.runtime.ProtocolCapabilityRegistration> registration(String capabilityId) {
        List<com.rheinmetal.tianshu.protocol.runtime.ProtocolCapabilityRegistration> rows = runtime.capabilityRegistrations(capabilityId);
        return rows.size() == 1 ? Optional.of(rows.get(0)) : Optional.empty();
    }

    public Optional<TtsModuleService> moduleService() {
        return services.find(TtsModuleService.class);
    }

    public Optional<TtsModelService> modelService() {
        return services.find(TtsModelService.class);
    }

    public Optional<TtsVoiceLibraryService> voiceLibrary() {
        return services.find(TtsVoiceLibraryService.class);
    }

    public Optional<TtsVoiceCloneRegistry> voiceRegistry() {
        return services.find(TtsVoiceCloneRegistry.class);
    }

    public TtsRuntimeSnapshot runtimeSnapshot() {
        return moduleService().map(TtsModuleService::snapshot).orElseGet(TtsRuntimeSnapshot::unbound);
    }

    public List<TtsModelInfo> catalog() {
        return modelService().map(TtsModelService::catalog).orElse(List.of());
    }

    /** Whether a model is installed for the configured name, i.e. a real call can be attempted. */
    public boolean synthesisReady() {
        return synthesisUnavailableReason().isEmpty();
    }

    /**
     * Why {@link #synthesisReady()} is false; empty when a real call can be attempted.
     *
     * <p>The rows report this verbatim: "no model" and "runtime not started" are different conditions, and a
     * skip that names the wrong one sends the reader to the wrong setting.</p>
     */
    public String synthesisUnavailableReason() {
        TtsRuntimeSnapshot runtime = runtimeSnapshot();
        if (!runtime.bound()) {
            return "the runtime is not bound";
        }
        if (!runtime.running()) {
            return "the runtime is not running";
        }
        if (!runtime.synthesisReady()) {
            return "the runtime is not ready to synthesise (the model is not loaded)";
        }
        Optional<TtsModelService> models = modelService();
        if (models.isEmpty()) {
            return "the model service is not registered";
        }
        TtsModelService service = models.get();
        if (service.currentConfiguredModelName().isBlank()) {
            return "no voice model is configured";
        }
        TtsModelInfo info = service.resolveCurrentModelInfo();
        if (info == null) {
            return "the configured model is not in the catalog";
        }
        if (!service.hasModelContent(info)) {
            return "the configured model is not installed";
        }
        return "";
    }

    // ---------------------------------------------------------------- watches

    /**
     * Subscribes to {@code MODULE.STATUS} and keeps echo's notices.
     *
     * <p>Called when the probe is bound, not when a case runs: the lifecycle notices that prove the row are
     * published while the module starts, so a case that subscribed afterwards would only ever see the next
     * transition.</p>
     */
    public void watchModuleStatus() {
        if (!statusWatch.compareAndSet(false, true)) {
            return;
        }
        try {
            TopicSubscriptionDescriptor subscription = new TopicSubscriptionDescriptor(
                    ProtocolTopics.MODULE_STATUS,
                    PayloadType.of("MODULE_STATUS"),
                    ModuleStatusPayload.class,
                    BrokerType.BOUNDED_QUEUE,
                    EnumSet.of(PacketType.EVENT),
                    Priority.LOW,
                    CompletionPolicy.AUTO_COMPLETE_ON_RETURN
            );
            runtime.subscribeTopic(responseModule(RESPONSE_MODULE + ".status"), subscription, (envelope, context) -> {
                if (envelope.payload() instanceof ModuleStatusPayload payload
                        && ECHO_MODULE.equals(payload.status().moduleId())) {
                    statuses.add(payload.status());
                }
            });
        } catch (RuntimeException unavailable) {
            statusWatch.set(false);
        }
    }

    /** Subscribes to the two topics echo produces; tolerant of the module registering them later. */
    public void watchTtsTopics() {
        if (!topicWatch.compareAndSet(false, true)) {
            return;
        }
        boolean requestStatus = subscribeTopic(
                TtsTopics.TTS_REQUEST_STATUS,
                "TTS_REQUEST_STATUS",
                TtsRequestStatusPayload.class,
                payload -> requestStatuses.add(payload));
        boolean playback = subscribeTopic(
                TtsTopics.TTS_PLAYBACK,
                "TTS_PLAYBACK_STATUS",
                TtsPlaybackStatusPayload.class,
                payload -> playbackStatuses.add(payload));
        if (!requestStatus || !playback) {
            topicWatch.set(false);
        }
    }

    private <T extends ITianshuPayload> boolean subscribeTopic(String topicId, String payloadTypeName,
                                                               Class<T> payloadClass,
                                                               java.util.function.Consumer<T> sink) {
        try {
            TopicSubscriptionDescriptor subscription = new TopicSubscriptionDescriptor(
                    topicId,
                    PayloadType.of(payloadTypeName),
                    payloadClass,
                    BrokerType.BOUNDED_QUEUE,
                    EnumSet.of(PacketType.EVENT),
                    Priority.LOW,
                    CompletionPolicy.AUTO_COMPLETE_ON_RETURN
            );
            runtime.subscribeTopic(responseModule(RESPONSE_MODULE + "." + topicId.replace('.', '_')), subscription,
                    (envelope, context) -> {
                        if (payloadClass.isInstance(envelope.payload())) {
                            sink.accept(payloadClass.cast(envelope.payload()));
                        }
                    });
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public List<ModuleStatus> statuses() {
        return List.copyOf(statuses);
    }

    public List<TtsRequestStatusPayload> requestStatuses() {
        return List.copyOf(requestStatuses);
    }

    public List<TtsPlaybackStatusPayload> playbackStatuses() {
        return List.copyOf(playbackStatuses);
    }

    // ---------------------------------------------------------------- calls

    /**
     * One {@code TTS_SYNTHESIZE} request, waiting for the {@code TTS_AUDIO} response.
     *
     * <p>The audio is acknowledged before returning: echo keeps the request open until the caller takes
     * ownership, and a probe that never acknowledged would leave the delivery queue full for the next case.</p>
     */
    public TtsAudioPayload synthesize(String text, long timeoutMillis) throws InterruptedException {
        String requestId = "lab.echo.synth." + System.nanoTime();
        TtsSynthesisRequestPayload payload = new TtsSynthesisRequestPayload(
                requestId, text, 60_000L, TtsVoiceOptions.defaults());
        try (Pending pending = prepare(TtsCapabilities.TTS_SYNTHESIZE, "TTS_TEXT", payload, false)) {
            pending.expect("TTS_AUDIO", TtsAudioPayload.class);
            pending.submit();
            if (!pending.awaitPayload(TtsAudioPayload.class, timeoutMillis)) {
                throw new IllegalStateException("no TTS_AUDIO response for " + requestId);
            }
            TtsAudioPayload audio = pending.snapshot().first(TtsAudioPayload.class);
            acknowledge(audio.requestId());
            return audio;
        }
    }

    /** One {@code TTS_SPEAK} command; status arrives on the request-status topic, not as a response. */
    public String speak(String text) {
        TtsSpeakPayload payload = new TtsSpeakPayload(
                text, 0, 0L, TtsPlaybackPlacement.DROP_IF_BUSY, TtsTextInputMode.DOCUMENT, TtsVoiceOptions.defaults());
        TianshuEnvelope request = prepare(TtsCapabilities.TTS_SPEAK, "TTS_TEXT", payload, true).request();
        runtime.submit(request);
        return request.envelopeId();
    }

    /**
     * One {@code TTS_CONTROL} command. Echo completes it without a response payload.
     *
     * <p>The capability declares {@code CRITICAL} as its minimum accepted priority, so a caller that leaves the
     * default is refused by the registry before the handler runs — that is a protocol test of its own, not
     * something this bench should trip over.</p>
     */
    public void control(TtsControlPayload payload) {
        runtime.submit(EnvelopeBuilder
                .commandToCapability(PROBE_SOURCE, TtsCapabilities.TTS_CONTROL, PayloadType.CUSTOM, payload)
                .priority(Priority.CRITICAL)
                .build());
    }

    /** Hands a complete PCM delivery over to its caller, as the protocol requires. */
    public void acknowledge(String requestId) {
        runtime.submit(EnvelopeBuilder
                .commandToCapability(PROBE_SOURCE, TtsCapabilities.TTS_AUDIO_ACK,
                        PayloadType.of("TTS_AUDIO_ACK"), new TtsAudioAckPayload(requestId))
                .build());
    }

    /** Waits until {@code condition} holds over the notices this probe collected. */
    public boolean awaitStatuses(Predicate<ModuleStatus> condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (statuses.stream().anyMatch(condition)) {
                return true;
            }
            Thread.sleep(10L);
        }
        return statuses.stream().anyMatch(condition);
    }

    public boolean awaitRequestStatuses(Predicate<TtsRequestStatusPayload> condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (requestStatuses.stream().anyMatch(condition)) {
                return true;
            }
            Thread.sleep(10L);
        }
        return requestStatuses.stream().anyMatch(condition);
    }

    public boolean awaitPlaybackStatuses(Predicate<TtsPlaybackStatusPayload> condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (playbackStatuses.stream().anyMatch(condition)) {
                return true;
            }
            Thread.sleep(10L);
        }
        return playbackStatuses.stream().anyMatch(condition);
    }

    // ---------------------------------------------------------------- pending machinery

    /** Builds one request envelope without submitting it. */
    public Pending prepare(String capabilityId, String payloadTypeName, ITianshuPayload payload, boolean command) {
        TianshuEnvelope request = (command
                ? EnvelopeBuilder.commandToCapability(PROBE_SOURCE, capabilityId, PayloadType.of(payloadTypeName), payload)
                : EnvelopeBuilder.requestCapability(PROBE_SOURCE, capabilityId, PayloadType.of(payloadTypeName), payload))
                .build();
        return new Pending(request);
    }

    /** Everything one call produced: the request envelope and the responses that arrived for it. */
    public record Call(TianshuEnvelope request, List<TianshuEnvelope> responses) {
        public Call {
            responses = responses == null ? List.of() : List.copyOf(responses);
        }

        public <T> List<T> payloads(Class<T> type) {
            List<T> matches = new ArrayList<>();
            for (TianshuEnvelope response : responses) {
                if (type.isInstance(response.payload())) {
                    matches.add(type.cast(response.payload()));
                }
            }
            return List.copyOf(matches);
        }

        public <T> T first(Class<T> type) {
            List<T> matches = payloads(type);
            return matches.isEmpty() ? null : matches.get(0);
        }

        /** Every response envelope that came from echo itself. */
        public boolean allFromEcho() {
            for (TianshuEnvelope response : responses) {
                if (!ECHO_MODULE.equals(response.header().sourceId())) {
                    return false;
                }
            }
            return !responses.isEmpty();
        }

        /** Whether every response names this request as its parent, which is how correlation works. */
        public boolean allAnswerTheRequest() {
            for (TianshuEnvelope response : responses) {
                if (!request.envelopeId().equals(response.parentId())) {
                    return false;
                }
            }
            return !responses.isEmpty();
        }
    }

    /** A submitted call whose response handlers are still registered. */
    public final class Pending implements AutoCloseable {

        private final TianshuEnvelope request;
        private final List<TianshuEnvelope> responses = new CopyOnWriteArrayList<>();
        private boolean submitted;

        private Pending(TianshuEnvelope request) {
            this.request = request;
        }

        public TianshuEnvelope request() {
            return request;
        }

        public void expect(String payloadTypeName, Class<? extends ITianshuPayload> payloadClass) {
            CapabilityDescriptor capability = new CapabilityDescriptor(
                    "lab.response." + payloadTypeName,
                    PayloadType.of(payloadTypeName),
                    payloadClass,
                    BrokerType.BOUNDED_QUEUE,
                    EnumSet.of(PacketType.RESPONSE),
                    Priority.LOW,
                    CompletionPolicy.MANUAL_COMPLETE
            );
            EnvelopeHandler handler = (envelope, context) -> {
                if (payloadClass.isInstance(envelope.payload())) {
                    responses.add(envelope);
                }
                context.complete(envelope.envelopeId());
            };
            runtime.registerResponseHandler(request.envelopeId(), responseModule(RESPONSE_MODULE), capability, handler);
        }

        public void submit() {
            if (!submitted) {
                submitted = true;
                runtime.submit(request);
            }
        }

        public boolean awaitPayload(Class<? extends ITianshuPayload> type, long timeoutMillis)
                throws InterruptedException {
            return await(envelope -> type.isInstance(envelope.payload()), timeoutMillis);
        }

        public boolean await(Predicate<TianshuEnvelope> condition, long timeoutMillis) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (System.currentTimeMillis() < deadline) {
                for (TianshuEnvelope envelope : responses) {
                    if (condition.test(envelope)) {
                        return true;
                    }
                }
                Thread.sleep(10L);
            }
            for (TianshuEnvelope envelope : responses) {
                if (condition.test(envelope)) {
                    return true;
                }
            }
            return false;
        }

        public Call snapshot() {
            return new Call(request, List.copyOf(responses));
        }

        @Override
        public void close() {
            runtime.unregisterResponseHandlers(request.envelopeId());
        }
    }

    private ModuleDescriptor responseModule(String moduleId) {
        return new ModuleDescriptor(
                moduleId,
                List.of(),
                RESPONSE_DEFAULTS.threadPolicy(),
                RESPONSE_DEFAULTS.cancellationScope(),
                RESPONSE_DEFAULTS.failurePolicy(),
                RESPONSE_DEFAULTS.deliveryPolicy(),
                RESPONSE_DEFAULTS.cancellable(),
                RESPONSE_DEFAULTS.supportsStreaming(),
                RESPONSE_DEFAULTS.maxConcurrency(),
                RESPONSE_DEFAULTS.queueCapacity()
        );
    }
}