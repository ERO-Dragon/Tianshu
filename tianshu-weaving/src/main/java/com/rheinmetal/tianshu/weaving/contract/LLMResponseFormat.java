package com.rheinmetal.tianshu.weaving.contract;

import com.rheinmetal.tianshu.protocol.ITianshuPayload;

/** A null schema requests a JSON object. A named JSON schema requests provider-enforced structured output. */
public record LLMResponseFormat(String name, String schemaJson, boolean strict) implements ITianshuPayload {
    public boolean valid() {
        return schemaJson == null || (name != null && !name.isBlank());
    }
}
