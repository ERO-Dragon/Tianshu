package com.rheinmetal.tianshu.lab.bridge.weaving;

import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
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
import com.rheinmetal.tianshu.weaving.LlmModelService;
import com.rheinmetal.tianshu.weaving.LlmModuleService;
import com.rheinmetal.tianshu.weaving.contract.LLMCacheManagePayload;
import com.rheinmetal.tianshu.weaving.contract.LLMCacheManageResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPrimitiveQueryPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPrimitiveResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptStreamChunkPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMRuntimeSnapshotPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload;
import com.rheinmetal.tianshu.weaving.protocol.LlmCapabilities;
import com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeSnapshot;
import com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeState;
import com.rheinmetal.tianshu.weaving.service.LLMService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Drives weaving through the public protocol runtime, exactly the way an unrelated module would.
 *
 * <p>Nothing here reaches into weaving's handlers or its runtime state: a request is an envelope
 * submitted to a capability id, and an answer is a response envelope delivered to a handler this
 * probe registered for that request's envelope id. The payload records in
 * {@code com.rheinmetal.tianshu.weaving.contract} are the published wire contract, which is what an
 * external caller has to compile against.</p>
 *
 * <p>The probe is deliberately synchronous. The acceptance suite runs on its own worker thread, so
 * waiting on a response here never blocks a game thread; the cases read like the checklist they
 * implement instead of callback chains.</p>
 */
public final class LabWeavingProbe {

    /** The module id weaving registers its capabilities under. */
    public static final String WEAVING_MODULE = "module.weaving";
    /** The id this bench submits under; the response envelopes carry it as their target. */
    public static final String PROBE_SOURCE = "module.lab";
    /** The wiring bench endpoint from the acceptance plan; only used by the catalog case. */
    public static final String ACCEPTANCE_ENDPOINT = "http://127.0.0.1:18089/v1";
    public static final long DEFAULT_TIMEOUT_MILLIS = 30_000L;

    /** One module id for the probe's response handlers: the registry keeps one row per module id. */
    private static final String RESPONSE_MODULE = "module.lab.responses";
    private static final AdapterDefaults RESPONSE_DEFAULTS = AdapterDefaults.standard()
            .withConcurrency(Math.max(2, Runtime.getRuntime().availableProcessors()), 4_096);

    private final ModuleRuntimeAccess runtime;
    private final ModuleServiceRegistry services;
    private final java.nio.file.Path moduleDirectory;

    public LabWeavingProbe(ModuleRuntimeAccess runtime, ModuleServiceRegistry services, java.nio.file.Path moduleDirectory) {
        this.moduleDirectory = moduleDirectory;
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.services = Objects.requireNonNull(services, "services");
    }

    // ---------------------------------------------------------------- availability

    public static final List<String> CAPABILITIES = List.of(LlmCapabilities.LLM_SESSION, LlmCapabilities.LLM_REQUEST,
            LlmCapabilities.LLM_REQUEST_ADVANCED, LlmCapabilities.LLM_CACHE_MANAGE, LlmCapabilities.LLM_PRIMITIVE_QUERY);

    /** Whether all capabilities are declared on this side; the module may still be starting. */
    public boolean capabilitiesInstalled() {
        return CAPABILITIES.stream().allMatch(id -> providerCount(id) == 1);
    }

    public java.nio.file.Path archiveFolder() {
        return moduleDirectory.resolve("weaving").resolve("cache").resolve(PROBE_SOURCE);
    }

    public int providerCount(String capabilityId) {
        return runtime.capabilityRegistrations(capabilityId).size();
    }

    public Optional<LLMService> llmService() {
        return services.find(LLMService.class);
    }

    public Optional<LlmModuleService> moduleService() {
        return services.find(LlmModuleService.class);
    }

    public Optional<LlmModelService> modelService() {
        return services.find(LlmModelService.class);
    }

    public LlmRuntimeSnapshot moduleSnapshot() {
        return moduleService().map(LlmModuleService::snapshot).orElseGet(LlmRuntimeSnapshot::disabled);
    }

    /** Waits until the module reports the wanted lifecycle state; false when it never does. */
    public boolean awaitModuleState(LlmRuntimeState wanted, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (moduleSnapshot().state() == wanted) {
                return true;
            }
            Thread.sleep(50L);
        }
        return moduleSnapshot().state() == wanted;
    }

    // ---------------------------------------------------------------- protocol calls

    public Call advancedPrompt(LLMPromptRequestPayload payload, long timeoutMillis) throws InterruptedException {
        return advancedPromptAs(PROBE_SOURCE, payload, timeoutMillis);
    }

    public Call advancedPromptAs(String source, LLMPromptRequestPayload payload, long timeoutMillis) throws InterruptedException {
        return awaitPrompt(source, LlmCapabilities.LLM_REQUEST_ADVANCED, payload, timeoutMillis);
    }

    public Call sessionPrompt(LLMPromptRequestPayload payload, long timeoutMillis) throws InterruptedException {
        return awaitPrompt(PROBE_SOURCE, LlmCapabilities.LLM_REQUEST, payload, timeoutMillis);
    }

    private Call awaitPrompt(String source, String capability, LLMPromptRequestPayload payload, long timeoutMillis) throws InterruptedException {
        Pending pending = promptAsync(source, capability, payload);
        try {
            pending.awaitPayload(LLMPromptResultPayload.class, timeoutMillis);
            if (payload.stream()) {
                pending.await(envelope -> envelope.payload() instanceof LLMPromptStreamChunkPayload chunk
                        && chunk.finished(), timeoutMillis);
            }
            return pending.snapshot();
        } finally {
            pending.close();
        }
    }

    /** Starts a prompt without waiting, so a case can cancel it or run several at once. */
    public Pending advancedPromptAsync(LLMPromptRequestPayload payload) {
        return promptAsync(PROBE_SOURCE, LlmCapabilities.LLM_REQUEST_ADVANCED, payload);
    }

    private Pending promptAsync(String source, String capability, LLMPromptRequestPayload payload) {
        Pending pending = prepare(source, capability, "LLM_PROMPT_REQUEST", payload, false);
        pending.expect("LLM_PROMPT_RESULT", LLMPromptResultPayload.class);
        pending.expect("LLM_PROMPT_STREAM_CHUNK", LLMPromptStreamChunkPayload.class);
        pending.submit();
        return pending;
    }

    public LLMSessionResultPayload session(LLMSessionPayload request, long timeoutMillis) throws InterruptedException {
        var result = sessionAs(PROBE_SOURCE, request, timeoutMillis);
        if (result.errorCode() != null) {
            throw new IllegalStateException(request.action() + " " + result.errorCode());
        }
        return result;
    }

    public LLMSessionResultPayload sessionAs(String sourceId, LLMSessionPayload request, long timeoutMillis)
            throws InterruptedException {
        try (Pending pending = prepare(sourceId, LlmCapabilities.LLM_SESSION, "LLM_SESSION", request, false)) {
            pending.expect("LLM_SESSION_RESULT", LLMSessionResultPayload.class);
            pending.submit();
            var call = settle(pending, LLMSessionResultPayload.class, timeoutMillis);
            var result = call.first(LLMSessionResultPayload.class);
            if (result == null || !call.allFromWeaving() || !call.allAnswerTheRequest()) {
                throw new IllegalStateException("Missing session response for " + request.action());
            }
            return result;
        }
    }

    /** One {@code LLM.CACHE_MANAGE} call. */
    public Call cache(LLMCacheManagePayload payload, long timeoutMillis) throws InterruptedException {
        Pending pending = prepare(LlmCapabilities.LLM_CACHE_MANAGE, "LLM_CACHE_MANAGE", payload);
        pending.expect("LLM_CACHE_MANAGE_RESULT", LLMCacheManageResultPayload.class);
        pending.submit();
        try {
            pending.awaitPayload(LLMCacheManageResultPayload.class, timeoutMillis);
            return pending.snapshot();
        } finally {
            pending.close();
        }
    }

    /** One {@code LLM.PRIMITIVE_QUERY} call. */
    public Call primitive(LLMPrimitiveQueryPayload payload, long timeoutMillis) throws InterruptedException {
        return primitiveAs(PROBE_SOURCE, payload, timeoutMillis);
    }

    public Call primitiveAs(String source, LLMPrimitiveQueryPayload payload, long timeoutMillis) throws InterruptedException {
        Pending pending = prepare(source, LlmCapabilities.LLM_PRIMITIVE_QUERY, "LLM_PRIMITIVE_QUERY", payload, false);
        pending.expect("LLM_PRIMITIVE_RESULT", LLMPrimitiveResultPayload.class);
        pending.submit();
        try {
            pending.awaitPayload(LLMPrimitiveResultPayload.class, timeoutMillis);
            return pending.snapshot();
        } finally {
            pending.close();
        }
    }

    /** The runtime snapshot as an external caller reads it, through {@code STATUS}. */
    public LLMRuntimeSnapshotPayload status(long timeoutMillis) throws InterruptedException {
        Call call = primitive(LLMPrimitiveQueryPayload.status("lab.status." + System.nanoTime()), timeoutMillis);
        LLMPrimitiveResultPayload result = call.first(LLMPrimitiveResultPayload.class);
        return result == null ? LLMRuntimeSnapshotPayload.unavailable() : result.runtimeSnapshot();
    }

    /** Sends the protocol CANCEL envelope for an in-flight request. */
    public void cancel(TianshuEnvelope request, String reasonCode, String message) {
        runtime.submit(EnvelopeBuilder.cancelEnvelope(PROBE_SOURCE, request, reasonCode, message).build());
    }

    /** A pending call whose handlers are registered but which has not been submitted yet. */
    public Pending prepare(String capabilityId, String payloadTypeName, ITianshuPayload payload) {
        return prepare(capabilityId, payloadTypeName, payload, false);
    }

    /**
     * Builds one request envelope without submitting it.
     *
     * <p>{@code command} chooses {@code COMMAND} over {@code REQUEST}: both are accepted by weaving's
     * capabilities, and the acceptance plan needs each one delivered at least once.</p>
     */
    public Pending prepare(String capabilityId, String payloadTypeName, ITianshuPayload payload, boolean command) {
        return prepare(PROBE_SOURCE, capabilityId, payloadTypeName, payload, command);
    }

    private Pending prepare(String sourceId, String capabilityId, String payloadTypeName, ITianshuPayload payload, boolean command) {
        TianshuEnvelope request = (command
                ? EnvelopeBuilder.commandToCapability(sourceId, capabilityId, PayloadType.of(payloadTypeName), payload)
                : EnvelopeBuilder.requestCapability(sourceId, capabilityId, PayloadType.of(payloadTypeName), payload))
                .build();
        return new Pending(request);
    }

    /** Waits for the given payload type, then returns everything the call produced. */
    public Call settle(Pending pending, Class<? extends ITianshuPayload> terminalType, long timeoutMillis)
            throws InterruptedException {
        pending.awaitPayload(terminalType, timeoutMillis);
        return pending.snapshot();
    }

    /**
     * Subscribes to weaving's lifecycle notices on {@code MODULE.STATUS}.
     *
     * <p>The kernel channel is public: a consumer that wants to know whether the cloud lane is up
     * listens here instead of reading the module's state. Only this module's notices are kept.</p>
     */
    public void watchModuleStatus(List<ModuleStatus> sink) {
        TopicSubscriptionDescriptor subscription = new TopicSubscriptionDescriptor(
                ProtocolTopics.MODULE_STATUS,
                PayloadType.of("MODULE_STATUS"),
                ModuleStatusPayload.class,
                BrokerType.BOUNDED_QUEUE,
                EnumSet.of(PacketType.EVENT),
                Priority.LOW,
                CompletionPolicy.AUTO_COMPLETE_ON_RETURN
        );
        EnvelopeHandler handler = (envelope, context) -> {
            if (envelope.payload() instanceof ModuleStatusPayload payload
                    && WEAVING_MODULE.equals(payload.status().moduleId())) {
                sink.add(payload.status());
            }
        };
        runtime.subscribeTopic(responseModule("module.lab.status"), subscription, handler);
    }

    // ---------------------------------------------------------------- observations

    /**
     * Everything one call produced: the request envelope that was submitted and the response
     * envelopes that arrived for it.
     */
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

        public String terminalType() {
            return responses.isEmpty() ? "" : responses.get(responses.size() - 1).header().payloadType().name();
        }

        /** The business request id a prompt result or stream chunk echoes back. */
        public String requestIdOf(Class<?> type) {
            for (TianshuEnvelope response : responses) {
                if (type.isInstance(response.payload())) {
                    if (response.payload() instanceof LLMPromptResultPayload result) {
                        return result.requestId();
                    }
                    if (response.payload() instanceof LLMPromptStreamChunkPayload chunk) {
                        return chunk.requestId();
                    }
                }
            }
            return "";
        }

        /** Stream chunks in {@code index} order; the caller must never join by arrival order. */
        public List<LLMPromptStreamChunkPayload> orderedChunks() {
            List<LLMPromptStreamChunkPayload> chunks = payloads(LLMPromptStreamChunkPayload.class);
            return chunks.stream()
                    .sorted(Comparator.comparingInt(LLMPromptStreamChunkPayload::index))
                    .toList();
        }

        public LLMPromptStreamChunkPayload terminalChunk() {
            for (LLMPromptStreamChunkPayload chunk : orderedChunks()) {
                if (chunk.finished()) {
                    return chunk;
                }
            }
            return null;
        }

        /** Every response envelope that came from the module under test. */
        public boolean allFromWeaving() {
            for (TianshuEnvelope response : responses) {
                if (!WEAVING_MODULE.equals(response.header().sourceId())) {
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
            registerResponse(request.envelopeId(), payloadTypeName, payloadClass, responses);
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

    // ---------------------------------------------------------------- wiring

    private void registerResponse(String requestEnvelopeId, String payloadTypeName,
                                  Class<? extends ITianshuPayload> payloadClass,
                                  List<TianshuEnvelope> sink) {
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
                sink.add(envelope);
            }
            context.complete(envelope.envelopeId());
        };
        runtime.registerResponseHandler(requestEnvelopeId, responseModule(RESPONSE_MODULE), capability, handler);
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
