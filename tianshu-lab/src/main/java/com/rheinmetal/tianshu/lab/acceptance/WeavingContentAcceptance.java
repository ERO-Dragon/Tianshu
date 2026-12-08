package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.lab.bridge.weaving.LabWeavingProbe;
import com.rheinmetal.tianshu.weaving.contract.*;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload.MessageItemPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Drives public content and format contracts; the loopback peer independently checks wire JSON. */
final class WeavingContentAcceptance {
    static final Map<String, String> CASES = Map.of(
            "W-CNT-01", "mixed text and images keep their order",
            "W-CNT-02", "image data and URIs have distinct encodings",
            "W-CNT-03", "audio capabilities match the selected protocol",
            "W-CNT-04", "files preserve their source and filename",
            "W-CNT-05", "binary input is limited to user turns",
            "W-FMT-01", "JSON object output is requested on the wire",
            "W-FMT-02", "named schemas are validated before sending",
            "W-FMT-03", "tools and response schemas survive both request modes");
    private static final String DATA = "AQ==";
    private static final String URI = "https://example.invalid/fixture";
    private static final LLMResponseFormat SCHEMA = new LLMResponseFormat("answer", "{\"type\":\"object\"}", true);
    private final LabWeavingProbe probe;
    private final String id;
    private final List<String> evidence = new ArrayList<>();

    private WeavingContentAcceptance(String id, LabWeavingProbe probe) {
        this.id = id;
        this.probe = probe;
    }

    static String verify(String id, LabWeavingProbe p, String protocol) throws Exception {
        var run = new WeavingContentAcceptance(id, p);
        run.exercise(protocol);
        return String.join(", ", run.evidence);
    }

    private void exercise(String protocol) throws Exception {
        var image = new LLMContentPart(LLMContentPart.Kind.IMAGE, "", "image/png", DATA, "", "");
        var text = new LLMContentPart(LLMContentPart.Kind.TEXT, "alpha", "", "", "", "");
        switch (id) {
            case "W-CNT-01" -> {
                parts("ordered", "user", List.of(text, image, text), null);
                parts("plain", "user", List.of(), null);
            }
            case "W-CNT-02" -> {
                parts("inline", "user", List.of(image), null);
                media("uri", image.kind(), "image/png", "", URI, "", null);
                media("missing-mime", image.kind(), "", DATA, "", "", "LLM_INVALID_CONTENT_PART");
                media("two-sources", image.kind(), "image/png", DATA, URI, "", "LLM_INVALID_CONTENT_PART");
            }
            case "W-CNT-03" -> {
                var audio = LLMContentPart.Kind.AUDIO;
                String unsupported = "LLM_UNSUPPORTED_AUDIO_INPUT";
                String binaryError = protocol.equals("responses") ? unsupported : null;
                media("mp3", audio, "audio/mpeg", DATA, "", "", binaryError);
                media("wav", audio, "audio/wav", DATA, "", "", binaryError);
                media("uri", audio, "audio/wav", "", URI, "", protocol.equals("gemini") ? null : unsupported);
                media("ogg", audio, "audio/ogg", DATA, "", "", protocol.equals("chat") ? "LLM_UNSUPPORTED_AUDIO_FORMAT" : binaryError);
            }
            case "W-CNT-04" -> {
                var file = LLMContentPart.Kind.FILE;
                media("named", file, "application/pdf", DATA, "", "a.pdf", null);
                media("empty-name", file, "application/pdf", DATA, "", "", null);
                media("uri", file, "application/pdf", "", URI, "", protocol.equals("chat") ? "LLM_UNSUPPORTED_FILE_URI" : null);
            }
            case "W-CNT-05" -> {
                for (String role : List.of("assistant", "tool")) parts(role, role, List.of(image), "LLM_INVALID_CONTENT_ROLE");
            }
            case "W-FMT-01" -> format("object", new LLMResponseFormat(null, null, false), null);
            case "W-FMT-02" -> {
                format("named", SCHEMA, null);
                format("missing-name", new LLMResponseFormat("", "{}", true), "LLM_INVALID_RESPONSE_FORMAT");
                format("syntax", new LLMResponseFormat("answer", "{broken", true), "LLM_INVALID_RESPONSE_FORMAT");
                format("array", new LLMResponseFormat("answer", "[]", true), "LLM_INVALID_RESPONSE_FORMAT");
            }
            case "W-FMT-03" -> {
                var tools = List.of(LLMToolSpecPayload.noArguments("lookup", ""));
                var session = probe.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null, tools), 30_000).sessionId();
                try {
                    for (String mode : List.of("managed", "advanced", "refused")) {
                        boolean managed = mode.equals("managed");
                        send(mode, MessageItemPayload.user(id + "/" + mode), managed ? List.of() : tools, SCHEMA,
                                managed ? session : null, mode.equals("refused") ? "LLM_INFERENCE_FAILED" : null);
                    }
                } finally {
                    probe.session(new LLMSessionPayload(LLMSessionPayload.Action.DELETE, session, null), 30_000);
                }
            }
            default -> throw new IllegalArgumentException(id);
        }
    }

    private void media(String label, LLMContentPart.Kind kind, String mime, String data, String uri, String filename,
                       String error) throws Exception {
        parts(label, "user", List.of(new LLMContentPart(kind, "", mime, data, uri, filename)), error);
    }

    private void parts(String label, String role, List<LLMContentPart> parts, String error) throws Exception {
        send(label, new MessageItemPayload(role, id + "/" + label, "", List.of(), "", null, parts), List.of(), null, null, error);
    }

    private void format(String label, LLMResponseFormat format, String error) throws Exception {
        send(label, MessageItemPayload.user(id + "/" + label), List.of(), format, null, error);
    }

    private void send(String label, MessageItemPayload message, List<LLMToolSpecPayload> tools, LLMResponseFormat format,
                      String session, String expectedError) throws Exception {
        var request = new LLMPromptRequestPayload(id + "." + label, List.of(message), tools, null, false, false,
                256, null, null, session, format);
        var call = session == null ? probe.advancedPrompt(request, 30_000) : probe.sessionPrompt(request, 30_000);
        var result = call.first(LLMPromptResultPayload.class);
        if (result == null || !call.allAnswerTheRequest() || !request.requestId().equals(result.requestId())) {
            throw new IllegalStateException(label + ": missing correlated result");
        }
        if (expectedError == null ? !result.isCompleted() || !"{\"ok\":true}".equals(result.text())
                : !expectedError.equals(result.errorCode()) || (label.equals("refused") && !result.errorMessage().contains("schema_tools_conflict"))) {
            throw new IllegalStateException(label + ": " + result.status() + " " + result.errorCode());
        }
        evidence.add(request.requestId() + "=" + (expectedError == null ? "COMPLETED" : expectedError));
    }
}
