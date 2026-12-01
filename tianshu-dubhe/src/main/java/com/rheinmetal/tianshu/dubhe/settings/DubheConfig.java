package com.rheinmetal.tianshu.dubhe.settings;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.dubhe.DubheAssistantSettings;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheOutputMode;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheOutputSettings;
import com.rheinmetal.tianshu.dubhe.shared.storage.DubheStorageConfiguration;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Dubhe's own settings.
 *
 * <p>Keys, defaults and storage location belong to this module; the kernel only supplies the store. The
 * output mode is derived from the reply-speech switch the same way it always was, so a player's old
 * choice keeps its meaning.</p>
 */
public final class DubheConfig implements DubheAssistantSettings, DubheSettingsAccess,
        DubheOutputSettings, DubheStorageConfiguration {

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_WAKE_WORD = "wakeWord";
    private static final String KEY_REPLY_SPEECH = "replySpeechEnabled";
    private static final String KEY_CHAT_THINKING = "chatThinkingEnabled";
    private static final String KEY_ALLOW_INTERRUPTION = "allowInterruption";
    private static final String KEY_TEXT_INPUT = "textInputEnabled";
    private static final String KEY_AUTONOMY = "autonomy";

    private static final boolean DEFAULT_ENABLED = true;
    private static final String DEFAULT_WAKE_WORD = "";
    private static final boolean DEFAULT_REPLY_SPEECH = true;
    private static final boolean DEFAULT_CHAT_THINKING = false;
    private static final boolean DEFAULT_ALLOW_INTERRUPTION = true;
    private static final boolean DEFAULT_TEXT_INPUT = true;
    /** Safe by default: a companion that has not been told it may act should read only (DEC-1). */
    private static final ToolAutonomy DEFAULT_AUTONOMY = ToolAutonomy.READ_ONLY;

    private final ModuleConfigStore store;
    private final DubheAutonomyConsent autonomyConsent;
    private final Path storageRoot;

    public DubheConfig(ModuleConfigStore store, Path moduleDirectory) {
        this.store = Objects.requireNonNull(store, "store");
        this.autonomyConsent = new DubheAutonomyConsent(new DubheAutonomyConsent.Storage() {
            @Override
            public String get(String key, String fallback) {
                return this.store.getString(key, fallback);
            }

            @Override
            public void set(String key, String value) {
                this.store.setString(key, value);
            }

            private final ModuleConfigStore store = DubheConfig.this.store;
        });
        this.storageRoot = Objects.requireNonNull(moduleDirectory, "moduleDirectory")
                .toAbsolutePath()
                .normalize()
                .resolve("dubhe")
                .resolve("cache");
    }

    @Override
    public boolean assistantEnabled() {
        return store.getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
    }

    @Override
    public void setAxEnabled(boolean enabled) {
        store.setBoolean(KEY_ENABLED, enabled);
    }

    @Override
    public String wakeWord() {
        String value = store.getString(KEY_WAKE_WORD, DEFAULT_WAKE_WORD);
        return value == null ? DEFAULT_WAKE_WORD : value.trim();
    }

    @Override
    public void setAxWakeWord(String wakeWord) {
        store.setString(KEY_WAKE_WORD, wakeWord == null ? "" : wakeWord.trim());
    }

    @Override
    public boolean isAxReplySpeechEnabled() {
        return store.getBoolean(KEY_REPLY_SPEECH, DEFAULT_REPLY_SPEECH);
    }

    @Override
    public void setAxReplySpeechEnabled(boolean enabled) {
        store.setBoolean(KEY_REPLY_SPEECH, enabled);
    }

    @Override
    public boolean chatThinkingEnabled() {
        return store.getBoolean(KEY_CHAT_THINKING, DEFAULT_CHAT_THINKING);
    }

    @Override
    public void setAxChatThinkingEnabled(boolean enabled) {
        store.setBoolean(KEY_CHAT_THINKING, enabled);
    }

    @Override
    public boolean allowInterruption() {
        return store.getBoolean(KEY_ALLOW_INTERRUPTION, DEFAULT_ALLOW_INTERRUPTION);
    }

    @Override
    public void setAxAllowInterruption(boolean enabled) {
        store.setBoolean(KEY_ALLOW_INTERRUPTION, enabled);
    }

    @Override
    public ToolAutonomy autonomy() {
        return ToolAutonomy.parse(store.getString(KEY_AUTONOMY, DEFAULT_AUTONOMY.name()), DEFAULT_AUTONOMY);
    }

    @Override
    public void setAxAutonomy(ToolAutonomy autonomy) {
        ToolAutonomy effective = autonomy == null ? DEFAULT_AUTONOMY : autonomy;
        store.setString(KEY_AUTONOMY, effective.name());
        // 选档就是玩家的表态（G53）：在这一档上不再另外问一次"要用吗"。
        // 这条只对"玩家亲自改档"成立，而本方法是它唯一的写入路径。
        autonomyConsent.confirm(effective);
    }

    /**
     * 三档的首次授权记录。
     *
     * <p>必须显式覆盖：接口默认返回 {@code null}（表示"这个实现不持久化，也就不拦"），而本模块有存档目录，
     * 该拦的时候就得拦。曾经漏了这一行，导致 G53 的首次询问在生产里从未生效。</p>
     */
    @Override
    public DubheAutonomyConsent autonomyConsent() {
        return autonomyConsent;
    }

    @Override
    public boolean textInputEnabled() {
        return store.getBoolean(KEY_TEXT_INPUT, DEFAULT_TEXT_INPUT);
    }

    @Override
    public void setAxTextInputEnabled(boolean enabled) {
        store.setBoolean(KEY_TEXT_INPUT, enabled);
    }

    @Override
    public boolean playerBubbleEnabled() {
        return store.getBoolean("playerBubbleEnabled", true);
    }

    @Override
    public void setPlayerBubbleEnabled(boolean enabled) {
        store.setBoolean("playerBubbleEnabled", enabled);
    }

    @Override
    public boolean partnerBubbleEnabled() {
        return store.getBoolean("partnerBubbleEnabled", true);
    }

    @Override
    public void setPartnerBubbleEnabled(boolean enabled) {
        store.setBoolean("partnerBubbleEnabled", enabled);
    }

    @Override
    public boolean replyChatEnabled() {
        return store.getBoolean("replyChatEnabled", false);
    }

    @Override
    public void setReplyChatEnabled(boolean enabled) {
        store.setBoolean("replyChatEnabled", enabled);
    }

    @Override
    public DubheOutputMode outputMode() {
        boolean speech = isAxReplySpeechEnabled();
        if (replyChatEnabled()) return speech ? DubheOutputMode.UI_AND_TTS : DubheOutputMode.UI_ONLY;
        return speech ? DubheOutputMode.TTS_ONLY : DubheOutputMode.DISABLED;
    }

    @Override
    public Path storageRoot() {
        return storageRoot;
    }

    @Override
    public void save() {
        store.save();
    }
}
