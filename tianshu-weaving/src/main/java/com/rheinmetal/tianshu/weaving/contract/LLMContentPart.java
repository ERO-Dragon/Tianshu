package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import java.util.Objects;

/** Ordered user input. Binary data is supplied as base64 or as an explicit provider-readable URI. */
public record LLMContentPart(Kind kind, String text, String mimeType, String data, String uri, String filename)
        implements ITianshuPayload {
    public enum Kind { TEXT, IMAGE, AUDIO, FILE }

    public LLMContentPart {
        text = Objects.requireNonNullElse(text, "");
        mimeType = Objects.requireNonNullElse(mimeType, "");
        data = Objects.requireNonNullElse(data, "");
        uri = Objects.requireNonNullElse(uri, "");
        filename = Objects.requireNonNullElse(filename, "");
    }

    public boolean valid() {
        return kind == Kind.TEXT || (kind != null && !mimeType.isBlank() && data.isEmpty() != uri.isEmpty());
    }
}
