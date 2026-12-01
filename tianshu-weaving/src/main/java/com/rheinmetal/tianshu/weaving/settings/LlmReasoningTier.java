package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;

import java.util.List;

/** The off slot is independent of all named efforts, including existing provider-specific names. */
record LlmReasoningTier(String effort) {
    static final LlmReasoningTier OFF = new LlmReasoningTier(null);
    static final List<String> COMMON_EFFORTS = List.of("low", "medium", "high", "xhigh");

    UiText label() {
        if (effort == null) {
            return UiText.key("tianshu.gui.llm.reasoning.tier.off");
        }
        return COMMON_EFFORTS.contains(effort)
                ? UiText.key("tianshu.gui.llm.reasoning.tier." + effort)
                : UiText.literal(effort);
    }

    String id() {
        return effort == null ? "off" : "effort." + effort;
    }
}
