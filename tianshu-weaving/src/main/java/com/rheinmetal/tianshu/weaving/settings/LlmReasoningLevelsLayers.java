package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.client.api.settings.SettingsButtonStyle;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElement;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerElements;
import com.rheinmetal.tianshu.client.api.settings.layer.SettingsLayerModel;
import com.rheinmetal.tianshu.client.api.text.UiText;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Each opening owns its selection until the user confirms it into the provider form. */
final class LlmReasoningLevelsLayers {
    static final String TIERS = "llm.reasoning.tiers";
    static final String ACTIONS = "llm.reasoning.actions";
    static final String ACTION_CANCEL = "llm.reasoning.cancel";
    static final String ACTION_CONFIRM = "llm.reasoning.confirm";

    private LlmReasoningLevelsLayers() {
    }

    static SettingsLayerModel of(String modelId, LlmReasoningProfile current, LlmReasoningProfile preset,
                                 Consumer<LlmReasoningProfile> apply) {
        LlmReasoningWire format = current.wire() == LlmReasoningWire.NONE ? preset.wire() : current.wire();
        LlmReasoningWire wire = format == LlmReasoningWire.NONE ? LlmReasoningWire.OPENAI_EFFORT : format;
        List<LlmReasoningTier> existing = current.tiers();
        Set<LlmReasoningTier> selected = new LinkedHashSet<>(existing);
        List<LlmReasoningTier> options = choices(existing, preset);
        List<SettingsLayerElement.Check> checks = options.stream().map(tier ->
                SettingsLayerElements.check(tier.id(), tier.label(), () -> selected.contains(tier), checked -> {
                    if (checked) {
                        selected.add(tier);
                    } else {
                        selected.remove(tier);
                    }
                })).toList();
        return SettingsLayerModel.of(UiText.key("tianshu.gui.llm.reasoning.model_title", modelId),
                new SettingsLayerElement.Checks(TIERS, UiText.key("tianshu.gui.llm.reasoning.hint"), checks),
                SettingsLayerElements.actions(ACTIONS,
                        SettingsLayerElements.action(ACTION_CANCEL, UiText.key("tianshu.gui.llm.action.cancel_picker"),
                                SettingsButtonStyle.NORMAL, () -> true, () -> { }, true),
                        SettingsLayerElements.action(ACTION_CONFIRM, UiText.key("tianshu.gui.llm.action.confirm_picker"),
                                SettingsButtonStyle.PRIMARY, () -> true, () -> {
                                    if (!selected.equals(new LinkedHashSet<>(existing))) {
                                        apply.accept(current.withTiers(options.stream().filter(selected::contains).toList(), wire));
                                    }
                                }, true)));
    }

    /**
     * The options a provider's own ladder defines, plus any level already saved on the entry.
     *
     * <p>A DeepSeek model shows off/low/high/max and nothing else; the five OpenAI levels are not
     * a universal vocabulary. Only a provider without a ladder falls back to the common effort list,
     * so a custom entry can still be configured by hand. Existing selections stay visible even when
     * the preset no longer lists them, which keeps a saved profile editable instead of silently
     * widening or dropping it.</p>
     */
    private static List<LlmReasoningTier> choices(List<LlmReasoningTier> existing, LlmReasoningProfile preset) {
        Set<LlmReasoningTier> options = new LinkedHashSet<>();
        options.add(LlmReasoningTier.OFF);
        if (preset.hasControl()) {
            options.addAll(preset.tiers());
        } else {
            LlmReasoningTier.COMMON_EFFORTS.forEach(name -> options.add(new LlmReasoningTier(name)));
        }
        options.addAll(existing);
        return List.copyOf(options);
    }
}
