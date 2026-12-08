package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.lab.bridge.weaving.LabWeavingProbe;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.catalog.*;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Checks the caller-visible result independently of the fixture's upstream checks. */
final class WeavingProtocolAcceptance {
    static final Map<String, String> CASES = Map.of(
            "W-GEN-07", "upstream framing is independent of downstream delivery",
            "W-GEN-10", "model discovery follows pagination and reports malformed or rejected responses",
            "W-GEN-11", "reasoning tiers are discoverable and refusal is actionable",
            "W-GEN-12", "terminal reasons preserve truncation and failures",
            "W-ERR-02", "provider rejections keep their diagnostic code",
            "W-ERR-03", "an interrupted provider stream rolls back the session");
    private final LabWeavingProbe probe;
    private final String id;
    private final List<String> evidence = new ArrayList<>();

    private WeavingProtocolAcceptance(String id, LabWeavingProbe probe) {
        this.id = id;
        this.probe = probe;
    }

    static String verify(String id, LabWeavingProbe p) throws Exception {
        var run = new WeavingProtocolAcceptance(id, p);
        run.exercise(System.getProperty("tianshu.lab.acceptance.phase"));
        return String.join(", ", run.evidence);
    }

    private void exercise(String protocol) throws Exception {
        switch (id) {
            case "W-GEN-10" -> catalog(protocol);
            case "W-GEN-07" -> {
                for (boolean stream : List.of(false, true)) {
                    check("json", stream, null, null, null, null);
                    check("sse-json", stream, null, null, null, null);
                    check("plain", stream, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INCOMPLETE_RESPONSE");
                }
            }
            case "W-GEN-11" -> {
                var state = probe.status(30_000);
                if (state.reasoningTierCount() != 2 || !state.reasoningIncludesNoThinking()
                        || !state.reasoningLevels().equals(List.of("high")) || state.reasoningDefaultTier() != 1) {
                    throw new IllegalStateException("Expected off/high with high as default: " + state.reasoningLevels());
                }
                check("off", false, 0, null, null, null);
                check("high", true, 1, null, null, null);
                check("default", false, null, null, null, null);
                for (String label : List.of("400", "422", "business")) {
                    check(label, false, 1, null, "LLM_REASONING_TIER_UNSUPPORTED", null);
                }
                check("ordinary", false, 1, null, "LLM_INFERENCE_FAILED", "ordinary");
            }
            case "W-GEN-12" -> {
                for (boolean stream : List.of(false, true)) {
                    var result = check("limit", stream, null, null, null, null);
                    if (!result.truncated()) throw new IllegalStateException("Missing truncation");
                    if (protocol.equals("responses")) {
                        check("other-incomplete", stream, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INCOMPLETE_RESPONSE");
                    }
                }
            }
            case "W-ERR-02" -> {
                for (String kind : switch (protocol) {
                    case "gemini" -> List.of("block", "safety", "recitation");
                    case "responses" -> List.of("failed", "error-event", "business");
                    default -> List.of("business");
                }) {
                    String detail = switch (kind) {
                        case "block", "safety" -> "SAFETY";
                        case "recitation" -> "RECITATION";
                        default -> "fixture_error";
                    };
                    check(kind, !kind.equals("business"), null, null, "LLM_INFERENCE_FAILED", detail);
                }
            }
            case "W-ERR-03" -> {
                var session = probe.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null), 30_000).sessionId();
                try {
                    var read = new LLMSessionPayload(LLMSessionPayload.Action.READ, session, null);
                    var before = probe.session(read, 30_000).messages();
                    check("cut", true, null, session, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INCOMPLETE_RESPONSE");
                    if (!before.equals(probe.session(read, 30_000).messages())) throw new IllegalStateException("Failed turn was committed");
                    check("retry", false, null, session, null, null);
                } finally {
                    probe.session(new LLMSessionPayload(LLMSessionPayload.Action.DELETE, session, null), 30_000);
                }
                if (protocol.equals("chat")) {
                    check("corrupt-frame", true, null, null, null, null);
                    check("missing-message", false, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INVALID_RESPONSE");
                } else if (protocol.equals("responses")) {
                    check("missing-output", false, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INVALID_RESPONSE output");
                    check("missing-response", true, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INVALID_RESPONSE response");
                } else check("no-candidates", true, null, null, "LLM_INFERENCE_FAILED", "REMOTE_LLM_INCOMPLETE_RESPONSE");
            }
            default -> throw new IllegalArgumentException(id);
        }
    }

    private void catalog(String protocol) throws Exception {
        String base = System.getenv("TIANSHU_LAB_MATRIX_URL");
        if (base == null || !base.matches("http://127\\.0\\.0\\.1:[0-9]+/v1")) {
            throw new IllegalStateException("Set TIANSHU_LAB_MATRIX_URL to the loopback fixture");
        }
        var service = probe.moduleService().orElseThrow();
        String active = probe.status(30_000).modelId();
        var style = switch (protocol) {
            case "gemini" -> LlmWireCompat.ApiStyle.GEMINI;
            case "responses" -> LlmWireCompat.ApiStyle.RESPONSES;
            default -> LlmWireCompat.ApiStyle.CHAT_COMPLETIONS;
        };
        var scenarios = new ArrayList<>(List.of("normal", "empty", "denied", "broken", "custom-header"));
        if (style == LlmWireCompat.ApiStyle.GEMINI) scenarios.add("cycle");
        for (String scenario : scenarios) {
            var result = new java.util.concurrent.CompletableFuture<LlmModelCatalogResult>();
            var count = new java.util.concurrent.atomic.AtomicInteger();
            java.util.function.Consumer<LlmModelCatalogResult> callback = reply -> { count.incrementAndGet(); result.complete(reply); };
            var wire = new LlmWireCompat(true, LlmWireCompat.MaxTokensField.MAX_TOKENS, style,
                    scenario.equals("custom-header") ? "X-Lab-Key" : "");
            String url = base + "/catalog/" + scenario;
            if (protocol.equals("chat") && scenario.equals("normal")) {
                service.requestModelCatalog(url, "lab-only", LlmModelCatalogKeySource.TYPED, callback);
            } else service.requestModelCatalog(url, "lab-only", LlmModelCatalogKeySource.TYPED, wire, callback);
            var reply = result.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var expected = switch (scenario) {
                case "empty" -> LlmModelCatalogState.EMPTY;
                case "denied" -> LlmModelCatalogState.UNAUTHORIZED;
                case "broken", "cycle" -> LlmModelCatalogState.MALFORMED_RESPONSE;
                default -> LlmModelCatalogState.READY;
            };
            if (reply.state() != expected || count.get() != 1) throw new IllegalStateException(scenario + " " + reply.state());
            if (reply.success() && (!reply.modelIds().equals(List.of("one", "two"))
                    || (protocol.equals("gemini") && !reply.inputWindows().equals(Map.of("one", 32000, "two", 65536))))) {
                throw new IllegalStateException(scenario + " IDs/windows mismatch");
            }
            evidence.add(scenario + "=" + reply.state());
        }
        if (!active.equals(probe.status(30_000).modelId())) throw new IllegalStateException("Catalog fetch changed the active model");
    }

    private LLMPromptResultPayload check(String label, boolean stream, Integer tier, String session,
                                         String error, String detail) throws Exception {
        String marker = id + "/" + label;
        var req = new LLMPromptRequestPayload(marker + "/" + stream,
                List.of(LLMPromptRequestPayload.MessageItemPayload.user(marker)), List.of(), null, stream, true,
                256, tier, null, session);
        var call = session == null ? probe.advancedPrompt(req, 30_000) : probe.sessionPrompt(req, 30_000);
        var result = call.first(LLMPromptResultPayload.class);
        if (result == null || !call.allAnswerTheRequest() || !req.requestId().equals(result.requestId())
                || (stream && (call.terminalChunk() == null || !result.status().equals(call.terminalChunk().finishType())))) {
            throw new IllegalStateException(req.requestId() + " missing correlated termination");
        }
        if (error == null ? !result.isCompleted() || !result.text().equals("matrix-text")
                : !error.equals(result.errorCode()) || (detail != null && !result.errorMessage().contains(detail))) {
            throw new IllegalStateException(req.requestId() + " " + result.status() + " " + result.errorMessage());
        }
        if (error != null) {
            try {
                result.assistantMessage();
                throw new IllegalStateException("Failed turn exposed an assistant message");
            } catch (IllegalStateException ex) {
                if (!ex.getMessage().contains("LLM_INCOMPLETE_ASSISTANT_MESSAGE")) throw ex;
            }
        }
        evidence.add(req.requestId() + "=" + (error == null ? result.status() : error));
        return result;
    }
}
