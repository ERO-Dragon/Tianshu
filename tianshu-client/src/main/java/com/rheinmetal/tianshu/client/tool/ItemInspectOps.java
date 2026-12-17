package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.concurrent.CompletableFuture;

/**
 * Reads one stack in an actor's inventory: durability, components, custom name.
 *
 * <p>The world operation itself. Neither the player-side nor the body-side tool owns it — both only adapt arguments and
 * call in. The actor decides whose inventory slot is read.</p>
 */
final class ItemInspectOps {

    private ItemInspectOps() {
    }

    static CompletableFuture<ItemInspectResult> inspect(ActorRef actor, ItemSlot at) {
        ItemInspectRequest request = new ItemInspectRequest(at);
        return TianshuRuntimePorts.find(ItemInspectPort.class)
                .map(port -> port.inspect(actor, request)
                        .thenCompose(result -> result.read()
                                ? CompletableFuture.completedFuture(result)
                                : CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                                        result.message().isBlank()
                                                ? at.describe() + " could not be read"
                                                : result.message()))))
                .orElseGet(() -> CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                        "item inspection is only available on the server")));
    }

    /**
     * The address a tool's two arguments name.
     *
     * @throws ToolException {@code INVALID_ARGS} when neither or both were given, which is a malformed call rather than a
     *         refusal from the world
     */
    static ItemSlot slotOf(Integer index, String equip) {
        try {
            return ItemSlot.of(index, equip);
        } catch (IllegalArgumentException malformed) {
            throw new ToolException(ToolError.INVALID_ARGS, malformed.getMessage());
        }
    }
}
