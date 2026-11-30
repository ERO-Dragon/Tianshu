package com.rheinmetal.tianshu.presence.status;

import com.rheinmetal.tianshu.presence.model.PresencePrimaryState;
import com.rheinmetal.tianshu.presence.hud.PresenceHudVisualState;

/**
 * The immutable snapshot the HUD draws: one primary state, and the background mark.
 *
 * <p>Listening is one of the primary states, so the icon becomes the listening visual instead of carrying a second
 * flag. {@code backgroundTask} is the only mark that can sit next to a primary state; it never competes for the slot.
 * </p>
 */
public record PresenceHudDisplay(
        boolean visible,
        PresencePrimaryState primaryState,
        boolean backgroundTask,
        String sourceModuleId
) {
    public static final PresenceHudDisplay HIDDEN =
            new PresenceHudDisplay(false, PresencePrimaryState.IDLE, false, "");

    public PresenceHudDisplay {
        primaryState = primaryState == null ? PresencePrimaryState.IDLE : primaryState;
        sourceModuleId = sourceModuleId == null ? "" : sourceModuleId.trim();
    }

    public PresenceHudVisualState visualState() {
        return PresenceHudVisualState.from(primaryState);
    }
}
