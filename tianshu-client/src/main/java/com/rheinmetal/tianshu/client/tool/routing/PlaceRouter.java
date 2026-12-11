package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.game.BlockPlaceResult;

import java.util.concurrent.CompletableFuture;

/** Routes placement to the body's provider; a player keeps the direct player path it had before bodies existed. */
public final class PlaceRouter implements BlockPlacePort {

    private final BlockPlacePort players;

    public PlaceRouter(BlockPlacePort players) {
        this.players = players;
    }

    @Override
    public CompletableFuture<BlockPlaceResult> place(ActorRef actor, BlockPlaceRequest request) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return players.place(actor, request);
        }
        return EntityActors.actions(actor).place(request);
    }
}