package com.rheinmetal.tianshu.client.tool.routing;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.GazeRequest;
import com.rheinmetal.tianshu.api.entity.GazeResult;
import com.rheinmetal.tianshu.api.entity.ScanRequest;
import com.rheinmetal.tianshu.api.entity.ScanResult;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;

import java.util.concurrent.CompletableFuture;

/** Routes scanning and inventory reads; a player keeps the local fallback it had before bodies existed. */
public final class QueryRouter implements EntityQueryPort {

    private final EntityQueryPort players;

    public QueryRouter(EntityQueryPort players) {
        this.players = players;
    }

    @Override
    public CompletableFuture<ScanResult> scan(ActorRef actor, ScanRequest request) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return players.scan(actor, request);
        }
        return EntityActors.actions(actor).scan(request);
    }

    @Override
    public CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return players.gaze(actor, request);
        }
        return EntityActors.actions(actor).gaze(request);
    }

    @Override
    public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            return players.inventory(actor);
        }
        return EntityActors.actions(actor).inventory();
    }
}
