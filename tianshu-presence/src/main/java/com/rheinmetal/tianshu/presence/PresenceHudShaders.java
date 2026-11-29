package com.rheinmetal.tianshu.presence;

import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.presence.hud.PresenceHudProgram;
import com.rheinmetal.tianshu.presence.hud.PresenceBadgeProgram;

/**
 * The shader assets presence ships.
 *
 * <p>They live in presence's own namespace and jar: the look of the HUD is a product decision, so the platform only
 * creates programs for assets a feature declared. The program ids and uniform bindings live beside the assets in
 * {@link PresenceHudProgram}; when presence is absent nothing is declared, and its icon is simply not drawn.</p>
 */
public final class PresenceHudShaders {

    private PresenceHudShaders() {
    }

    /** Declares the program assets; each owns its loading entrance. */
    public static void declare() {
        HudShaderCatalog.declare(PresenceBadgeProgram.INSTANCE.id(), "tianshu_presence:presence_partner_badge");
        for (PresenceHudProgram program : PresenceHudProgram.values()) {
            HudShaderCatalog.declare(program.id(), "tianshu_presence:presence_" + program.name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
