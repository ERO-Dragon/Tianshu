package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.runtime.LlmHttpTransport;
import com.rheinmetal.tianshu.weaving.runtime.LlmTokenEstimator;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningProfile;
import com.rheinmetal.tianshu.weaving.settings.LlmReasoningWire;
import com.rheinmetal.tianshu.weaving.settings.LlmBuiltinProviders;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import com.rheinmetal.tianshu.weaving.usage.LlmPromptCacheUsage;
import com.rheinmetal.tianshu.foundry.llm.LlmStreamFinish;
import com.rheinmetal.tianshu.foundry.llm.LlmTokenUsage;
import com.rheinmetal.tianshu.foundry.llm.StreamFinishType;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** HTTP generation transport. The configured protocol owns the request and reply format. */
public final class OpenAiCompatibleInferenceClient implements LlmInferenceClient {
    /** Timeout bounds: a shorter cap breaks long generations, a longer one can hang a session. */
    private static final Duration MIN_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAX_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);

    private static final String COMPLETIONS_PATH = "/chat/completions";
    private static final String STREAM_MEDIA_TYPE = "text/event-stream";
    private static final String REDACTED = "<redacted>";
    private static final int MAX_ERROR_RESPONSE_BYTES = 8192;
    private static final int MAX_ERROR_BODY_CHARS = 512;
    /** Bound on the provider's own error code; it is provider text, so it is bounded like the body. */
    private static final int MAX_ERROR_CODE_CHARS = 64;
    /** Below this prompt size the cache ratio is noise: the first turns of a session are all misses. */
    private static final int CACHE_RATIO_MIN_PROMPT_TOKENS = 1_024;
    /** A steady-state prompt should mostly hit the prefix cache; below this the prefix is drifting. */
    private static final double CACHE_RATIO_WARN_THRESHOLD = 0.3D;

    private final boolean thinkingHistory;
    private final String endpoint;
    private final String base;
    private final String origin;
    private final GenerationProtocol protocol;
    private final ChatFieldCompatibility chatFields = new ChatFieldCompatibility();
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final Consumer<String> diagnostics;
    private final HttpClient httpClient;
    private final Executor executor;
    private final ExecutorService ownedExecutor;
    /** Arms the deadline of one request; null when the caller has no scheduler to offer. */
    private final LlmTimeoutScheduler timeoutScheduler;
    private final LlmReasoningProfile reasoningProfile;
    /** Optional request fields this endpoint accepts; {@link LlmWireCompat#DEFAULT} is the OpenAI shape. */
    private final LlmWireCompat wireCompat;
    private final Set<RemoteStream> activeStreams = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    /** The endpoint ships no tokenizer, so prompt size is estimated and calibrated from usage. */
    private final LlmTokenEstimator tokenEstimator = new LlmTokenEstimator();

    public OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, LlmReasoningProfile.NONE);
    }

    /**
     * @param reasoningProfile the provider's ordered reasoning ladder; determined by the provider
     *                         profile, never guessed from the model id
     */
    public OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, null, null, null);
    }

    /**
     * @param timeoutScheduler arms the per-request deadline that aborts a body which stopped sending;
     *                         {@code null} leaves the request bounded only by the connection itself,
     *                         which is what tests and headless callers want
     */
    public OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile,
            LlmTimeoutScheduler timeoutScheduler
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, null, null, timeoutScheduler,
                LlmWireCompat.DEFAULT);
    }

    /**
     * @param wireCompat the two optional request fields this endpoint accepts; {@code null} means the
     *                   strict OpenAI shape
     */
    public OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile,
            LlmTimeoutScheduler timeoutScheduler,
            LlmWireCompat wireCompat
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, null, null, timeoutScheduler, wireCompat);
    }

    /** Transport seam: tests drive the real stream loop with a stub {@link HttpClient}, no socket. */
    OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            HttpClient httpClient,
            Executor executor
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, LlmReasoningProfile.NONE, httpClient, executor, null);
    }

    OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile,
            HttpClient httpClient,
            Executor executor
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, httpClient, executor, null);
    }

    OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile,
            HttpClient httpClient,
            Executor executor,
            LlmTimeoutScheduler timeoutScheduler
    ) {
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, httpClient, executor, timeoutScheduler,
                LlmWireCompat.DEFAULT);
    }

    OpenAiCompatibleInferenceClient(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Consumer<String> diagnostics,
            LlmReasoningProfile reasoningProfile,
            HttpClient httpClient,
            Executor executor,
            LlmTimeoutScheduler timeoutScheduler,
            LlmWireCompat wireCompat
    ) {
        this.wireCompat = wireCompat == null ? LlmWireCompat.DEFAULT : wireCompat;
        this.base = normalizeBase(baseUrl);
        this.model = requireText(model, "model");
        this.apiKey = requireHeaderSafe(apiKey == null ? "" : apiKey.trim());
        this.timeout = clampTimeout(timeout);
        this.diagnostics = diagnostics == null ? message -> { } : diagnostics;
        this.reasoningProfile = reasoningProfile == null ? LlmReasoningProfile.NONE : reasoningProfile;
        this.thinkingHistory = this.wireCompat.apiStyle() == ApiStyle.CHAT_COMPLETIONS &&
                (this.reasoningProfile.wire() == LlmReasoningWire.DEEPSEEK_THINKING || LlmBuiltinProviders.all().stream()
                .anyMatch(provider -> provider.reasoning().wire() == LlmReasoningWire.DEEPSEEK_THINKING
                        && normalizeEndpoint(base).equals(normalizeEndpoint(provider.baseUrl()))));
        this.protocol = switch (this.wireCompat.apiStyle()) {
            case CHAT_COMPLETIONS -> new ChatCompletionsGeneration(this.wireCompat, thinkingHistory);
            case RESPONSES -> new ResponsesGeneration();
            case GEMINI -> new GeminiGeneration();
        };
        this.endpoint = protocol.endpoint(base, this.model, false);
        this.origin = java.util.UUID.nameUUIDFromBytes((this.wireCompat.apiStyle() + "|" + endpoint + "|" + this.model)
                .getBytes(StandardCharsets.UTF_8)).toString();
        this.httpClient = httpClient != null ? httpClient : LlmHttpTransport.client();
        this.timeoutScheduler = timeoutScheduler;
        this.ownedExecutor = executor == null ? newOwnedExecutor() : null;
        this.executor = executor != null ? executor : ownedExecutor;
    }

    /** {@code baseUrl} plus the completions path, with trailing slashes collapsed. */
    public String endpoint() {
        return endpoint;
    }

    @Override
    public boolean supportsThinkingHistory() {
        return thinkingHistory;
    }

    /** Aborts in-flight requests and releases the client's own worker threads. */
    public void shutdown() {
        closed.set(true);
        for (RemoteStream stream : activeStreams) {
            stream.cancel();
        }
        activeStreams.clear();
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    @Override
    public LlmInferenceResult chat(LlmPrompt prompt, Consumer<LlmPromptCacheUsage> cacheSink) throws Exception {
        return await(startStream(false, prompt, null, null, null, cacheSink));
    }

    @Override
    public CompletableFuture<LlmInferenceResult> chatStream(
            LlmPrompt prompt,
            Consumer<String> onToken,
            Consumer<String> onThinking,
            Consumer<LlmStreamFinish> onFinish,
            Consumer<LlmPromptCacheUsage> cacheSink
    ) {
        return startStream(true, prompt, onToken, onThinking, onFinish, cacheSink);
    }

    @Override
    public int countChatPromptTokens(List<LlmChatMessage> messages, List<LLMToolSpecPayload> tools) {
        boolean offersTools = !tools.isEmpty();
        double extra = offersTools ? tokenEstimator.estimateText(ChatCompletionsGeneration.toolArray(tools).toString()) : 0;
        for (var message : messages) {
            extra += tokenEstimator.estimateText(message.toolCallId());
            if (!message.toolCalls().isEmpty()) {
                extra += tokenEstimator.estimateText(ChatCompletionsGeneration.toolCallArray(message.toolCalls()).toString());
            }
            if (ChatCompletionsGeneration.includesThinking(message, thinkingHistory, offersTools)) {
                extra += tokenEstimator.estimateText(message.thinkingContent());
            }
        }
        return tokenEstimator.estimate(messages, extra);
    }

    @Override
    public boolean isReady() {
        return !closed.get() && !apiKey.isEmpty() && !model.isEmpty();
    }

    @Override
    public String toString() {
        return "OpenAiCompatibleInferenceClient{endpoint=" + endpoint
                + ", model=" + model
                + ", timeoutSeconds=" + timeout.toSeconds() + "}";
    }

    // --- streaming -------------------------------------------------------------------------------

    private CompletableFuture<LlmInferenceResult> startStream(
            boolean streaming,
            LlmPrompt prompt,
            Consumer<String> onToken,
            Consumer<String> onThinking,
            Consumer<LlmStreamFinish> onFinish,
            Consumer<LlmPromptCacheUsage> cacheSink
    ) {
        CompletableFuture<LlmInferenceResult> future = new CompletableFuture<>();
        RemoteStream stream = new RemoteStream();
        activeStreams.add(stream);
        // Cancelling the returned future must abort the HTTP exchange instead of leaving a reader
        // thread blocked on a body nobody consumes any more.
        future.whenComplete((result, failure) -> {
            if (future.isCancelled() || failure instanceof CancellationException) {
                stream.cancel();
            }
        });
        Consumer<String> tokenSink = sink(onToken);
        Consumer<String> thinkingSink = sink(onThinking);
        // Armed before the exchange starts: the request timeout covers the wait for a response head, not a
        // body that stops mid-stream, so without this a stalled provider holds the reader and its socket.
        LlmTimeoutScheduler.Handle deadline = armDeadline(stream);
        try {
            executor.execute(() -> {
                try {
                    LlmInferenceResult result = streamChat(
                            streaming, prompt, tokenSink, thinkingSink, stream, cacheSink
                    );
                    notifyFinish(onFinish, result, null);
                    future.complete(result);
                } catch (CancellationException cancelled) {
                    notifyFinish(onFinish, null, cancelled);
                    future.completeExceptionally(cancelled);
                } catch (Throwable failure) {
                    Throwable reported = stream.timedOut()
                            ? streamStopped(stream)
                            : stream.cancelled()
                            ? new CancellationException("REMOTE_LLM_REQUEST_CANCELLED")
                            : failure;
                    report(reported);
                    notifyFinish(onFinish, null, reported);
                    future.completeExceptionally(reported);
                } finally {
                    disarm(deadline);
                }
            });
        } catch (RuntimeException rejected) {
            disarm(deadline);
            activeStreams.remove(stream);
            future.completeExceptionally(rejected);
        }
        return future;
    }

    /**
     * Arms the request deadline, or returns {@code null} when no scheduler is wired.
     *
     * <p>A scheduler that refuses the timer is reported and then ignored: the request is still bounded by
     * the connection, and failing it here would turn a missing watchdog into a missing answer.</p>
     */
    private LlmTimeoutScheduler.Handle armDeadline(RemoteStream stream) {
        if (timeoutScheduler == null) {
            return null;
        }
        try {
            return timeoutScheduler.schedule(timeout, stream::timeout);
        } catch (RuntimeException unavailable) {
            report(new IllegalStateException("REMOTE_LLM_DEADLINE_UNAVAILABLE " + describe(unavailable), unavailable));
            return null;
        }
    }

    private static void disarm(LlmTimeoutScheduler.Handle handle) {
        if (handle != null) {
            handle.cancel();
        }
    }

    private LlmInferenceResult streamChat(
            boolean streaming,
            LlmPrompt prompt,
            Consumer<String> onToken,
            Consumer<String> onThinking,
            RemoteStream stream,
            Consumer<LlmPromptCacheUsage> cacheSink
    ) throws Exception {
        if (closed.get()) {
            throw new IllegalStateException("REMOTE_LLM_CLIENT_CLOSED");
        }
        try {
            for (var message : prompt.messages()) {
                if (message.continuation() != null && (!"assistant".equals(message.role()) || !origin.equals(message.continuation().origin()))) {
                    throw new LlmRequestRejectedException("LLM_CONTINUATION_MISMATCH", "LLM_CONTINUATION_MISMATCH");
                }
            }
            JsonObject encoded = protocol.request(model, prompt, reasoningProfile, streaming);
            HttpResponse<InputStream> response = send(encoded, streaming, stream, prompt);
            try (BufferedInputStream body = new BufferedInputStream(response.body())) {
                stream.attach(body);
                boolean jsonResponse = response.headers().firstValue("Content-Type").orElse("")
                        .split(";", 2)[0].trim().equalsIgnoreCase("application/json");
                boolean whole = jsonResponse && startsWithJsonObject(body);
                LlmInferenceResult result = readResponse(body, whole, prompt, onToken, onThinking, cacheSink, stream);
                if (stream.cancelled()) throw streamStopped(stream);
                calibrateUsage(prompt, result);
                return result;
            } catch (IOException failure) {
                if (stream.timedOut() || stream.cancelled()) {
                    throw streamStopped(stream);
                }
                throw new IllegalStateException("REMOTE_LLM_STREAM_FAILED " + describe(failure), failure);
            }
        } finally {
            stream.detach();
            activeStreams.remove(stream);
        }
    }

    private HttpResponse<InputStream> send(JsonObject payload, boolean streaming, RemoteStream stream, LlmPrompt prompt)
            throws IOException {
        boolean chat = wireCompat.apiStyle() == ApiStyle.CHAT_COMPLETIONS;
        var attempted = new java.util.HashSet<String>();
        if (chat) chatFields.apply(payload);
        while (!stream.cancelled()) {
            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(buildRequest(payload.toString(), streaming), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("REMOTE_LLM_REQUEST_INTERRUPTED");
            } catch (IOException failure) {
                if (stream.cancelled()) throw streamStopped(stream);
                throw new IllegalStateException("REMOTE_LLM_TRANSPORT_FAILED " + describe(failure), failure);
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) return response;
            try (var body = response.body()) {
                stream.attach(body);
                String error = new String(body.readNBytes(MAX_ERROR_RESPONSE_BYTES), StandardCharsets.UTF_8);
                if (!chat || !chatFields.adapt(status, error, payload, attempted)) throw providerFailure(status, error, prompt);
            } finally {
                stream.detach();
            }
        }
        throw streamStopped(stream);
    }

    private LlmInferenceResult readResponse(InputStream body, boolean whole, LlmPrompt prompt,
            Consumer<String> onToken, Consumer<String> onThinking, Consumer<LlmPromptCacheUsage> cacheSink, RemoteStream stream) throws IOException {
        var reply = protocol.newReply(origin, prompt.captureThinkingContent(), onToken, onThinking);
        if (whole) {
            protocol.decode(wholeResponse(body, prompt), false, reply);
        } else {
            var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
            long deadline = System.nanoTime() + timeout.toNanos();
            String line;
            while ((line = reader.readLine()) != null) {
                if (stream.cancelled()) throw streamStopped(stream);
                if (System.nanoTime() >= deadline) throw new IllegalStateException("REMOTE_LLM_STREAM_TIMEOUT");
                String data = line.strip();
                if (!data.startsWith("data:")) continue;
                data = data.substring(5).strip();
                if ("[DONE]".equals(data)) {
                    protocol.doneMarker(reply);
                    break;
                }
                if (data.isEmpty()) continue;
                var frame = OpenAiChatStreamParser.parseObject(data);
                if (frame == null) {
                    if (wireCompat.apiStyle() == ApiStyle.CHAT_COMPLETIONS) continue;
                    throw new IllegalStateException("REMOTE_LLM_INVALID_RESPONSE");
                }
                if (frame.has("error") && !frame.get("error").isJsonNull()) throw providerFailure(200, data, prompt);
                protocol.decode(frame, true, reply);
                if (protocol.terminalEvent(reply)) break;
            }
        }
        var result = reply.finish();
        int miss = reply.miss;
        if (miss < 0 && reply.input != null && reply.hit >= 0 && reply.hit <= reply.input) miss = reply.input - reply.hit;
        reportCacheHitRatio(result.usage().promptTokens(), reply.hit, miss);
        reportPromptCacheUsage(cacheSink, reply.hit, miss);
        return result;
    }

    private JsonObject wholeResponse(InputStream body, LlmPrompt prompt) throws IOException {
        var json = JsonParser.parseReader(new InputStreamReader(body, StandardCharsets.UTF_8)).getAsJsonObject();
        if (json.has("error") && !json.get("error").isJsonNull()) throw providerFailure(200, json.toString(), prompt);
        return json;
    }

    static String buildChatRequestBody(
            String model,
            LlmPrompt prompt,
            LlmReasoningProfile reasoningProfile
    ) {
        return buildChatRequestBody(model, prompt, reasoningProfile, LlmWireCompat.DEFAULT);
    }

    static String buildChatRequestBody(
            String model,
            LlmPrompt prompt,
            LlmReasoningProfile reasoningProfile,
            LlmWireCompat wireCompat
    ) {
        return new ChatCompletionsGeneration(wireCompat == null ? LlmWireCompat.DEFAULT : wireCompat,
                reasoningProfile != null && reasoningProfile.wire() == LlmReasoningWire.DEEPSEEK_THINKING)
                .request(model, prompt, reasoningProfile, true).toString();
    }

    private HttpRequest buildRequest(String body, boolean streaming) {
        String target = protocol.endpoint(base, model, streaming);
        var builder = HttpRequest.newBuilder(URI.create(target))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", streaming ? STREAM_MEDIA_TYPE : "application/json");
        wireCompat.authenticate(builder, apiKey);
        return builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }

    // --- lifecycle helpers ------------------------------------------------------------------------

    private static ExecutorService newOwnedExecutor() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "tianshu-llm-remote");
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newCachedThreadPool(factory);
    }

    private static Duration clampTimeout(Duration timeout) {
        Duration effective = timeout == null || timeout.isZero() || timeout.isNegative() ? DEFAULT_TIMEOUT : timeout;
        if (effective.compareTo(MIN_TIMEOUT) < 0) {
            return MIN_TIMEOUT;
        }
        return effective.compareTo(MAX_TIMEOUT) > 0 ? MAX_TIMEOUT : effective;
    }

    private static String normalizeBase(String baseUrl) {
        String normalized = baseUrl == null ? "" : baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            throw new IllegalArgumentException("REMOTE_LLM_BASE_URL_MUST_BE_HTTP: " + normalized);
        }
        return normalized;
    }

    private static String normalizeEndpoint(String baseUrl) {
        String normalized = normalizeBase(baseUrl);
        return normalized.endsWith(COMPLETIONS_PATH) ? normalized : normalized + COMPLETIONS_PATH;
    }

    private static String requireText(String value, String field) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("REMOTE_LLM_MISSING_" + field.toUpperCase(Locale.ROOT));
        }
        return trimmed;
    }

    /**
     * The JDK rejects a header value with control or non-ASCII characters, and its exception quotes
     * the value it rejected. Validating here keeps the credential out of that message.
     */
    private static String requireHeaderSafe(String apiKey) {
        for (int index = 0; index < apiKey.length(); index++) {
            char character = apiKey.charAt(index);
            if (character < 0x20 || character > 0x7E) {
                throw new IllegalArgumentException("REMOTE_LLM_API_KEY_CONTAINS_INVALID_CHARACTERS");
            }
        }
        return apiKey;
    }

    private static Consumer<String> sink(Consumer<String> consumer) {
        if (consumer == null) {
            return null;
        }
        return token -> {
            if (token != null && !token.isEmpty()) {
                consumer.accept(token);
            }
        };
    }

    // --- provider reporting ---------------------------------------------------------------------

    /**
     * Surfaces prefix-cache health. The provider reports how much of the prompt it served from its
     * cache; a low ratio on a non-trivial prompt means our prefix stopped being byte-stable, which is
     * the single most expensive regression this prompt layout can suffer.
     */
    private void reportCacheHitRatio(int promptTokens, int cacheHitTokens, int cacheMissTokens) {
        if (cacheHitTokens < 0 || cacheMissTokens < 0 || promptTokens < CACHE_RATIO_MIN_PROMPT_TOKENS) {
            return;
        }
        int total = cacheHitTokens + cacheMissTokens;
        if (total <= 0) {
            return;
        }
        double ratio = (double) cacheHitTokens / (double) total;
        if (ratio >= CACHE_RATIO_WARN_THRESHOLD) {
            return;
        }
        diagnostics.accept("[LLM] Prefix cache hit ratio is low: ratio=" + String.format(Locale.ROOT, "%.2f", ratio)
                + " hit=" + cacheHitTokens + " miss=" + cacheMissTokens + " prompt=" + promptTokens
                + " — the prompt prefix is drifting, so the cache never warms up.");
    }

    /**
     * Hands the provider's prompt-cache split to the caller's accounting hook. This is the only place
     * the split exists: the token counters travel with the result, but the hit/miss breakdown does
     * not, so an observer has to be offered it here or it is lost.
     */
    private static void reportPromptCacheUsage(
            Consumer<LlmPromptCacheUsage> cacheSink,
            int cacheHitTokens,
            int cacheMissTokens
    ) {
        if (cacheSink == null || cacheHitTokens < 0 || cacheMissTokens < 0) {
            return;
        }
        try {
            cacheSink.accept(new LlmPromptCacheUsage(cacheHitTokens, cacheMissTokens));
        } catch (RuntimeException ignored) {
            // Accounting is strictly an observer of a request that already finished successfully.
        }
    }

    /**
     * Feeds the provider's reported prompt size back into the estimator. The endpoint ships no
     * tokenizer, so this is the only way the estimate converges on the real number.
     */
    private void calibrateUsage(LlmPrompt prompt, LlmInferenceResult result) {
        if (result == null || result.usage() == null || prompt == null) {
            return;
        }
        int actual = result.usage().promptTokens();
        if (actual <= 0) {
            return;
        }
        tokenEstimator.calibrate(countChatPromptTokens(prompt.messages(), prompt.tools()), actual);
    }

    private void report(Throwable failure) {
        if (failure instanceof CancellationException) {
            return;
        }
        diagnostics.accept(scrub("REMOTE_LLM_REQUEST_FAILED " + describe(failure)));
    }

    /** Strips the credential from any text that leaves this client. */
    private String scrub(String message) {
        if (message == null) {
            return "";
        }
        return apiKey.isEmpty() ? message : message.replace(apiKey, REDACTED);
    }

    private static String describe(Throwable failure) {
        String message = failure == null ? "" : failure.getMessage();
        String type = failure == null ? "failure" : failure.getClass().getSimpleName();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }

    private String errorDetail(String errorBody) {
        if (errorBody == null || errorBody.isBlank()) {
            return "";
        }
        String scrubbed = scrub(errorBody.trim());
        String code = errorCode(scrubbed);
        String bounded = scrubbed.length() > MAX_ERROR_BODY_CHARS
                ? scrubbed.substring(0, MAX_ERROR_BODY_CHARS) + "..."
                : scrubbed;
        return (code.isEmpty() ? "" : " code=" + code) + " body=" + bounded;
    }

    /**
     * The provider's own error code, when its body carries one.
     *
     * <p>Gateways disagree on where it lives: the OpenAI shape puts it at {@code error.code}, several
     * Chinese gateways put a bare {@code code} at the top level, and some only state a {@code type}.
     * The first one present wins; a body that is not JSON at all simply has no code. The value is
     * provider text, so it is scrubbed and bounded exactly like the body it came from.</p>
     *
     * @return empty when the body said nothing structured
     */
    private String errorCode(String body) {
        String code;
        try {
            JsonElement root = JsonParser.parseString(body);
            if (root == null || !root.isJsonObject()) {
                return "";
            }
            JsonObject object = root.getAsJsonObject();
            code = primitiveText(object.get("code"));
            if (code.isEmpty()) {
                JsonElement error = object.get("error");
                if (error != null && error.isJsonObject()) {
                    JsonObject errorObject = error.getAsJsonObject();
                    code = primitiveText(errorObject.get("code"));
                    if (code.isEmpty()) {
                        code = primitiveText(errorObject.get("type"));
                    }
                }
            }
        } catch (RuntimeException unreadable) {
            return "";
        }
        String scrubbed = scrub(code);
        return scrubbed.length() > MAX_ERROR_CODE_CHARS
                ? scrubbed.substring(0, MAX_ERROR_CODE_CHARS) + "..."
                : scrubbed;
    }

    private static String primitiveText(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return "";
        }
        String text = element.getAsString();
        return text == null ? "" : text.trim();
    }

    private static boolean startsWithJsonObject(BufferedInputStream body) throws IOException {
        // Some relays label valid SSE as JSON. Peek without consuming the first frame.
        body.mark(MAX_ERROR_RESPONSE_BYTES);
        int first = -1;
        for (int i = 0; i < MAX_ERROR_RESPONSE_BYTES; i++) {
            first = body.read();
            if (first == -1 || !Character.isWhitespace(first)) {
                break;
            }
        }
        body.reset();
        return first == '{';
    }

    private RuntimeException providerFailure(int status, String body, LlmPrompt prompt) {
        if ((status == 200 || status == 400 || status == 422) && reasoningProfile.hasControl()) {
            JsonObject sent = new JsonObject();
            switch (wireCompat.apiStyle()) {
                case CHAT_COMPLETIONS -> ChatCompletionsGeneration.applyReasoning(sent, reasoningProfile, prompt.reasoningTier());
                case RESPONSES -> sent.addProperty("reasoning.effort", GenerationProtocol.effort(prompt, reasoningProfile));
                case GEMINI -> {
                    String effort = GenerationProtocol.effort(prompt, reasoningProfile);
                    sent.addProperty("none".equals(effort) ? "thinkingBudget" : "thinkingLevel", effort);
                }
            }
            if (OpenAiReasoningRejection.matches(body, sent)) {
                String level = reasoningProfile.levelName(prompt.reasoningTier() == null
                        ? reasoningProfile.defaultTier() : prompt.reasoningTier());
                return new LlmReasoningTierRejectedException(scrub(model), level == null ? "off" : scrub(level));
            }
        }
        String failure = status == 200 ? "REMOTE_LLM_STREAM_FAILED" : "REMOTE_LLM_HTTP_STATUS status=" + status;
        return new IllegalStateException(failure + errorDetail(body));
    }

    private static void notifyFinish(Consumer<LlmStreamFinish> onFinish, LlmInferenceResult result, Throwable failure) {
        if (onFinish == null) {
            return;
        }
        LlmStreamFinish finish = failure == null
                ? new LlmStreamFinish(StreamFinishType.COMPLETED, result.usage(), null, result.thinkingContent())
                : new LlmStreamFinish(
                failure instanceof CancellationException ? StreamFinishType.CANCELLED : StreamFinishType.FAILED,
                new LlmTokenUsage(0, 0),
                failure);
        try {
            onFinish.accept(finish);
        } catch (RuntimeException ignored) {
            // A broken observer must not fail a generation that already streamed its tokens.
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            // Cancelling the future closes the response body, so the reader thread stops instead of
            // streaming an answer the caller already gave up on.
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException("REMOTE_LLM_REQUEST_INTERRUPTED");
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof CancellationException cancelled) {
                throw cancelled;
            }
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw failed;
        }
    }

    /** Handle of one in-flight request: cancelling it closes the response stream and aborts the exchange. */
    private static final class RemoteStream {
        private volatile boolean cancelled;
        /** Set when the request deadline fired, so the failure is reported as a timeout, not a cancel. */
        private volatile boolean timedOut;
        private volatile InputStream stream;

        void attach(InputStream body) {
            this.stream = body;
            if (cancelled) {
                close(body);
            }
        }

        void detach() {
            this.stream = null;
        }

        /** The request ran past its deadline: abort the exchange and remember why. */
        void timeout() {
            timedOut = true;
            cancel();
        }

        void cancel() {
            cancelled = true;
            close(stream);
        }

        boolean cancelled() {
            return cancelled;
        }

        boolean timedOut() {
            return timedOut;
        }

        private static void close(InputStream body) {
            if (body == null) {
                return;
            }
            try {
                body.close();
            } catch (IOException ignored) {
                // Closing an already aborted stream is expected; the reader observes the failure.
            }
        }
    }

    /**
     * The failure of an aborted stream: a timeout when the deadline fired, a cancellation otherwise.
     *
     * <p>The distinction matters to the caller: a timeout is a failed request, a cancellation is one the
     * caller gave up on, and they are reported under different protocol codes.</p>
     */
    private RuntimeException streamStopped(RemoteStream stream) {
        if (stream.timedOut()) {
            return new IllegalStateException(
                    "REMOTE_LLM_STREAM_TIMEOUT timeoutSeconds=" + timeout.toSeconds());
        }
        return new CancellationException("REMOTE_LLM_REQUEST_CANCELLED");
    }
}
