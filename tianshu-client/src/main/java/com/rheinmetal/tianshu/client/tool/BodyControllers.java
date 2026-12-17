package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

/** Resolves ownership for spawn and release. Direct player requests share the server command's module id. */
final class BodyControllers {

    private BodyControllers() {
    }

    static BodyController of(ToolCaller caller) {
        return switch (caller.kind()) {
            case MOD, AGENT -> BodyController.forRequest(caller.id(), caller);
            case PLAYER -> BodyController.forRequest(ModIdentity.MOD_ID, caller);
            case BODY -> throw new ToolException(ToolError.UNSUPPORTED_ACTOR,
                    "a body does not manage other bodies: ask from a module or from a player");
        };
    }
}
