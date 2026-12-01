package com.rheinmetal.tianshu.dubhe.settings;

import com.rheinmetal.tianshu.api.assembly.ModuleRuntimeServices;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.client.api.text.UiText;
import com.rheinmetal.tianshu.client.settings.session.MutableSettingsValue;
import com.rheinmetal.tianshu.client.settings.session.ModuleSettingsSession;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveResult;
import com.rheinmetal.tianshu.client.settings.session.SettingsSaveTransaction;
import com.rheinmetal.tianshu.core.runtime.RuntimeRefreshReason;
import com.rheinmetal.tianshu.dubhe.DubheModule;

import java.util.Objects;

/**
 * 天枢设置页的一次编辑会话：面板只负责摆放控件，草稿与落盘都在这里。
 *
 * <p>为什么单独一个类：面板描述的是"玩家看到什么"，会话描述的是"改了哪几项、什么时候写下去、写失败怎么回滚"。
 * 两件事的读者不同，混在一个文件里既不好测也不好读。</p>
 *
 * <p>三个字段的含义要分清：{@link #dirty()} 决定"要不要写"，{@link #runtimeRegistrationChanged()} 决定
 * "写完要不要让内核重装模块"（只有影响模块注册本身的项才需要），其余项改完立即生效、不必重启。</p>
 */
final class DubheSettingsSession implements ModuleSettingsSession {

    private final DubheSettingsAccess config;
    private final ModuleRuntimeServices services;
    private final MutableSettingsValue<Boolean> enabled;
    private final MutableSettingsValue<String> wakeWord;
    private final MutableSettingsValue<ToolAutonomy> autonomy;
    private final MutableSettingsValue<Boolean> playerBubbleEnabled;
    private final MutableSettingsValue<Boolean> partnerBubbleEnabled;
    private final MutableSettingsValue<Boolean> replyChatEnabled;
    private final MutableSettingsValue<Boolean> replySpeechEnabled;
    private final MutableSettingsValue<Boolean> chatThinkingEnabled;
    private final MutableSettingsValue<Boolean> allowInterruption;
    private final MutableSettingsValue<Boolean> textInputEnabled;

    DubheSettingsSession(DubheSettingsAccess config, ModuleRuntimeServices services) {
        this.config = Objects.requireNonNull(config, "config");
        this.services = Objects.requireNonNull(services, "services");
        this.enabled = new MutableSettingsValue<>(config::assistantEnabled, config::setAxEnabled);
        this.wakeWord = new MutableSettingsValue<>(config::wakeWord, config::setAxWakeWord);
        this.autonomy = new MutableSettingsValue<>(config::autonomy, config::setAxAutonomy);
        this.playerBubbleEnabled = new MutableSettingsValue<>(config::playerBubbleEnabled, config::setPlayerBubbleEnabled);
        this.partnerBubbleEnabled = new MutableSettingsValue<>(config::partnerBubbleEnabled, config::setPartnerBubbleEnabled);
        this.replyChatEnabled = new MutableSettingsValue<>(config::replyChatEnabled, config::setReplyChatEnabled);
        this.replySpeechEnabled = new MutableSettingsValue<>(config::isAxReplySpeechEnabled, config::setAxReplySpeechEnabled);
        this.chatThinkingEnabled = new MutableSettingsValue<>(config::chatThinkingEnabled, config::setAxChatThinkingEnabled);
        this.allowInterruption = new MutableSettingsValue<>(config::allowInterruption, config::setAxAllowInterruption);
        this.textInputEnabled = new MutableSettingsValue<>(config::textInputEnabled, config::setAxTextInputEnabled);
    }

    MutableSettingsValue<Boolean> enabled() {
        return enabled;
    }

    MutableSettingsValue<String> wakeWord() {
        return wakeWord;
    }

    /** 三档授权；玩家在这里改档，写下去的同时等于确认这一档（G53）。 */
    MutableSettingsValue<ToolAutonomy> autonomy() {
        return autonomy;
    }

    MutableSettingsValue<Boolean> playerBubbleEnabled() {
        return playerBubbleEnabled;
    }

    MutableSettingsValue<Boolean> partnerBubbleEnabled() {
        return partnerBubbleEnabled;
    }

    MutableSettingsValue<Boolean> replyChatEnabled() {
        return replyChatEnabled;
    }

    MutableSettingsValue<Boolean> replySpeechEnabled() {
        return replySpeechEnabled;
    }

    MutableSettingsValue<Boolean> chatThinkingEnabled() {
        return chatThinkingEnabled;
    }

    MutableSettingsValue<Boolean> allowInterruption() {
        return allowInterruption;
    }

    MutableSettingsValue<Boolean> textInputEnabled() {
        return textInputEnabled;
    }

    @Override
    public String moduleId() {
        return DubheModule.MODULE_ID;
    }

    @Override
    public boolean dirty() {
        return enabled.dirty()
                || wakeWord.dirty()
                || autonomy.dirty()
                || playerBubbleEnabled.dirty()
                || partnerBubbleEnabled.dirty()
                || replyChatEnabled.dirty()
                || replySpeechEnabled.dirty()
                || chatThinkingEnabled.dirty()
                || allowInterruption.dirty()
                || textInputEnabled.dirty();
    }

    /**
     * 哪些项改完必须让内核重装模块：启用开关本身、决定注册名的称呼、决定是否订阅输入信号的开关。
     * 档位不在此列——调用方是现读设置的，改完下一次调用就生效。
     */
    private boolean runtimeRegistrationChanged() {
        return enabled.dirty() || wakeWord.dirty() || textInputEnabled.dirty();
    }

    @Override
    public SettingsSaveResult save() {
        if (!dirty()) {
            return SettingsSaveResult.unchanged(label("message.saved"));
        }
        boolean runtimeChanged = runtimeRegistrationChanged();
        new SettingsSaveTransaction(enabled, wakeWord, autonomy, playerBubbleEnabled, partnerBubbleEnabled,
                replyChatEnabled, replySpeechEnabled, chatThinkingEnabled, allowInterruption, textInputEnabled)
                .commit(config::save);
        if (runtimeChanged) {
            services.requestRefresh(RuntimeRefreshReason.RESOURCE_CHANGED);
        }
        return SettingsSaveResult.success(label("message.saved"), true, false, false);
    }

    @Override
    public void reset() {
        enabled.reset();
        wakeWord.reset();
        autonomy.reset();
        playerBubbleEnabled.reset();
        partnerBubbleEnabled.reset();
        replyChatEnabled.reset();
        replySpeechEnabled.reset();
        chatThinkingEnabled.reset();
        allowInterruption.reset();
        textInputEnabled.reset();
    }

    private static UiText label(String key, Object... args) {
        return UiText.key("tianshu.gui.dubhe." + key, args);
    }
}