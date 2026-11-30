package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.presence.partner.PresencePartnerSnapshot;
import com.rheinmetal.tianshu.presence.status.PresenceHudDisplay;

/**
 * One element as it should be drawn this frame: what to show, and every value the platform needs to draw it.
 *
 * <p>It is a value, not a drawing: the platform's renderer receives it and turns it into pixels, so the feature
 * stays free of game types while still deciding the whole appearance.</p>
 */
public record PresenceHudElementFrame(
        PresenceHudElementState state,
        PresenceHudDisplay display,
        PresenceHudElementTiming timing,
        PresenceHudVisualParameters visualParameters,
        PresencePartnerSnapshot partner
) {
    public PresenceHudElementFrame {
        state = state == null ? PresenceHudElementState.HIDDEN : state;
        display = display == null ? PresenceHudDisplay.HIDDEN : display;
        timing = timing == null ? new PresenceHudElementTiming(0L, 0L) : timing;
        partner = partner == null ? PresencePartnerSnapshot.HIDDEN : partner;
    }
}
