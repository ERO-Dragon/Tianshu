package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import java.util.Objects;

/** Ordered user input. Binary data is supplied as base64 or as an explicit provider-readable URI. */
public record LLMContentPart(Kind kind, String text, String mimeType, String data, String uri, String filename)
        implements ITianshuPayload {
    public enum Kind { TEXT, IMAGE, AUDIO, FILE }

    public LLMContentPart {
        Objects.requireNonNull(kind, "kind");
        text = Objects.requireNonNullElse(text, "");
        mimeType = Objects.requireNonNullElse(mimeType, "");
        data = Objects.requireNonNullElse(data, "");
        uri = Objects.requireNonNullElse(uri, "");
        filename = Objects.requireNonNullElse(filename, "");
        if (kind != Kind.TEXT && (mimeType.isBlank() || data.isEmpty() == uri.isEmpty())) {
            throw new IllegalArgumentException("LLM_INVALID_CONTENT_PART");
        }
    }
}
