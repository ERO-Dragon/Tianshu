package com.rheinmetal.tianshu.weaving.service;

import com.rheinmetal.tianshu.weaving.settings.WeavingConfiguration;

/** Model settings captured when the generation service is built. */
record LlmServiceMetadata(String embeddingModelName, int declaredContextWindowTokens, String modelId, String providerId) {
    static LlmServiceMetadata from(WeavingConfiguration config) {
        if (config == null) {
            return new LlmServiceMetadata("", 0, "", "");
        }
        return new LlmServiceMetadata(
                config.getLlmEmbeddingModelName(),
                config.getLlmContextWindowTokens(), config.getLlmRemoteModel(), config.getLlmProviderId()
        );
    }

    LlmServiceMetadata {
        modelId = clean(modelId);
        providerId = clean(providerId);
        embeddingModelName = clean(embeddingModelName);
        declaredContextWindowTokens = Math.max(0, declaredContextWindowTokens);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
