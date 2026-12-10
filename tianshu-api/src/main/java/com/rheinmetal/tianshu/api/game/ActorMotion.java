package com.rheinmetal.tianshu.api.game;

/**
 * How an actor is moving right now.
 *
 * <p>Held input says what was asked for; this says what happened. A driver correcting a course needs both — the
 * position alone cannot tell a body that is stuck against a wall from one that is simply walking slowly.</p>
 *
 * <p>It lives beside {@link ActorStatus} rather than inside the tool reply so that reading where a body is and how it
 * is moving stays one read, taken at one moment.</p>
 */
public record ActorMotion(
        double dx,
        double dy,
        double dz,
        boolean onGround,
        boolean blocked,
        boolean riding,
        boolean gliding) {

    /** Nothing is moving: the answer for a body that was not read. */
    public static final ActorMotion STILL = new ActorMotion(0.0D, 0.0D, 0.0D, false, false, false, false);

    /** Speed along the ground plane, which is what "am I making progress" means for a walker. */
    public double horizontalSpeed() {
        return Math.hypot(dx, dz);
    }
}