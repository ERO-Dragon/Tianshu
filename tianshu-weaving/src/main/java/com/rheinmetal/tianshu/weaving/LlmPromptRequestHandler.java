package com.rheinmetal.tianshu.weaving;

import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.service.LLMService;
import com.rheinmetal.tianshu.weaving.service.LlmPrompt;
import com.rheinmetal.tianshu.weaving.service.LlmSessions;
import com.rheinmetal.tianshu.weaving.service.LlmPromptFactory;
import com.rheinmetal.tianshu.weaving.service.LlmRequestRejectedException;
import com.rheinmetal.tianshu.weaving.service.LlmReasoningTierRejectedException;
import com.rheinmetal.tianshu.weaving.usage.LlmPromptCacheUsage;
import com.rheinmetal.tianshu.weaving.usage.LlmUsageLedger;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolContext;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Runs inference for both request capabilities. A managed turn commits its new history before
 * publishing the final result. Independent sessions and advanced requests can run concurrently.
 */
final class LlmPromptRequestHandler {
    private final LlmProtocolAdapter adapter;
    private final LlmPromptFactory promptFactory;
    private final LlmUsageLedger usageLedger;

    LlmPromptRequestHandler(
            LlmProtocolAdapter adapter,
            LlmPromptFactory promptFactory,
            LlmUsageLedger usageLedger
    ) {
        this.adapter = adapter;
        this.promptFactory = promptFactory;
        this.usageLedger = usageLedger;
    }

    void handle(TianshuEnvelope envelope, ProtocolContext context, boolean managed) {
        if (envelope == null || !(envelope.payload() instanceof LLMPromptRequestPayload payload)) {
            complete(context, envelope);
            return;
        }
        LlmStreamState stream = payload.stream() ? new LlmStreamState(payload.requestId(),
                chunk -> adapter.publishLLMPromptStreamChunk(envelope, chunk)) : null;
        UsageRecording usage = new UsageRecording(envelope);
        // An inbound CANCEL envelope changes the envelope status but does not interrupt the worker.
        // The transport cancels its future on interrupt, which closes the response body; registering
        // that bridge here is what turns the protocol's cancellation into a stopped provider stream.
        LlmCancelInterrupt cancelInterrupt = new LlmCancelInterrupt();
        if (context != null) {
            Thread worker = Thread.currentThread();
            context.onCancel(envelope.envelopeId(), ignored -> cancelInterrupt.raise(worker));
        }
        LLMPromptResultPayload response = null;
        Throwable failure = null;
        try {
            // A request with no messages is malformed whatever the lane is doing, so it is refused as such before
            // anything asks whether a service exists. Checking the service first made the answer depend on load
            // order: the same request reported LLM_SERVICE_NOT_READY until the lane came up.
            if (payload.messages().isEmpty()) {
                throw new LlmRequestRejectedException("LLM_EMPTY_MESSAGES", "LLM_EMPTY_MESSAGES");
            }
            LLMService service = adapter.currentLlmService();
            if (service == null) {
                throw new LlmRequestRejectedException("LLM_SERVICE_NOT_READY", "LLM service is not initialized");
            }
            if (managed && (payload.sessionId() == null || payload.sessionId().isBlank())) {
                throw new LlmRequestRejectedException("LLM_SESSION_ID_REQUIRED", "LLM_SESSION_ID_REQUIRED");
            }
            if (managed && !payload.tools().isEmpty()) {
                throw new LlmRequestRejectedException("LLM_SESSION_TOOLS_ON_CREATE", "LLM_SESSION_TOOLS_ON_CREATE");
            }
            if (managed && payload.messages().stream().anyMatch(message ->
                    !message.role().equals("user") && !message.role().equals("tool"))) {
                throw new LlmRequestRejectedException("LLM_SESSION_INPUT_ROLE", "LLM_SESSION_INPUT_ROLE");
            }
            if (!managed && payload.sessionId() != null) {
                throw new LlmRequestRejectedException("LLM_ADVANCED_SESSION_ID", "LLM_ADVANCED_SESSION_ID");
            }
            try (LlmSessions.Turn turn = !managed ? null
                    : service.sessions().begin(envelope.header().sourceId(), payload.sessionId(), payload.messages())) {
                boolean capture = payload.captureThinkingContent() || (turn != null && service.supportsThinkingHistory());
                var messages = turn == null ? payload.messages() : turn.messages();
                LlmPrompt prompt = promptFactory.create(payload, messages, turn == null ? payload.tools() : turn.tools(), capture);
                response = generate(service, prompt, payload, stream, usage);
                if (!cancelInterrupt.finish()) {
                    throw new CancellationException("LLM_REQUEST_CANCELLED");
                }
                if (turn != null && "COMPLETED".equals(response.status())) {
                    turn.commit(response.assistantMessage(), service.measuredPrompt(response.usage()));
                }
            }
        } catch (Exception exception) {
            failure = unwrapCompletion(exception);
            // The provider may already have answered and billed before a local commit failed.
            String text = "";
            String thinking = "";
            var billed = LLMPromptResultPayload.TokenUsagePayload.empty();
            if (response != null) {
                text = response.text();
                thinking = response.thinkingContent();
                billed = response.usage();
            } else if (stream != null) {
                var partial = stream.terminal("", "");
                text = partial.visibleText();
                thinking = partial.thinkingContent();
            }
            if (isCancellation(failure)) {
                response = LLMPromptResultPayload.cancelled(payload.requestId(),
                        text, thinking, billed);
            } else {
                String code = failure instanceof LlmRequestRejectedException rejected ? rejected.code() : inferenceCode(failure);
                response = LLMPromptResultPayload.failed(payload.requestId(), code, failureMessage(failure),
                        text, thinking, billed);
            }
        } finally {
            cancelInterrupt.clearIfRaised();
        }

        if (!payload.captureThinkingContent() && !response.thinkingContent().isEmpty()) {
            response = new LLMPromptResultPayload(response.requestId(), response.status(), response.text(), "",
                    response.errorCode(), response.errorMessage(), response.usage(), response.toolCalls(), response.truncated(), response.continuation());
        }
        if (stream != null) {
            adapter.publishLLMPromptStreamEnd(envelope, stream.nextIndex(), response.status(), response.usage(),
                    response.errorMessage());
        }
        adapter.respondLLMPromptResult(envelope, response);
        switch (response.status()) {
            case "FAILED" -> fail(context, envelope, response.errorCode(), response.errorMessage(), failure);
            case "CANCELLED" -> cancel(context, envelope, cancellationReasonCode(failure), failureMessage(failure));
            default -> complete(context, envelope);
        }
    }

    private LLMPromptResultPayload generate(LLMService service, LlmPrompt prompt, LLMPromptRequestPayload payload,
                                            LlmStreamState stream, UsageRecording usage) {
        if (stream == null) {
            LLMService.LLMResult result = service.chat(prompt, usage.cacheSink());
            usage.record(result.usage());
            return LLMPromptResultPayload.completed(payload.requestId(), result.text(), result.thinkingContent(),
                    result.usage(), result.toolCalls(), result.truncated()).withContinuation(result.continuation());
        }
        var result = service.chatStream(prompt, stream::onVisible,
                payload.captureThinkingContent() ? stream::onThinking : null, usage.cacheSink());
        var finish = result.finish();
        usage.record(finish.usage());
        var terminal = stream.terminal(result.text(), finish.thinkingContent());
        return terminalResult(payload.requestId(), terminal, finish, result.toolCalls(), result.truncated()).withContinuation(result.continuation());
    }

    private static void complete(ProtocolContext context, TianshuEnvelope envelope) {
        if (context != null && envelope != null) {
            context.complete(envelope.envelopeId());
        }
    }

    private static void fail(
            ProtocolContext context,
            TianshuEnvelope envelope,
            String code,
            String message,
            Throwable throwable
    ) {
        if (context != null && envelope != null) {
            context.fail(envelope.envelopeId(), code, message, throwable);
        }
    }

    private static void cancel(ProtocolContext context, TianshuEnvelope envelope, String code, String message) {
        if (context != null && envelope != null) {
            context.cancel(envelope.envelopeId(), code, message);
        }
    }

    private static Throwable unwrapCompletion(Throwable throwable) {
        Throwable current = throwable;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /**
     * Cancellation is decided by type, never by wording.
     *
     * <p>The transport reports a cancelled exchange as {@link CancellationException} and an
     * interrupted caller as {@link InterruptedException}; both are preserved up to here by
     * {@code LLMService}. Sniffing the message for "cancel" made a provider whose error text merely
     * contained the word look like a cancellation.</p>
     */
    private static boolean isCancellation(Throwable throwable) {
        Throwable current = unwrapCompletion(throwable);
        return current instanceof CancellationException || current instanceof InterruptedException;
    }

    private static String cancellationReasonCode(Throwable throwable) {
        Throwable current = unwrapCompletion(throwable);
        String message = current == null ? "" : String.valueOf(current.getMessage()).toLowerCase();
        if (current instanceof InterruptedException || message.contains("interrupt")) {
            return "LLM_REQUEST_INTERRUPTED";
        }
        return "LLM_REQUEST_CANCELLED";
    }

    private static String inferenceCode(Throwable failure) {
        return failure instanceof LlmReasoningTierRejectedException
                ? LlmReasoningTierRejectedException.CODE : "LLM_INFERENCE_FAILED";
    }

    private static String failureMessage(Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        Throwable current = unwrapCompletion(throwable);
        String message = current == null ? null : current.getMessage();
        return message == null || message.isBlank() ? "LLM request failed" : message;
    }

    private static LLMPromptResultPayload terminalResult(
            String requestId,
            LlmStreamState.TerminalSnapshot terminal,
            LLMService.LLMStreamFinish finish,
            java.util.List<LLMToolCallPayload> toolCalls,
            boolean truncated
    ) {
        String type = finish == null || finish.type() == null ? "COMPLETED" : finish.type().trim().toUpperCase();
        LLMPromptResultPayload.TokenUsagePayload usage = finish == null
                ? LLMPromptResultPayload.TokenUsagePayload.empty()
                : finish.usage();
        if ("CANCELLED".equals(type)) {
            return LLMPromptResultPayload.cancelled(
                    requestId, terminal.visibleText(), terminal.thinkingContent(), usage
            );
        }
        if ("FAILED".equals(type)) {
            return LLMPromptResultPayload.failed(
                    requestId,
                    inferenceCode(finish.error()),
                    failureMessage(finish.error()),
                    terminal.visibleText(),
                    terminal.thinkingContent(),
                    usage
            );
        }
        return LLMPromptResultPayload.completed(
                requestId, terminal.visibleText(), terminal.thinkingContent(), usage, toolCalls, truncated
        );
    }

    /**
     * Accounts for exactly one finished request.
     *
     * <p>Attribution is the envelope's {@code sourceId}: every request names the module that issued
     * it, so per-module figures need no separate instrumentation layer. The provider reports the
     * prompt-cache split only inside the inference client, so this instance is handed out as a sink
     * before the call and read back afterwards; a request that finishes through two callbacks is
     * still recorded once.</p>
     */
    private final class UsageRecording {
        private final String sourceId;
        private final AtomicReference<LlmPromptCacheUsage> cacheUsage =
                new AtomicReference<>(LlmPromptCacheUsage.unknown());
        private final AtomicBoolean recorded = new AtomicBoolean();

        UsageRecording(TianshuEnvelope envelope) {
            this.sourceId = envelope == null || envelope.header() == null
                    ? ""
                    : clean(envelope.header().sourceId());
        }

        Consumer<LlmPromptCacheUsage> cacheSink() {
            return cacheUsage::set;
        }

        void record(LLMPromptResultPayload.TokenUsagePayload usage) {
            if (usage == null || !recorded.compareAndSet(false, true)) {
                return;
            }
            LlmPromptCacheUsage reported = cacheUsage.get();
            boolean known = reported != null && reported.known();
            long input = usage.promptTokens();
            long cacheHit = known ? reported.cacheHitTokens() : 0L;
            long cacheMiss = known ? reported.cacheMissTokens() : 0L;
            usageLedger.record(sourceId, input, cacheHit, cacheMiss, usage.outputTokens(), known);
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
