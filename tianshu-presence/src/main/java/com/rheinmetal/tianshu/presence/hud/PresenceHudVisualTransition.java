package com.rheinmetal.tianshu.presence.hud;

import java.util.Objects;

/**
 * Keeps visual state changes continuous within the selected rendering preset.
 *
 * <p>One instance per HUD element, sampled on every render frame. The settled state returns the same immutable
 * parameter object until something really changes, so a steady frame allocates nothing here; only the two
 * frames around a state change build new parameters. The layout is supplied on every {@link #accept} call
 * because a resize or a settings change must move the element even while the animation is settled.</p>
 *
 * <p>Transitions that touch {@link PresenceHudVisualState#LOADING} use their own, longer duration: that is the
 * sphere ⇄ handoff-dot ⇄ loading-cluster sequence, and it needs time to read as one motion rather than a flash.</p>
 */
public final class PresenceHudVisualTransition {
    private final long durationMillis;
    private final long loadingDurationMillis;
    private PresenceHudVisualParameters from;
    private PresenceHudVisualParameters target;
    private PresenceHudLayout layout;
    private long startedAtMillis;
    private long activeDurationMillis;

    public PresenceHudVisualTransition(long durationMillis) {
        this(durationMillis, durationMillis);
    }

    public PresenceHudVisualTransition(long durationMillis, long loadingDurationMillis) {
        this.durationMillis = Math.max(1L, durationMillis);
        this.loadingDurationMillis = Math.max(1L, loadingDurationMillis);
        this.activeDurationMillis = this.durationMillis;
    }

    public void reset() {
        from = null;
        target = null;
        layout = null;
        startedAtMillis = 0L;
        activeDurationMillis = durationMillis;
    }

    /**
     * Feeds the product state of this frame.
     *
     * <p>An unchanged state does not restart the transition, it only adopts the new layout: the window can be
     * resized and the icon moved while the animation is already settled.</p>
     */
    public void accept(
            PresenceHudVisualState state,
            long nowMillis,
            PresenceHudLayout layout
    ) {
        this.layout = Objects.requireNonNull(layout, "layout");
        long now = Math.max(0L, nowMillis);
        if (target == null) {
            from = PresenceHudVisualParameters.forState(state, layout);
            target = from;
            startedAtMillis = now;
            activeDurationMillis = state == PresenceHudVisualState.LOADING
                    ? loadingDurationMillis
                    : durationMillis;
            return;
        }
        if (target.state() == state) {
            if (target.layout() != layout) {
                from = withLayout(from, layout);
                target = withLayout(target, layout);
            }
            return;
        }
        from = sample(now);
        target = PresenceHudVisualParameters.forState(state, layout);
        if (state == PresenceHudVisualState.LOADING) {
            target = new PresenceHudVisualParameters(state, target.intensity(), target.speed(), target.convergence(),
                    target.pulse(), target.loadingBlend(), layout, from.weights());
        }
        boolean touchesLoading = from.state() == PresenceHudVisualState.LOADING
                || target.state() == PresenceHudVisualState.LOADING;
        activeDurationMillis = touchesLoading ? loadingDurationMillis : durationMillis;
        startedAtMillis = now;
    }

    /** The parameters of this frame; the same immutable instance while nothing is animating. */
    public PresenceHudVisualParameters sample(long nowMillis) {
        if (target == null) {
            return PresenceHudVisualParameters.forState(PresenceHudVisualState.IDLE, layout);
        }
        if (from == target) {
            return target;
        }
        float progress = Math.min(1.0F, Math.max(0.0F,
                (Math.max(0L, nowMillis) - startedAtMillis) / (float) activeDurationMillis));
        if (progress >= 1.0F) {
            from = target;
            return target;
        }
        return PresenceHudVisualParameters.interpolate(from, target, smootherstep(progress));
    }

    private static PresenceHudVisualParameters withLayout(PresenceHudVisualParameters parameters, PresenceHudLayout layout) {
        if (parameters == null) {
            return null;
        }
        return new PresenceHudVisualParameters(
                parameters.state(),
                parameters.intensity(),
                parameters.speed(),
                parameters.convergence(),
                parameters.pulse(),
                parameters.loadingBlend(),
                layout, parameters.weights()
        );
    }

    static float smootherstep(float value) {
        return value * value * value * (value * (value * 6.0F - 15.0F) + 10.0F);
    }
}
