package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;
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
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
    private final int responseLimit;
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
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, null, LlmWireCompat.DEFAULT);
    }

    /**
     * @param timeoutScheduler arms the per-request deadline that aborts a body which stopped sending;
     *                         standalone callers use a shared daemon scheduler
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
                LlmWireCompat.DEFAULT, WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES);
    }

    /**
     * @param wireCompat the protocol and request fields this endpoint accepts; {@code null} means the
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
        this(baseUrl, apiKey, model, timeout, diagnostics, reasoningProfile, null, null, timeoutScheduler, wireCompat,
                WeavingConfiguration.DEFAULT_RESPONSE_LIMIT_BYTES);
    }

    /** Returns null while the selected endpoint, credential or model is missing. */
    public static OpenAiCompatibleInferenceClient fromConfiguration(
            WeavingConfiguration config, Consumer<String> diagnostics, LlmTimeoutScheduler scheduler) {
        String baseUrl = config.getLlmRemoteBaseUrl();
        String apiKey = config.getLlmRemoteApiKey();
        String model = config.getLlmRemoteModel();
        if (baseUrl == null || baseUrl.isBlank() || apiKey == null || apiKey.isBlank()
                || model == null || model.isBlank()) return null;
        return new OpenAiCompatibleInferenceClient(baseUrl, apiKey, model,
                Duration.ofSeconds(Math.max(1, config.getLlmRequestTimeoutSeconds())),
                diagnostics, config.getLlmReasoningProfile(), null, null, scheduler, config.getLlmWireCompat(),
                config.responseLimitBytes());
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
            LlmWireCompat wireCompat, int responseLimit
    ) {
        if (responseLimit <= 0) throw new IllegalArgumentException("responseLimit");
        this.responseLimit = responseLimit;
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
        this.timeoutScheduler = timeoutScheduler == null ? StandaloneDeadline::schedule : timeoutScheduler;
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
            stream.stop(new CancellationException("REMOTE_LLM_REQUEST_CANCELLED"));
        }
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
        var stream = new RemoteStream(onFinish);
        activeStreams.add(stream);
        stream.future.whenComplete((result, failure) -> {
            if (stream.future.isCancelled()) stream.stop(new CancellationException("REMOTE_LLM_REQUEST_CANCELLED"));
        });
        try {
            if (closed.get()) throw new IllegalStateException("REMOTE_LLM_CLIENT_CLOSED");
            stream.armDeadline();
            executor.execute(() -> {
                if (stream.finished()) return;
                try {
                    var result = streamChat(streaming, prompt, sink(onToken), sink(onThinking), stream, cacheSink);
                    stream.finish(result, null);
                } catch (Throwable failure) {
                    stream.finish(null, failure);
                }
            });
        } catch (RuntimeException failure) {
            stream.finish(null, failure);
        }
        return stream.future;
    }

    private static final class StandaloneDeadline {
        private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1,
                daemonThreads("tianshu-llm-deadline"));

        static {
            TIMER.setRemoveOnCancelPolicy(true);
            TIMER.setKeepAliveTime(1, TimeUnit.MINUTES);
            TIMER.allowCoreThreadTimeOut(true);
        }

        static LlmTimeoutScheduler.Handle schedule(Duration delay, Runnable task) {
            var future = TIMER.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
            return () -> future.cancel(false);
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
        for (var message : prompt.messages()) {
            if (message.continuation() != null && (!"assistant".equals(message.role()) || !origin.equals(message.continuation().origin()))) {
                throw new LlmRequestRejectedException("LLM_CONTINUATION_MISMATCH");
            }
        }
        JsonObject encoded = protocol.request(model, prompt, reasoningProfile, streaming);
        HttpResponse<InputStream> response = send(encoded, streaming, stream, prompt);
        try (BufferedInputStream body = new BufferedInputStream(ByteWindowInputStream.response(response.body(), responseLimit))) {
            stream.attach(response.body());
            boolean jsonResponse = response.headers().firstValue("Content-Type").orElse("")
                    .split(";", 2)[0].trim().equalsIgnoreCase("application/json");
            boolean whole = jsonResponse && startsWithJsonObject(body);
            LlmInferenceResult result = readResponse(body, whole, prompt, onToken, onThinking, cacheSink, stream);
            calibrateUsage(prompt, result);
            return result;
        } catch (IOException failure) {
            throw new IllegalStateException("REMOTE_LLM_STREAM_FAILED " + describe(failure), failure);
        } finally {
            stream.detach();
        }
    }

    private HttpResponse<InputStream> send(JsonObject payload, boolean streaming, RemoteStream stream, LlmPrompt prompt)
            throws IOException {
        boolean chat = wireCompat.apiStyle() == ApiStyle.CHAT_COMPLETIONS;
        var attempted = new java.util.HashSet<String>();
        if (chat) chatFields.apply(payload);
        while (!stream.finished()) {
            HttpResponse<InputStream> response;
            try {
                var request = buildRequest(payload.toString(), streaming);
                stream.beginHeaderWait();
                try {
                    response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
                } finally {
                    stream.endHeaderWait();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("REMOTE_LLM_REQUEST_INTERRUPTED");
            } catch (IOException failure) {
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
        throw new CancellationException("REMOTE_LLM_REQUEST_CANCELLED");
    }

    private LlmInferenceResult readResponse(InputStream body, boolean whole, LlmPrompt prompt,
            Consumer<String> onToken, Consumer<String> onThinking, Consumer<LlmPromptCacheUsage> cacheSink, RemoteStream stream) throws IOException {
        var reply = protocol.newReply(origin, prompt.captureThinkingContent(), onToken, onThinking);
        if (whole) {
            decode(wholeResponse(body), false, reply, prompt);
        } else {
            var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (stream.finished()) throw new CancellationException("REMOTE_LLM_REQUEST_CANCELLED");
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
                decode(frame, true, reply, prompt);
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

    private void decode(JsonObject frame, boolean streaming, GenerationProtocol.Reply reply, LlmPrompt prompt) {
        var error = protocol.failure(frame);
        if (error != null) throw providerFailure(200, error.toString(), prompt);
        protocol.decode(frame, streaming, reply);
    }

    private static JsonObject wholeResponse(InputStream body) {
        try {
            var tree = JsonParser.parseReader(new InputStreamReader(body, StandardCharsets.UTF_8));
            if (!tree.isJsonObject()) throw new IllegalStateException("REMOTE_LLM_INVALID_RESPONSE");
            return tree.getAsJsonObject();
        } catch (com.google.gson.JsonParseException malformed) {
            throw new IllegalStateException("REMOTE_LLM_INVALID_RESPONSE", malformed);
        }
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
        return Executors.newCachedThreadPool(daemonThreads("tianshu-llm-remote"));
    }

    private static ThreadFactory daemonThreads(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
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
        diagnostic("[LLM] Prefix cache hit ratio is low: ratio=" + String.format(Locale.ROOT, "%.2f", ratio)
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
        diagnostic(scrub("REMOTE_LLM_REQUEST_FAILED " + describe(failure)));
    }

    private void diagnostic(String message) {
        try {
            diagnostics.accept(message);
        } catch (RuntimeException ignored) {
            // Diagnostics must not affect request completion.
        }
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

    /** Owns one exchange from submission through terminal delivery, including time spent queued. */
    private final class RemoteStream {
        final CompletableFuture<LlmInferenceResult> future = new CompletableFuture<>();
        private final Consumer<LlmStreamFinish> observer;
        private volatile boolean finished;
        private Thread waitingForHeaders;
        private InputStream body;
        private LlmTimeoutScheduler.Handle timer;

        RemoteStream(Consumer<LlmStreamFinish> observer) {
            this.observer = observer;
        }

        boolean finished() {
            return finished;
        }

        void armDeadline() {
            LlmTimeoutScheduler.Handle handle;
            try {
                handle = java.util.Objects.requireNonNull(timeoutScheduler.schedule(timeout, () ->
                        stop(new IllegalStateException("REMOTE_LLM_STREAM_TIMEOUT timeoutSeconds=" + timeout.toSeconds()))));
            } catch (RuntimeException failure) {
                throw new IllegalStateException("REMOTE_LLM_DEADLINE_UNAVAILABLE", failure);
            }
            synchronized (this) {
                if (!finished) {
                    timer = handle;
                    return;
                }
            }
            disarm(handle);
        }

        synchronized void beginHeaderWait() {
            if (finished) throw new CancellationException("REMOTE_LLM_REQUEST_CANCELLED");
            waitingForHeaders = Thread.currentThread();
        }

        synchronized void endHeaderWait() {
            waitingForHeaders = null;
        }

        void attach(InputStream input) throws IOException {
            synchronized (this) {
                if (!finished) {
                    body = input;
                    return;
                }
            }
            input.close();
            throw new CancellationException("REMOTE_LLM_REQUEST_CANCELLED");
        }

        synchronized void detach() {
            body = null;
        }

        void stop(Throwable failure) {
            finish(null, failure);
        }

        void finish(LlmInferenceResult result, Throwable failure) {
            InputStream closing;
            LlmTimeoutScheduler.Handle deadline;
            synchronized (this) {
                if (finished) return;
                finished = true;
                if (waitingForHeaders != null) waitingForHeaders.interrupt();
                closing = body;
                body = null;
                deadline = timer;
                timer = null;
            }
            activeStreams.remove(this);
            disarm(deadline);
            if (closing != null && failure != null) {
                try {
                    closing.close();
                } catch (IOException | RuntimeException error) {
                    report(error);
                }
            }
            if (failure != null) report(failure);
            notifyFinish(observer, result, failure);
            if (failure == null) future.complete(result);
            else future.completeExceptionally(failure);
        }

        private void disarm(LlmTimeoutScheduler.Handle handle) {
            if (handle == null) return;
            try {
                handle.cancel();
            } catch (RuntimeException error) {
                report(error);
            }
        }
    }
}
