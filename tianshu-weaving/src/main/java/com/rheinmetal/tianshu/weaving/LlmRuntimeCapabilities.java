package com.rheinmetal.tianshu.weaving;

import com.rheinmetal.tianshu.core.runtime.RuntimeCapability;

public final class LlmRuntimeCapabilities {
    public static final RuntimeCapability LLM_SESSION = RuntimeCapability.of("capability.llm.session");
    public static final RuntimeCapability LLM_REQUEST = RuntimeCapability.of("capability.llm.request");
    public static final RuntimeCapability LLM_REQUEST_ADVANCED = RuntimeCapability.of("capability.llm.request_advanced");
    public static final RuntimeCapability LLM_CACHE_MANAGE = RuntimeCapability.of("capability.llm.cache_manage");
    public static final RuntimeCapability LLM_PRIMITIVE_QUERY = RuntimeCapability.of("capability.llm.primitive_query");

    private LlmRuntimeCapabilities() {
    }
}
