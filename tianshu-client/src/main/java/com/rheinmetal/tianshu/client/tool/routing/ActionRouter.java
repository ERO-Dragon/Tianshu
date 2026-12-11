package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActionPort;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.EntityTarget;

import java.util.concurrent.CompletableFuture;

/** Routes breaking and striking to the provider that owns the body. */
public final class ActionRouter implements EntityActionPort {

    @Override
    public CompletableFuture<ActionResult> mine(ActorRef actor, BlockTarget target) {
        return EntityActors.actions(actor).mine(target);
    }

    @Override
    public CompletableFuture<ActionResult> attack(ActorRef actor, EntityTarget target) {
        return EntityActors.actions(actor).attack(target);
    }
}
