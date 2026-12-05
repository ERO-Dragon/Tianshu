package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;

/** A null schema requests a JSON object. A named JSON schema requests provider-enforced structured output. */
public record LLMResponseFormat(String name, String schemaJson, boolean strict) implements ITianshuPayload {
    public LLMResponseFormat {
        if (schemaJson != null && (name == null || name.isBlank())) throw new IllegalArgumentException("LLM_INVALID_RESPONSE_FORMAT");
    }
}
