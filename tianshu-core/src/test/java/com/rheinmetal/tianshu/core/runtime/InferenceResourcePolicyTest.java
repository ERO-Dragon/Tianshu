package com.rheinmetal.tianshu.core.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InferenceResourcePolicyTest {
    @Test
    void streamingAsrUsesSmallLowLatencyBudget() {
        assertEquals(1, InferenceResourcePolicy.fixedProcessors(2).sherpaAsrThreads(true, "transducer", "small"));
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(8).sherpaAsrThreads(true, "transducer", "small"));
    }

    @Test
    void heavierOfflineAsrCanUseUpToFourThreads() {
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(4).sherpaAsrThreads(false, "whisper", "large"));
        assertEquals(4, InferenceResourcePolicy.fixedProcessors(16).sherpaAsrThreads(false, "whisper", "large"));
    }

    @Test
    void ttsBudgetsStayInSmallOnnxRange() {
        InferenceResourcePolicy policy = InferenceResourcePolicy.fixedProcessors(16);

        assertEquals(4, policy.sherpaTtsThreads("vits"));
        assertEquals(2, policy.mossTtsThreads());
        assertEquals(2, policy.pocketTtsThreads());
    }

    @Test
    void autoregressiveMossUsesSmallModelThreadBudget() {
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(4).mossTtsThreads());
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(8).mossTtsThreads());
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(12).mossTtsThreads());
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(16).mossTtsThreads());
    }

    @Test
    void zonos3GetsTheLargestSmallModelBudget() {
        // The release measures 0.50 RTF at four threads, so the heaviest local voice is allowed the top of the
        // small-model range and no more than that.
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(4).zonos3TtsThreads());
        assertEquals(3, InferenceResourcePolicy.fixedProcessors(8).zonos3TtsThreads());
        assertEquals(4, InferenceResourcePolicy.fixedProcessors(16).zonos3TtsThreads());
        assertEquals(4, InferenceResourcePolicy.fixedProcessors(32).zonos3TtsThreads());
    }

    @Test
    void llmPolicyUsesSmallCpuHelperBudget() {
        assertEquals(2, InferenceResourcePolicy.fixedProcessors(2).embeddingGpuHelperThreads());
        assertEquals(3, InferenceResourcePolicy.fixedProcessors(8).embeddingGpuHelperThreads());
        assertEquals(4, InferenceResourcePolicy.fixedProcessors(16).embeddingGpuHelperThreads());
    }
}
