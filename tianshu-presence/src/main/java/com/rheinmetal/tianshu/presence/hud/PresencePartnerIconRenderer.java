package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudSurface;
import com.rheinmetal.tianshu.presence.partner.PresencePartnerSnapshot;

/**
 * Draws the partner marker: the icon of the module the player is (or would be) talking to, plus its lease ring.
 *
 * <p>The marker changes partner by cross-dissolving as a unit — the old icon and its ring fade out while the new
 * pair fades in, with no spin or slide. Changing partner is a change of subject, not an event that deserves an
 * entrance animation. The one motion that always runs is the rocking, which belongs to the marker itself.</p>
 *
 * <p>Coming from nothing and going back to nothing are the two gestures that do get a shape: the marker turns and
 * grows in, and turns and shrinks out, mirror images of each other. So the marker's life is bounded by the same
 * motion, and everything in between is a dissolve.</p>
 *
 * <p>Two transitions are carved out of that rule because they are the ring doing something on its own:</p>
 * <ul>
 *     <li>a lease <em>starts</em> (a winner appears, or a pre-winner on screen wins the turn) — the ring fills from
 *     empty towards the current remaining fraction;</li>
 *     <li>a lease is <em>renewed</em> or <em>handed over</em> — the ring fills from the length it was already
 *     showing towards the renewed deadline, instead of restarting at zero.</li>
 * </ul>
 * <p>Restoring an already observed lease resumes its countdown at the original deadline.</p>
 *
 * <p>Everything here is local presentation. The only time-sensitive input is the lease deadline inside the
 * snapshot, compared against the wall clock the layer hands in — the same clock the arbiter used to stamp it — so
 * the ring never drifts from the icon's disappearance. Animation phases use the render clock instead, because they
 * are about smoothness, not about deadlines.</p>
 */
final class PresencePartnerIconRenderer {
    /** Fraction of the main icon's size the partner icon occupies. */
    private static final float ICON_SCALE = 0.78F;
    /**
     * How far the icon leans, in radians: it rocks around its own centre like a tumbler instead of spinning, so
     * the texture stays upright and readable at every point of the swing.
     */
    private static final float WOBBLE_AMPLITUDE_RADIANS = 0.26F;
    private static final float WOBBLE_PERIOD_MILLIS = 2_800.0F;
    private static final long CROSSFADE_MILLIS = 260L;
    /** How long the ring takes to grow to a longer lease; fast enough to read as one movement, not a fill bar. */
    private static final long RING_GROW_MILLIS = 220L;
    static final long EXIT_MILLIS = 320L;
    /** Scale the icon ends at while leaving; the spin and the fade share the same progress. */
    private static final float EXIT_MIN_SCALE = 0.55F;
    private static final float EXIT_SPIN_RADIANS = (float) Math.PI;
    /** The entrance mirrors the exit: the same distance, the same duration, spun the other way. */
    static final long ENTER_MILLIS = EXIT_MILLIS;
    private static final float ENTER_MIN_SCALE = EXIT_MIN_SCALE;
    private static final float ENTER_SPIN_RADIANS = -EXIT_SPIN_RADIANS;
    private static final float RING_RADIUS_SCALE = 0.52F;
    private static final float RING_THICKNESS_SCALE = 0.05F;
    private static final int RING_COLOR = 0xFFEAF7FF;
    private static final float RING_OPACITY = 0.85F;
    private static final int BACKING_COLOR = 0xD1111722;

    /** The partner on screen, refreshed in place while the same participant keeps the marker. */
    private PresencePartnerSnapshot shown;
    private long shownSinceMillis;
    /** The partner that is dissolving out. */
    private PresencePartnerSnapshot fading;
    private long fadingSinceMillis;
    private long hiddenSinceMillis;
    /** Whether the marker is playing its entrance; a change of partner is a dissolve instead. */
    private boolean entering;
    private long enterSinceMillis;
    /** Length of the shown ring currently drawn, {@code 0..1}; growth starts from here. */
    private float ringDrawn;
    private long ringGrowSince = -1L;
    private float ringGrowFrom;
    private PresencePartnerSnapshot lastDisplayedLease;

    void reset() {
        lastDisplayedLease = null;
        shown = null;
        fading = null;
        hiddenSinceMillis = 0L;
        entering = false;
        ringDrawn = 0;
        ringGrowSince = -1;
    }

    void render(
            HudSurface surface,
            PresenceHudLayout layout,
            PresencePartnerSnapshot partner,
            long renderMillis,
            long wallNow
    ) {
        if (surface == null || layout == null) {
            return;
        }
        if (partner == null || !partner.showIcon()) {
            exit(surface, layout, renderMillis, wallNow);
            return;
        }
        // A partner arriving mid-animation must not rewind the copy that is leaving: it picks up from the alpha it
        // already has — whether that came from an exit or from an entrance that had not finished — instead of
        // restarting the dissolve at full.
        float outgoingAlpha = hiddenSinceMillis == 0L
                ? (entering ? Math.min(1.0F, (renderMillis - enterSinceMillis) / (float) ENTER_MILLIS) : 1.0F)
                : 1.0F - Math.min(1.0F, (renderMillis - hiddenSinceMillis) / (float) EXIT_MILLIS);
        hiddenSinceMillis = 0L;
        boolean ring = partner.showRingAt(wallNow);
        boolean changedMarker = shown == null || !samePartner(shown, partner);
        if (!ring) {
            startRing(false, 0.0F, renderMillis);
        } else if (!sameLease(lastDisplayedLease, partner)) {
            long grantedAt = partner.holdUntilMillis() - partner.holdDurationMillis();
            boolean freshGrant = wallNow - grantedAt < RING_GROW_MILLIS;
            startRing(freshGrant, shown != null && shown.showRingAt(wallNow) ? ringDrawn : 0.0F, renderMillis);
            lastDisplayedLease = partner;
        } else if (changedMarker || !shown.hasLease()) {
            // A pre-winner can temporarily cover a lease without replacing it.
            ringGrowSince = -1L;
        }
        if (shown == null) {
            // Coming from nothing: the icon turns and grows in.
            shown = partner;
            shownSinceMillis = renderMillis;
            entering = true;
            enterSinceMillis = renderMillis;
        } else if (changedMarker) {
            fading = shown;
            fadingSinceMillis = renderMillis - (long) ((1.0F - outgoingAlpha) * CROSSFADE_MILLIS);
            shown = partner;
            shownSinceMillis = renderMillis;
            entering = false;
        } else {
            shown = partner;
        }

        float coverage = advanceRing(ring ? shown : null, renderMillis, wallNow);
        float enter = entering ? Math.min(1.0F, (renderMillis - enterSinceMillis) / (float) ENTER_MILLIS) : 1.0F;
        float alpha = entering ? enter : progress(renderMillis - shownSinceMillis);
        float scale = entering ? ENTER_MIN_SCALE + (1.0F - ENTER_MIN_SCALE) * enter : 1.0F;
        float spin = entering ? ENTER_SPIN_RADIANS * (1.0F - enter) : 0.0F;
        if (entering && enter >= 1.0F) {
            entering = false;
        }
        float fadingAlpha = fading == null ? 0 : 1 - progress(renderMillis - fadingSinceMillis);
        drawBacking(surface, layout, fadingAlpha > 0 ? 1 : scale, Math.min(1, alpha + fadingAlpha));
        drawEntry(surface, layout, shown, alpha, coverage, scale, spin, renderMillis, wallNow);
        if (fading != null) {
            float fadeOut = 1.0F - progress(renderMillis - fadingSinceMillis);
            if (fadeOut > 0.01F) {
                drawEntry(surface, layout, fading, fadeOut, ringOf(fading, wallNow), 1.0F, 0.0F, renderMillis, wallNow);
            } else {
                fading = null;
            }
        }
    }

    /** The marker leaving: the icon turns, shrinks and fades, and the ring goes with it. */
    private void exit(HudSurface surface, PresenceHudLayout layout, long renderMillis, long wallNow) {
        if (shown == null) {
            return;
        }
        if (hiddenSinceMillis == 0L) {
            hiddenSinceMillis = renderMillis;
        }
        float leaving = Math.min(1.0F, (renderMillis - hiddenSinceMillis) / (float) EXIT_MILLIS);
        if (leaving < 1.0F) {
            float alpha = 1.0F - leaving;
            float scale = 1.0F - (1.0F - EXIT_MIN_SCALE) * leaving;
            drawEntry(surface, layout, shown, alpha, ringOf(shown, wallNow), scale,
                    EXIT_SPIN_RADIANS * leaving, renderMillis, wallNow);
            if (fading != null) {
                float fadeOut = Math.min(alpha, 1.0F - progress(renderMillis - fadingSinceMillis));
                if (fadeOut > 0.01F) {
                    drawEntry(surface, layout, fading, fadeOut, ringOf(fading, wallNow), 1.0F, 0.0F, renderMillis, wallNow);
                }
            }
            return;
        }
        shown = null;
        shownSinceMillis = 0L;
        fading = null;
        fadingSinceMillis = 0L;
        hiddenSinceMillis = 0L;
        entering = false;
        startRing(false, 0.0F, renderMillis);
    }

    /**
     * One marker: ring first, then the icon on top.
     *
     * <p>{@code coverage} is the ring length to draw and is already the result of the growth animation;
     * {@code scale} and {@code spin} are only non-default while entering or leaving.</p>
     */
    private static void drawBacking(HudSurface surface, PresenceHudLayout layout, float scale, float alpha) {
        float radius = layout.sizePixels() * RING_RADIUS_SCALE * scale;
        PresenceBadgeProgram.draw(surface, layout, radius, 0, 1, BACKING_COLOR, alpha);
    }

    private void drawEntry(
            HudSurface surface,
            PresenceHudLayout layout,
            PresencePartnerSnapshot entry,
            float alpha,
            float coverage,
            float scale,
            float spinRadians,
            long renderMillis,
            long wallNow
    ) {
        if (entry == null || alpha <= 0.01F) {
            return;
        }
        if (coverage > 0.001F && entry.showRingAt(wallNow)) {
            PresenceBadgeProgram.draw(
                    surface, layout,
                    layout.sizePixels() * RING_RADIUS_SCALE * scale,
                    Math.max(1.0F, layout.sizePixels() * RING_THICKNESS_SCALE),
                    coverage, RING_COLOR, RING_OPACITY * alpha
            );
        }
        if (entry.showIcon() && !entry.icon().isBlank()) {
            int size = Math.max(4, Math.round(layout.sizePixels() * ICON_SCALE));
            float angle = wobbleRadians(renderMillis) + spinRadians;
            surface.blit(
                    entry.icon(),
                    layout.centerX(),
                    layout.centerY(),
                    size,
                    size,
                    angle,
                    scale,
                    Math.min(1.0F, alpha)
            );
        }
    }

    /** Whether the payload still describes the participant that is already on screen. */
    private static boolean samePartner(PresencePartnerSnapshot left, PresencePartnerSnapshot right) {
        return left.moduleId().equals(right.moduleId()) && left.participantId().equals(right.participantId())
                && left.icon().equals(right.icon());
    }

    private static boolean sameLease(PresencePartnerSnapshot previous, PresencePartnerSnapshot next) {
        return previous != null && previous.moduleId().equals(next.moduleId())
                && previous.participantId().equals(next.participantId())
                && previous.holdUntilMillis() == next.holdUntilMillis()
                && previous.holdDurationMillis() == next.holdDurationMillis();
    }

    /** Starts (or cancels) the ring's growth from {@code from}; a ring always grows, never jumps forward. */
    private void startRing(boolean hasRing, float from, long renderMillis) {
        if (!hasRing) {
            ringDrawn = 0.0F;
            ringGrowFrom = 0.0F;
            ringGrowSince = -1L;
            return;
        }
        ringDrawn = from;
        ringGrowFrom = from;
        ringGrowSince = renderMillis;
    }

    /** Interpolate towards the live countdown so the final growth frame joins it continuously. */
    private float advanceRing(PresencePartnerSnapshot entry, long renderMillis, long wallNow) {
        if (entry == null || !entry.showRingAt(wallNow)) {
            ringDrawn = 0.0F;
            ringGrowSince = -1L;
            return 0.0F;
        }
        float target = ringOf(entry, wallNow);
        if (ringGrowSince < 0L) {
            ringDrawn = target;
            return ringDrawn;
        }
        float grown = Math.max(0.0F, Math.min(1.0F, (renderMillis - ringGrowSince) / (float) RING_GROW_MILLIS));
        ringDrawn = ringGrowFrom + (target - ringGrowFrom) * grown;
        if (grown >= 1.0F) {
            ringGrowSince = -1L;
            ringDrawn = target;
        }
        return ringDrawn;
    }

    private static float ringOf(PresencePartnerSnapshot entry, long wallNow) {
        return entry == null ? 0.0F : entry.remainingFraction(wallNow);
    }

    private static float progress(long elapsedMillis) {
        if (elapsedMillis <= 0L) {
            return 0.0F;
        }
        return Math.min(1.0F, elapsedMillis / (float) CROSSFADE_MILLIS);
    }

    /**
     * The tumbler swing: lean left, settle, lean right, settle.
     *
     * <p>A sine has zero velocity at both ends of the swing, which is what makes the motion read as a rocking
     * object rather than a rotating one — it decelerates into each extreme and accelerates through the middle.
     * The angle always returns to zero at the centre, so the icon is upright at rest and never accumulates
     * rotation.</p>
     */
    private static float wobbleRadians(long renderMillis) {
        float phase = (renderMillis % (long) WOBBLE_PERIOD_MILLIS) / WOBBLE_PERIOD_MILLIS;
        return WOBBLE_AMPLITUDE_RADIANS * (float) Math.sin(phase * Math.PI * 2.0);
    }
}
