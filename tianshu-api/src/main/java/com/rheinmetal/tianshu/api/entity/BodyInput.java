package com.rheinmetal.tianshu.api.entity;

/**
 * One tick of held input for a body that has no native navigation.
 *
 * <p>The axes are held states, not requests: driving a body means "keep pressing this", and it stays pressed until the
 * next {@link EntityInputPort#drive} or until {@link EntityInputPort#release}. A caller that wants a single step sends
 * the input and then releases, or replaces it on the next tick.</p>
 *
 * <p>{@code turn} is an axis deliberately: the port turns it into whatever the platform accepts, so a body can be
 * steered without this project promising a degrees-per-tick rate it cannot guarantee across versions.</p>
 */
public record BodyInput(float forward, float strafe, float turn, boolean jump, boolean sneak, boolean sprint) {

    /** Everything released: the state a body is left in when a driver gives up. */
    public static final BodyInput NEUTRAL = new BodyInput(0.0F, 0.0F, 0.0F, false, false, false);

    public BodyInput {
        requireAxis(forward, "forward");
        requireAxis(strafe, "strafe");
        requireAxis(turn, "turn");
    }

    /** Whether no key is held; a released body is in this state. */
    public boolean isNeutral() {
        return forward == 0.0F && strafe == 0.0F && turn == 0.0F && !jump && !sneak && !sprint;
    }

    private static void requireAxis(float value, String field) {
        if (!(value >= -1.0F && value <= 1.0F)) {
            throw new IllegalArgumentException(field + " must be within [-1, 1]: " + value);
        }
    }
}