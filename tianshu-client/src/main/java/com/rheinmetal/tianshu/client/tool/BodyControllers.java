package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

/**
 * Which module a call that allocates or removes a body acts as.
 *
 * <p>Allocation is where "who asked" decides something that outlives the call: the body records the module that owns
 * it, and that module is the only one allowed to drive or release it. {@link ActorScope} answers the same question for
 * acting on a body that already exists; this answers it for bringing one in or taking it out, so the two cannot
 * disagree about ownership.</p>
 *
 * <p>The owner is the caller's own module id. A mod that asks owns what it asked for, and the conversation agent owns
 * what it asked for in a player's session, with that player recorded so the body stays bound to them. A player calling
 * directly has no module of its own, so the platform is the owner and the player is recorded — the same two halves of
 * {@link BodyController}, filled from whichever side can answer.</p>
 *
 * <p>A body does not manage bodies, and neither does a caller that cannot say which module it is: both are refused
 * here rather than turned into a body owned by nobody in particular.</p>
 */
final class BodyControllers {

    private BodyControllers() {
    }

    /**
     * The controller this call allocates under.
     *
     * @throws ToolException {@code UNSUPPORTED_ACTOR} when a body asks, and the ownership failures
     *         {@link BodyController#forRequest} reports when the caller does not match the module it names
     */
    static BodyController of(ToolCaller caller) {
        return switch (caller.kind()) {
            case MOD, AGENT -> BodyController.forRequest(caller.id(), caller);
            case PLAYER -> BodyController.forRequest(CapabilitySharing.BASE_PROVIDER, caller);
            case BODY -> throw new ToolException(ToolError.UNSUPPORTED_ACTOR,
                    "a body does not manage other bodies: ask from a module or from a player");
        };
    }
}
