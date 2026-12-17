package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;

import java.util.concurrent.CompletableFuture;

/**
 * Routes item detail reads: a body's provider answers for its own storage, a player keeps the platform's read.
 *
 * <p>The listing and the detail have to come from the same place. A carrier that reports its slots through its own
 * provider had no way to answer for one of them, so a read could show "an iron pickaxe in slot 3" and then refuse to say
 * how much life was left in it — the same item, visible and unreadable. Every other body-scoped port was already routed
 * this way; this one was still answered by the platform alone.</p>
 */
public final class ItemInspectRouter implements ItemInspectPort {

    private final ItemInspectPort platform;

    public ItemInspectRouter(ItemInspectPort platform) {
        this.platform = platform;
    }

    @Override
    public CompletableFuture<ItemInspectResult> inspect(ActorRef actor, ItemInspectRequest request) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return platform.inspect(actor, request);
        }
        return EntityActors.actions(actor).inspect(request);
    }
}
