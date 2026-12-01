package com.rheinmetal.tianshu.weaving.service;

/** A provider explicitly rejected a reasoning control in this model's request. */
public final class LlmReasoningTierRejectedException extends IllegalStateException {
    public static final String CODE = "LLM_REASONING_TIER_UNSUPPORTED";
    private final String model;
    private final String tier;

    LlmReasoningTierRejectedException(String model, String tier) {
        super(CODE + " model=" + model + " tier=" + tier);
        this.model = model;
        this.tier = tier;
    }

    public String model() {
        return model;
    }

    public String tier() {
        return tier;
    }
}
