package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.BlockInteractRequest;
import com.rheinmetal.tianshu.api.game.BlockInteractResult;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.game.BlockPlaceResult;
import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.ContainerTransferResult;
import com.rheinmetal.tianshu.api.game.CraftRequest;
import com.rheinmetal.tianshu.api.game.CraftResult;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.MachineOpRequest;
import com.rheinmetal.tianshu.api.game.MachineOpResult;
import com.rheinmetal.tianshu.api.tool.BodyAutonomy;
import com.rheinmetal.tianshu.api.tool.ServerBodyAutonomyCeiling;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Consumer API for a single body. Provider ports stay private to dispatch and cannot be retargeted. */
public final class BodyActions {
    private final ActorRef actor;

    BodyActions(ActorRef actor) {
        if (actor.kind() != ActorRef.Kind.BODY) {
            throw BodyFailure.BODY_REQUIRED.exception();
        }
        this.actor = actor;
    }

    private static <P> P port(EntityActors.Entry entry, Function<EntityActions, Optional<P>> select,
                              EntityCapability... required) {
        for (var capability : required) {
            entry.require(capability);
        }
        return select.apply(entry.handlers()).orElseThrow(() ->
                new ToolException(ToolError.UNAVAILABLE, "the carrier does not provide this action"));
    }

    private <T> CompletableFuture<T> call(Function<EntityActors.Entry, CompletableFuture<T>> operation) {
        try {
            return operation.apply(EntityActors.authorized(actor));
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private static Optional<BodyRoutePort> routes(EntityActions actions) {
        return actions.motion().flatMap(EntityMotionPort::route);
    }

    public CompletableFuture<MoveResult> move(ActorPosition target, MoveOptions options) {
        return call(entry -> port(entry, EntityActions::motion, EntityCapability.MOVE)
                .move(actor, target, movementFor(entry.body(), options)));
    }

    public CompletableFuture<ActionResult> look(ActorPosition target) {
        return call(entry -> port(entry, EntityActions::motion, EntityCapability.LOOK).look(actor, target));
    }

    public CompletableFuture<ActionResult> mine(BlockTarget target) {
        return call(entry -> port(entry, EntityActions::action, EntityCapability.MINE).mine(actor, target));
    }

    public CompletableFuture<ActionResult> attack(EntityTarget target) {
        return call(entry -> port(entry, EntityActions::action, EntityCapability.ATTACK)
                .attack(actor, target));
    }

    /** Checks the current prerequisites for one action without changing the world. */
    public CompletableFuture<EntityReachResult> reach(EntityReachRequest request) {
        if (request == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "an action reach request is required"));
        }
        EntityCapability capability = switch (request.action()) {
            case MINE -> EntityCapability.MINE;
            case ATTACK -> EntityCapability.ATTACK;
            case PLACE -> EntityCapability.PLACE;
            case INTERACT -> EntityCapability.USE;
        };
        return call(entry -> port(entry, EntityActions::reach, capability).check(actor, request));
    }

    public CompletableFuture<PickupResult> pickup(int radius) {
        return call(entry -> port(entry, EntityActions::items, EntityCapability.INVENTORY)
                .pickup(actor, radius));
    }

    public CompletableFuture<DropResult> drop(int slot, int count) {
        return call(entry -> port(entry, EntityActions::items, EntityCapability.INVENTORY)
                .drop(actor, slot, count));
    }

    public CompletableFuture<DropResult> handTo(int slot, int count, String target) {
        return call(entry -> port(entry, EntityActions::items, EntityCapability.INVENTORY)
                .handTo(actor, slot, count, target));
    }

    public CompletableFuture<EquipResult> equip(EquipRequest request) {
        return call(entry -> port(entry, EntityActions::items, EntityCapability.INVENTORY)
                .equip(actor, request));
    }

    public CompletableFuture<ScanResult> scan(ScanRequest request) {
        return call(entry -> port(entry, EntityActions::query).scan(actor, request));
    }

    public CompletableFuture<GazeResult> gaze(GazeRequest request) {
        return call(entry -> port(entry, EntityActions::query).gaze(actor, request));
    }

    /**
     * What the body carries, behind {@code entity.inventory}.
     *
     * <p>Sits behind the same {@code INVENTORY} capability as the detail read: a carrier that may be listed but not read
     * would answer "an iron pickaxe in slot 0" and then refuse to say how much life is left in it, which is the pair
     * this platform has spent enough effort making consistent to leave half-checked.</p>
     */
    public CompletableFuture<InventorySnapshot> inventory() {
        return call(entry -> port(entry, EntityActions::query, EntityCapability.INVENTORY).inventory(actor));
    }

    /** One stack inside the body, with the numbers a decision needs. See {@link EntityActions#itemInspect()}. */
    public CompletableFuture<ItemInspectResult> inspect(ItemInspectRequest request) {
        return call(entry -> port(entry, EntityActions::itemInspect, EntityCapability.INVENTORY)
                .inspect(actor, request));
    }

    public CompletableFuture<ActorStatus> status() {
        return call(entry -> port(entry, EntityActions::status).status(actor));
    }

    public CompletableFuture<BlockPlaceResult> place(BlockPlaceRequest request) {
        return call(entry -> port(entry, EntityActions::placement, EntityCapability.PLACE)
                .place(actor, request));
    }

    public CompletableFuture<BlockInteractResult> interact(BlockInteractRequest request) {
        return call(entry -> port(entry, EntityActions::interaction, EntityCapability.USE)
                .interact(actor, request));
    }

    public CompletableFuture<CraftResult> craft(CraftRequest request) {
        return call(entry -> port(entry, EntityActions::craft, EntityCapability.INVENTORY)
                .craft(actor, request));
    }

    public CompletableFuture<ContainerTransferResult> transfer(ContainerTransferRequest request) {
        return call(entry -> port(entry, EntityActions::transfer, EntityCapability.INVENTORY)
                .transfer(actor, request));
    }

    public CompletableFuture<MachineOpResult> operate(MachineOpRequest request) {
        return call(entry -> port(entry, EntityActions::machine, EntityCapability.INVENTORY)
                .operate(actor, request));
    }

    public CompletableFuture<ActionResult> use(ItemUseTarget target, int holdTicks) {
        return call(entry -> port(entry, EntityActions::itemUse, EntityCapability.USE, EntityCapability.INVENTORY)
                .use(actor, target, holdTicks));
    }

    /** A missing hold handler is a valid answer to the read-only capability check. */
    public CompletableFuture<ItemHoldState> itemHold() {
        return call(entry -> {
            if (!entry.permits(EntityCapability.USE) || !entry.permits(EntityCapability.INVENTORY)) {
                return CompletableFuture.completedFuture(ItemHoldState.UNSUPPORTED);
            }
            return entry.provider().actions(entry.body().id()).flatMap(EntityActions::itemHold)
                    .map(port -> port.current(actor))
                    .orElseGet(() -> CompletableFuture.completedFuture(ItemHoldState.UNSUPPORTED));
        });
    }

    /** Single-call use and inventory access alone do not imply support for an item hold. */
    private static EntityItemHoldPort requireItemHold(EntityActors.Entry entry) {
        entry.require(EntityCapability.USE);
        entry.require(EntityCapability.INVENTORY);
        return entry.handlers().itemHold().orElseThrow(() -> new ToolException(ToolError.UNSUPPORTED_ACTOR,
                "this carrier cannot sustain item use across calls"));
    }

    public CompletableFuture<ItemHoldState> startItemHold() {
        return call(entry -> requireItemHold(entry).start(actor));
    }

    public CompletableFuture<ItemHoldState> endItemHold(String sessionId, boolean release) {
        return call(entry -> {
            if (sessionId == null || sessionId.isBlank()) {
                throw new ToolException(ToolError.INVALID_ARGS, "ending a held use requires its sessionId");
            }
            return requireItemHold(entry).end(actor, sessionId, release);
        });
    }

    public CompletableFuture<ActionResult> useOn(String entityId) {
        return call(entry -> port(entry, EntityActions::entityUse, EntityCapability.USE)
                .useOn(actor, entityId));
    }

    public void drive(BodyInput input) {
        port(EntityActors.authorized(actor), EntityActions::input, EntityCapability.MOVE).drive(actor, input);
    }

    public void releaseInput() {
        port(EntityActors.authorized(actor), EntityActions::input, EntityCapability.MOVE).release(actor);
    }

    public Optional<BodyInput> heldInput() {
        return port(EntityActors.authorized(actor), EntityActions::input, EntityCapability.MOVE).current(actor);
    }

    public void bindAppearance(AppearanceId appearance) {
        port(EntityActors.authorized(actor), EntityActions::appearance).bind(actor, appearance);
    }

    public void clearAppearance() {
        port(EntityActors.authorized(actor), EntityActions::appearance).clear(actor);
    }

    public Optional<AppearanceId> appearance() {
        return port(EntityActors.authorized(actor), EntityActions::appearance).current(actor);
    }

    public CompletableFuture<BodyRoute> plan(ActorPosition target, RouteOptions options) {
        return call(entry -> port(entry, BodyActions::routes, EntityCapability.MOVE)
                .plan(actor, target, options));
    }

    public CompletableFuture<Void> follow(BodyRoute route, RouteOptions options) {
        return call(entry -> port(entry, BodyActions::routes, EntityCapability.MOVE)
                .follow(actor, route, options));
    }

    public Optional<BodyRoutePort.Progress> routeProgress() {
        return port(EntityActors.authorized(actor), BodyActions::routes, EntityCapability.MOVE).current(actor);
    }

    public boolean cancelRoute() {
        return port(EntityActors.authorized(actor), BodyActions::routes, EntityCapability.MOVE).cancel(actor);
    }

    private static MoveOptions movementFor(EntityActor body, MoveOptions request) {
        if (ServerBodyAutonomyCeiling.current().permits(BodyAutonomy.CHEAT)) {
            return request;
        }
        var nativeModes = body.nativeMovementModes();
        if (request.mode() == MoveMode.WALK) {
            return request;
        }
        if (request.mode() == MoveMode.ANY) {
            // Prefer the carrier's own way; otherwise walk, which the platform can always drive. Never a mode nobody
            // is allowed to use, and never a silent choice of the one that skips the world.
            for (MoveMode mode : MoveMode.values()) {
                if (mode != MoveMode.ANY && nativeModes.contains(mode)) {
                    return new MoveOptions(mode, request.arriveRadius());
                }
            }
            return new MoveOptions(MoveMode.WALK, request.arriveRadius());
        }
        if (nativeModes.contains(request.mode())) {
            return request;
        }
        throw BodyFailure.AUTONOMY_DENIED.exception();
    }
}
