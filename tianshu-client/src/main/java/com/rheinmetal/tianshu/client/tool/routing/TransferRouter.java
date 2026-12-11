package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.ContainerTransferResult;

import java.util.concurrent.CompletableFuture;

/** Routes container transfers to the body's provider; a player keeps the direct player path. */
public final class TransferRouter implements ContainerTransferPort {

    private final ContainerTransferPort players;

    public TransferRouter(ContainerTransferPort players) {
        this.players = players;
    }

    @Override
    @Deprecated
    public CompletableFuture<ContainerTransferResult> transfer(String playerId,
                                                               ContainerTransferRequest request) {
        return players.transfer(playerId, request);
    }

    @Override
    public CompletableFuture<ContainerTransferResult> transfer(ActorRef actor, ContainerTransferRequest request) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return players.transfer(actor.id(), request);
        }
        return EntityActors.actions(actor).transfer(request);
    }
}