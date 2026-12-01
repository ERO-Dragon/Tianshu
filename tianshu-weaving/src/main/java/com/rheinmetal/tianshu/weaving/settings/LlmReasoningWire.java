package com.rheinmetal.tianshu.weaving.settings;

/**
 * How a provider expresses reasoning depth on the wire.
 *
 * <p>The request always carries a provider-neutral effort; this enum only says which field the
 * endpoint understands. The active model's reasoning profile selects the wire shape.</p>
 */
public enum LlmReasoningWire {
    /** No reasoning control: the field is omitted and the endpoint's default applies. */
    NONE,
    /** OpenAI-style top-level {@code reasoning_effort}; an explicit off slot sends {@code none}. */
    OPENAI_EFFORT,
    /** DeepSeek thinking mode: {@code thinking.type} plus {@code reasoning_effort}. */
    DEEPSEEK_THINKING
}
