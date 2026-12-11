package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityItemUsePort;
import com.rheinmetal.tianshu.api.entity.ItemUseTarget;

import java.util.concurrent.CompletableFuture;

/** Routes item use to the provider that owns the body. */
public final class UseItemRouter implements EntityItemUsePort {

    @Override
    public CompletableFuture<ActionResult> use(ActorRef actor, ItemUseTarget target, int holdTicks) {
        return EntityActors.actions(actor).use(target, holdTicks);
    }
}