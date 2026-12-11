package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.presence.hud.ReplyOption;

import com.rheinmetal.tianshu.api.config.ModuleConfigStore;
import com.rheinmetal.tianshu.api.config.ModuleConfigStores;
import com.rheinmetal.tianshu.presence.hud.PresenceHudSettings;
import com.rheinmetal.tianshu.presence.hud.PresenceHudVisualPreset;
import com.rheinmetal.tianshu.presence.settings.PresenceSettingsAccess;

import java.util.Objects;

/**
 * Presence's own settings, in presence's own file.
 *
 * <p>Every key here is a product decision — is the HUD on, which elements, how large, which preset, where the icon
 * sits — so the keys belong to this module and the kernel only supplies the store. The host never learns them, and
 * the values survive the module being extracted: the file is its own, {@code presence.properties} in the kernel's module directory.</p>
 *
 * <p>Reads are clamped on the way out and on the way in, so a hand-edited file cannot put the icon off screen or
 * make it unreadable; a missing key is the default, which is also what an absent feature looks like.</p>
 */
public final class PresenceModuleConfig implements PresenceSettingsAccess, PresenceHudSettings {
    private static final String KEY_HUD_ENABLED = "hud.enabled";
    private static final String KEY_ICON_ENABLED = "hud.icon.enabled";
    private static final String KEY_ICON_SIZE = "hud.icon.size";
    private static final String KEY_VISUAL_PRESET = "hud.icon.preset";
    private static final String KEY_ICON_POSITION_X = "hud.icon.x";
    private static final String KEY_ICON_POSITION_Y = "hud.icon.y";

    private final ModuleConfigStore store;
    private volatile boolean hudEnabled;
    private static final String REPLY_PREFIX = "hud.reply.";
    private volatile boolean repliesEnabled;
    private final double[] replyValues = new double[ReplyOption.values().length];
    private volatile boolean iconEnabled;
    private volatile double iconSize;
    private volatile double positionX;
    private volatile double positionY;
    private volatile PresenceHudVisualPreset preset;

    public PresenceModuleConfig(ModuleConfigStore store) {
        this.store = Objects.requireNonNull(store, "store");
        hudEnabled = store.getBoolean(KEY_HUD_ENABLED, true);
        repliesEnabled = store.getBoolean(REPLY_PREFIX + "enabled", true);
        for (ReplyOption option : ReplyOption.values()) {
            replyValues[option.ordinal()] = option.clamp(store.getDouble(REPLY_PREFIX + option.key, option.initial));
        }
        iconEnabled = store.getBoolean(KEY_ICON_ENABLED, true);
        iconSize = validSize(store.getDouble(KEY_ICON_SIZE, DEFAULT_ICON_SIZE_PIXELS));
        positionX = clamp(store.getDouble(KEY_ICON_POSITION_X, 0.5D), 0.5D, 0.0D, 1.0D);
        positionY = clamp(store.getDouble(KEY_ICON_POSITION_Y, -1.0D), -1.0D, -1.0D, 1.0D);
        preset = parsePreset(store.getString(KEY_VISUAL_PRESET, ""));
    }

    /** The file's name inside the kernel's module directory, chosen separately from the module id. */
    public static final String CONFIG_NAME = "presence";

    /** The module's store inside the kernel's layout; the id is this module's, so no other module can collide. */
    public static PresenceModuleConfig create(ModuleConfigStores stores) {
        Objects.requireNonNull(stores, "stores");
        return new PresenceModuleConfig(stores.forModule(PresenceProtocolAdapter.MODULE_ID, CONFIG_NAME));
    }

    @Override
    public boolean hudEnabled() {
        return hudEnabled;
    }

    @Override
    public void setHudEnabled(boolean enabled) {
        store.setBoolean(KEY_HUD_ENABLED, enabled);
        hudEnabled = enabled;
    }

    @Override
    public boolean repliesEnabled() {
        return repliesEnabled;
    }

    @Override
    public void setRepliesEnabled(boolean enabled) {
        store.setBoolean(REPLY_PREFIX + "enabled", enabled);
        repliesEnabled = enabled;
    }

    @Override
    public double replyOption(ReplyOption option) {
        return replyValues[option.ordinal()];
    }

    @Override
    public void setReplyOption(ReplyOption option, double value) {
        double bounded = option.clamp(value);
        store.setDouble(REPLY_PREFIX + option.key, bounded);
        replyValues[option.ordinal()] = bounded;
    }

    @Override
    public boolean iconEnabled() {
        return iconEnabled;
    }

    @Override
    public void setIconEnabled(boolean enabled) {
        store.setBoolean(KEY_ICON_ENABLED, enabled);
        iconEnabled = enabled;
    }

    @Override
    public double iconSizePixels() {
        return iconSize;
    }

    @Override
    public void setIconSizePixels(double size) {
        double value = validSize(size);
        store.setDouble(KEY_ICON_SIZE, value);
        iconSize = value;
    }

    @Override
    public PresenceHudVisualPreset visualPreset() {
        return preset;
    }

    @Override
    public void setVisualPreset(PresenceHudVisualPreset preset) {
        PresenceHudVisualPreset value = preset == null ? PresenceHudVisualPreset.PRESET_FOUR : preset;
        store.setString(KEY_VISUAL_PRESET, value.name());
        this.preset = value;
    }

    @Override
    public double iconPositionX() {
        return positionX;
    }

    @Override
    public void setIconPositionX(double position) {
        double value = clamp(position, 0.5D, 0.0D, 1.0D);
        store.setDouble(KEY_ICON_POSITION_X, value);
        positionX = value;
    }

    @Override
    public double iconPositionY() {
        return positionY;
    }

    @Override
    public void setIconPositionY(double position) {
        double value = clamp(position, -1.0D, -1.0D, 1.0D);
        store.setDouble(KEY_ICON_POSITION_Y, value);
        positionY = value;
    }

    @Override
    public void save() {
        store.save();
    }

    /** An unknown or hand-written preset falls back instead of failing: a bad value must not hide the HUD. */
    private static PresenceHudVisualPreset parsePreset(String raw) {
        if (raw == null || raw.isBlank()) {
            return PresenceHudVisualPreset.PRESET_FOUR;
        }
        if ("PRESET_TWO".equals(raw.trim())) return PresenceHudVisualPreset.PRESET_FIVE;
        try {
            return PresenceHudVisualPreset.valueOf(raw.trim());
        } catch (IllegalArgumentException unknown) {
            return PresenceHudVisualPreset.PRESET_FOUR;
        }
    }

    private static double validSize(double size) {
        return clamp(size, DEFAULT_ICON_SIZE_PIXELS, MIN_ICON_SIZE_PIXELS, MAX_ICON_SIZE_PIXELS);
    }

    private static double clamp(double value, double fallback, double min, double max) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}
