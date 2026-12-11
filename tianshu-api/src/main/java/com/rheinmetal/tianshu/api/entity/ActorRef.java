package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.tool.ToolCaller;

import java.util.Objects;

/** Who is acting: a player, or a server-side agent body. */
public record ActorRef(String id, Kind kind, ToolCaller caller) {

    public enum Kind {
        PLAYER,
        BODY
    }

    public ActorRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(caller, "caller");
        if (kind == Kind.PLAYER && (caller.kind() != ToolCaller.Kind.PLAYER || !caller.id().equals(id))) {
            throw new IllegalArgumentException("a player reference must name the calling player");
        }
    }

    public static ActorRef player(String playerId, boolean operator) {
        return new ActorRef(playerId, Kind.PLAYER, ToolCaller.player(playerId, operator));
    }

    public static ActorRef body(String bodyId, ToolCaller caller) {
        return new ActorRef(bodyId, Kind.BODY, caller);
    }

    public boolean operator() {
        return caller.operator();
    }

    public static ActorRef of(ToolCaller caller) {
        Objects.requireNonNull(caller, "caller");
        return switch (caller.kind()) {
            case PLAYER -> new ActorRef(caller.id(), Kind.PLAYER, caller);
            case BODY -> body(caller.id(), caller);
            default -> throw new IllegalArgumentException(
                    "caller " + caller.kind() + " is not an actor that can act in the world");
        };
    }
}
