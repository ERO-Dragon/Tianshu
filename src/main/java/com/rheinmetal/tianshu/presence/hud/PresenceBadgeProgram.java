package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink;

/** Analytic badge disc or round-ended lease arc in logical GUI units. */
public enum PresenceBadgeProgram implements HudProgram<PresenceBadgeProgram.Params> {
    INSTANCE;

    private final HudProgramId id = new HudProgramId("tianshu_presence:partner_badge");

    public record Params(float extent, float radius, float thickness, float coverage, int color, float opacity) { }

    @Override
    public HudProgramId id() {
        return id;
    }

    @Override
    public void bind(HudUniformSink sink, Params params) {
        sink.setVec4("Geometry", params.extent(), params.radius(), params.thickness(), params.coverage());
        int color = params.color();
        sink.setVec4("Ink", ((color >>> 16) & 255) / 255F, ((color >>> 8) & 255) / 255F,
                (color & 255) / 255F, (color >>> 24) / 255F * params.opacity());
    }

    static void draw(HudSurface surface, PresenceHudLayout layout, float radius, float thickness,
                     float coverage, int color, float opacity) {
        if (coverage <= 0 || opacity <= 0) return;
        float extent = radius + thickness * 0.5F + 1;
        float x = layout.centerX();
        float y = layout.centerY();
        surface.shaderRect(INSTANCE, x - extent, y - extent, x + extent, y + extent,
                new Params(extent, radius, thickness, coverage, color, opacity));
    }
}
