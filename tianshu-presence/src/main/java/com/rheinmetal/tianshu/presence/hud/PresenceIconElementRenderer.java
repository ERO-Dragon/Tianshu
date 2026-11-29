package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;

/**
 * The icon element: one shader quad, no CPU-side shape drawing.
 *
 * <p>Each preset owns its whole lifecycle in one fragment program: the loading cluster, the handoff dot and the
 * settled orb. {@code Morph} is the one handoff parameter — 1 is the loading cluster, 0 is the settled orb — and
 * the program blends the two internally, so the element never switches programs mid-transition.</p>
 *
 * <p>The uniform names and values are presence's contract, carried by {@link PresenceHudProgram} and
 * {@link PresenceHudShaderParams}; the platform only supplies the compiled shader and the uniform sink. A presence-only
 * update can therefore add or rename a uniform without changing the platform.</p>
 *
 * <p>A missing or failing program draws nothing; there is no Java fallback, because a second, differently rendered
 * icon underneath the shader is what made the visual look blocky in the first place.</p>
 */
public final class PresenceIconElementRenderer implements PresenceHudElementRenderer {
    private final PresenceHudSettings settings;
    private final PresencePartnerIconRenderer partnerRenderer = new PresencePartnerIconRenderer();
    /** One reusable parameter instance: a settled frame hands the same values, so nothing is allocated. */
    private PresenceHudShaderParams cachedShaderParams;
    private long lastRenderMillis = -1L;
    private float partnerPresence;

    public PresenceIconElementRenderer(PresenceHudSettings settings) {
        this.settings = settings == null ? PresenceHudSettings.ENABLED : settings;
    }

    @Override
    public PresenceHudElementType type() {
        return PresenceHudElementType.ICON;
    }

    void reset() {
        partnerPresence = 0;
        lastRenderMillis = -1;
        partnerRenderer.reset();
    }

    @Override
    public void render(HudSurface surface, PresenceHudElementFrame frame) {
        if (surface == null || frame == null || frame.state() != PresenceHudElementState.ACTIVE) return;
        var visual = frame.visualParameters();
        if (visual == null) return;
        var layout = visual.layout();
        long now = frame.timing().updatedAtMillis();
        boolean allowed = frame.display().visualState().showsPartner();
        boolean visible = allowed && frame.partner().showIcon();
        if (!allowed) {
            partnerPresence = 0;
            partnerRenderer.reset();
        } else if (lastRenderMillis < 0) {
            partnerPresence = visible ? 1 : 0;
        } else {
            float delta = Math.max(0L, now - lastRenderMillis);
            partnerPresence = visible ? Math.min(1, partnerPresence + delta / PresencePartnerIconRenderer.ENTER_MILLIS)
                    : Math.max(0, partnerPresence - delta / PresencePartnerIconRenderer.EXIT_MILLIS);
        }
        lastRenderMillis = now;
        float presence = PresenceHudVisualTransition.smootherstep(partnerPresence);
        float size = layout.sizePixels();
        float cx = layout.centerX() + size * BADGE_SHIFT_X * presence;
        float cy = layout.centerY() + size * BADGE_SHIFT_Y * presence;
        float half = size * (1 - BADGE_SHRINK * presence) / 2;
        var preset = settings.visualPreset();
        if (cachedShaderParams == null || cachedShaderParams.visual() != visual
                || cachedShaderParams.backgroundTask() != frame.display().backgroundTask()) {
            cachedShaderParams = new PresenceHudShaderParams(visual, frame.display().backgroundTask());
        }
        surface.shaderRect(preset.program(), cx - half, cy - half, cx + half, cy + half, cachedShaderParams);
        if (allowed && (visible || partnerPresence > 0)) {
            float offsetY = preset == PresenceHudVisualPreset.PRESET_FIVE ? WAVE_BADGE_Y : BADGE_Y;
            var badge = new PresenceHudLayout(layout.centerX() - size * BADGE_X, layout.centerY() - size * offsetY,
                    size * BADGE_SIZE, layout.defaultAnchor(), layout.normalizedX(), layout.normalizedY());
            partnerRenderer.render(surface, badge, frame.partner(), now, frame.timing().wallAtMillis());
        } else {
            partnerRenderer.reset();
        }
    }

    static final float BADGE_SHRINK = 0.12F;
    static final float BADGE_SHIFT_X = 0.06F;
    static final float BADGE_SHIFT_Y = 0.04F;
    static final float BADGE_SIZE = 0.39F;
    static final float BADGE_X = 0.27F;
    static final float BADGE_Y = 0.18F;
    static final float WAVE_BADGE_Y = 0.085F;
}
