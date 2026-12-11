package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityUsePort;

import java.util.concurrent.CompletableFuture;

/** Routes entity interaction to the provider that owns the body. */
public final class EntityUseRouter implements EntityUsePort {

    @Override
    public CompletableFuture<ActionResult> useOn(ActorRef actor, String entityId) {
        return EntityActors.actions(actor).useOn(entityId);
    }
}