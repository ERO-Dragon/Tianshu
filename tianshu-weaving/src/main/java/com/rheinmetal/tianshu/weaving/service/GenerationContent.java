package com.rheinmetal.tianshu.weaving.service;

import com.google.gson.*;
import com.rheinmetal.tianshu.weaving.contract.LLMContentPart;
import com.rheinmetal.tianshu.weaving.contract.LLMResponseFormat;
import com.rheinmetal.tianshu.weaving.settings.LlmWireCompat.ApiStyle;
import static com.rheinmetal.tianshu.weaving.service.GenerationProtocol.object;

final class GenerationContent {
    private GenerationContent() {}

    static JsonElement openAi(LlmChatMessage message, ApiStyle style) {
        if (message.parts().isEmpty()) return new JsonPrimitive(message.content());
        var parts = new JsonArray();
        if (!message.content().isEmpty()) parts.add(text(message.content(), style));
        for (var part : message.parts()) {
            if (part.kind() == LLMContentPart.Kind.TEXT) {
                parts.add(text(part.text(), style));
                continue;
            }
            String source = part.data().isEmpty() ? part.uri() : "data:" + part.mimeType() + ";base64," + part.data();
            boolean responses = style == ApiStyle.RESPONSES;
            var item = new JsonObject();
            switch (part.kind()) {
                case IMAGE -> {
                    item.addProperty("type", responses ? "input_image" : "image_url");
                    if (responses) item.addProperty("image_url", source);
                    else item.add("image_url", object("url", source));
                }
                case FILE -> {
                    var file = new JsonObject();
                    if (!part.data().isEmpty()) {
                        file.addProperty("file_data", source);
                        file.addProperty("filename", part.filename());
                    } else if (responses) file.addProperty("file_url", source);
                    else throw new LlmRequestRejectedException("LLM_UNSUPPORTED_FILE_URI");
                    if (responses) {
                        item = file;
                        item.addProperty("type", "input_file");
                    } else {
                        item.addProperty("type", "file");
                        item.add("file", file);
                    }
                }
                case AUDIO -> {
                    if (responses || part.data().isEmpty()) throw new LlmRequestRejectedException("LLM_UNSUPPORTED_AUDIO_INPUT");
                    String format = switch (part.mimeType()) {
                        case "audio/mpeg", "audio/mp3" -> "mp3";
                        case "audio/wav", "audio/x-wav" -> "wav";
                        default -> throw new LlmRequestRejectedException("LLM_UNSUPPORTED_AUDIO_FORMAT");
                    };
                    var audio = object("format", format);
                    audio.addProperty("data", part.data());
                    item.addProperty("type", "input_audio");
                    item.add("input_audio", audio);
                }
                default -> throw new LlmRequestRejectedException("LLM_INVALID_CONTENT_PART");
            }
            parts.add(item);
        }
        return parts;
    }

    static JsonObject gemini(LLMContentPart part) {
        if (part.kind() == LLMContentPart.Kind.TEXT) return object("text", part.text());
        var content = object("mimeType", part.mimeType());
        var result = new JsonObject();
        if (!part.data().isEmpty()) {
            content.addProperty("data", part.data());
            result.add("inlineData", content);
        } else {
            content.addProperty("fileUri", part.uri());
            result.add("fileData", content);
        }
        return result;
    }

    private static JsonObject text(String value, ApiStyle style) {
        var part = object("type", style == ApiStyle.RESPONSES ? "input_text" : "text");
        part.addProperty("text", value);
        return part;
    }

    static void format(JsonObject container, LLMResponseFormat format, ApiStyle style) {
        if (format == null) return;
        var schema = format.schemaJson() == null ? null : GenerationProtocol.requestObject(format.schemaJson(), "LLM_INVALID_RESPONSE_FORMAT");
        if (style == ApiStyle.GEMINI) {
            container.addProperty("responseMimeType", "application/json");
            if (schema != null) container.add("responseJsonSchema", schema);
            return;
        }
        var declaration = object("type", schema == null ? "json_object" : "json_schema");
        if (schema != null) {
            var details = style == ApiStyle.RESPONSES ? declaration : new JsonObject();
            details.addProperty("name", format.name());
            details.addProperty("strict", format.strict());
            details.add("schema", schema);
            if (details != declaration) declaration.add("json_schema", details);
        }
        if (style == ApiStyle.RESPONSES) {
            var text = new JsonObject();
            text.add("format", declaration);
            container.add("text", text);
        } else container.add("response_format", declaration);
    }
}
