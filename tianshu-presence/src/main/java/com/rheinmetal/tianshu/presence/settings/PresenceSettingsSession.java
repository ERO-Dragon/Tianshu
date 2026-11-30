package com.rheinmetal.tianshu.presence.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSession;
import com.rheinmetal.tianshu.client.settings.session.MutableSettingsValue;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveTransaction;
import com.rheinmetal.tianshu.client.settings.session.SettingsValidationResult;
import com.rheinmetal.tianshu.presence.PresenceProtocolAdapter;
import com.rheinmetal.tianshu.presence.hud.PresenceHudVisualPreset;
import com.rheinmetal.tianshu.presence.hud.ReplyOption;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

final class PresenceSettingsSession implements ModuleSettingsSession {
    private final PresenceSettingsAccess config;
    final MutableSettingsValue<Boolean> hudEnabled;
    final MutableSettingsValue<Boolean> iconEnabled;
    final MutableSettingsValue<Double> iconSize;
    final MutableSettingsValue<PresenceHudVisualPreset> visualPreset;
    final MutableSettingsValue<Double> positionX;
    final MutableSettingsValue<Double> positionY;
    final MutableSettingsValue<Boolean> repliesEnabled;
    final EnumMap<ReplyOption, MutableSettingsValue<Double>> replyOptions = new EnumMap<>(ReplyOption.class);
    private final List<MutableSettingsValue<?>> drafts = new ArrayList<>();

    PresenceSettingsSession(PresenceSettingsAccess config) {
        this.config = config;
        repliesEnabled = new MutableSettingsValue<>(config::repliesEnabled, config::setRepliesEnabled);
        this.hudEnabled = new MutableSettingsValue<>(config::hudEnabled, config::setHudEnabled);
        this.iconEnabled = new MutableSettingsValue<>(config::iconEnabled, config::setIconEnabled);
        this.iconSize = new MutableSettingsValue<>(config::iconSizePixels, config::setIconSizePixels);
        this.visualPreset = new MutableSettingsValue<>(config::visualPreset, config::setVisualPreset);
        this.positionX = new MutableSettingsValue<>(config::iconPositionX, config::setIconPositionX);
        this.positionY = new MutableSettingsValue<>(config::iconPositionY, config::setIconPositionY);
        drafts.addAll(List.of(hudEnabled, iconEnabled, iconSize, visualPreset, positionX, positionY, repliesEnabled));
        for (ReplyOption option : ReplyOption.values()) {
            var value = new MutableSettingsValue<>(() -> config.replyOption(option), v -> config.setReplyOption(option, v));
            replyOptions.put(option, value);
            drafts.add(value);
        }
    }

    @Override
    public String moduleId() {
        return PresenceProtocolAdapter.MODULE_ID;
    }

    @Override
    public boolean dirty() {
        return drafts.stream().anyMatch(MutableSettingsValue::dirty);
    }

    @Override
    public SettingsValidationResult validate() {
        return SettingsValidationResult.successful();
    }

    @Override
    public SettingsSaveResult save() {
        boolean changed = dirty();
        new SettingsSaveTransaction(drafts.toArray(MutableSettingsValue<?>[]::new))
                .commit(config::save);
        return SettingsSaveResult.success(UiText.key("tianshu.gui.presence.message.saved"), changed, false, false);
    }

    @Override
    public void reset() {
        drafts.forEach(MutableSettingsValue::reset);
    }
}
