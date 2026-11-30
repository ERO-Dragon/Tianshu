package com.rheinmetal.tianshu.presence.settings;

import com.rheinmetal.tianshu.presence.hud.ReplyOption;

import com.rheinmetal.tianshu.presence.hud.PresenceHudSettings;
import com.rheinmetal.tianshu.presence.hud.PresenceHudVisualPreset;

/**
 * Presence's settings, as the settings page reads and writes them.
 *
 * <p>Reads are the HUD's own accessors, so the page and the renderer can never disagree about a default; this
 * interface only adds the draft-supporting setters and the one save. The HUD itself only needs
 * {@link PresenceHudSettings}, which is why the renderer never sees this type.</p>
 */
public interface PresenceSettingsAccess extends PresenceHudSettings {
    void setHudEnabled(boolean enabled);

    void setRepliesEnabled(boolean enabled);

    void setReplyOption(ReplyOption option, double value);

    void setIconEnabled(boolean enabled);

    void setIconSizePixels(double size);

    void setVisualPreset(PresenceHudVisualPreset preset);

    void setIconPositionX(double position);

    void setIconPositionY(double position);

    void save();
}
