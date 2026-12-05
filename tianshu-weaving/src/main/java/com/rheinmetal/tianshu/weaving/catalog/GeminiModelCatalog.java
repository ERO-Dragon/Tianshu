package com.rheinmetal.tianshu.weaving.catalog;

import com.google.gson.JsonParser;
import java.net.URI;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One asynchronous models.list operation with a fixed endpoint for every page. */
final class GeminiModelCatalog {
    private final HttpClient client;
    private final Duration timeout;
    private final String endpoint;
    private final String key;
    private final LlmWireCompat compat;
    private final Map<String,Integer> windows = new LinkedHashMap<>();
    private final Set<String> ids = new LinkedHashSet<>();
    private final Set<String> tokens = new HashSet<>();

    GeminiModelCatalog(HttpClient client, Duration timeout, String endpoint, String key, LlmWireCompat compat) {
        this.compat = compat;
        this.client = client;
        this.timeout = timeout;
        this.endpoint = endpoint;
        this.key = key;
    }

    CompletableFuture<LlmModelCatalogResult> fetch() {
        try {
            return page("", System.nanoTime() + timeout.toNanos());
        } catch (IllegalArgumentException invalidEndpoint) {
            return CompletableFuture.completedFuture(LlmModelCatalogResult.failure(LlmModelCatalogState.MISSING_ENDPOINT, ""));
        } catch (RuntimeException unavailable) {
            return CompletableFuture.failedFuture(unavailable);
        }
    }

    private CompletableFuture<LlmModelCatalogResult> page(String token, long deadline) {
        String uri = token.isEmpty() ? endpoint : endpoint + "?pageToken=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) return CompletableFuture.failedFuture(new HttpTimeoutException("models.list"));
        var request = HttpRequest.newBuilder(URI.create(uri)).GET().timeout(Duration.ofNanos(remaining));
        compat.authenticate(request, key);
        var exchange = client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        var received = exchange.copy().orTimeout(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        received.whenComplete((response, failure) -> {
            if (failure instanceof TimeoutException) exchange.cancel(true);
        });
        return received.thenCompose(response -> {
            int status = response.statusCode();
            if (status != 200) {
                var failure = status == 401 || status == 403 ? LlmModelCatalogState.UNAUTHORIZED : LlmModelCatalogState.HTTP_ERROR;
                return CompletableFuture.completedFuture(LlmModelCatalogResult.failure(failure, Integer.toString(status)));
            }
            try {
                var body = JsonParser.parseString(response.body()).getAsJsonObject();
                for (var element : body.getAsJsonArray("models")) {
                    var model = element.getAsJsonObject();
                    if (model.has("supportedGenerationMethods") && !model.getAsJsonArray("supportedGenerationMethods")
                            .contains(new com.google.gson.JsonPrimitive("generateContent"))) continue;
                    String id = model.get("name").getAsString();
                    if (!id.startsWith("models/") || id.length() == 7) throw new IllegalArgumentException();
                    id = id.substring(7);
                    ids.add(id);
                    if (model.has("inputTokenLimit") && model.get("inputTokenLimit").getAsInt() > 0) {
                        windows.put(id, model.get("inputTokenLimit").getAsInt());
                    }
                }
                if (body.has("nextPageToken")) {
                    String next = body.get("nextPageToken").getAsString();
                    if (!next.isEmpty()) {
                        if (!tokens.add(next)) throw new IllegalArgumentException();
                        return page(next, deadline);
                    }
                }
                return CompletableFuture.completedFuture(new LlmModelCatalogResult(ids.isEmpty() ? LlmModelCatalogState.EMPTY
                        : LlmModelCatalogState.READY, List.copyOf(ids), "", windows));
            } catch (RuntimeException malformed) {
                return CompletableFuture.completedFuture(LlmModelCatalogResult.failure(LlmModelCatalogState.MALFORMED_RESPONSE, ""));
            }
        });
    }
}
