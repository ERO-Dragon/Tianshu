package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.lab.LabModuleRegistration;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActionResult;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityProvider;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.MoveResult;
import com.rheinmetal.tianshu.api.entity.ScanRequest;
import com.rheinmetal.tianshu.api.entity.ScanResult;
import com.rheinmetal.tianshu.api.game.InventoryEntry;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An in-memory agent body a module owns, so the body tools can be exercised without a world.
 *
 * <p>This is the shape the platform is built for: a module registers a provider, the provider owns its bodies, and
 * {@link EntityProvider#checkAccess} decides who may command them. Nothing here impersonates a player and no
 * permission is relaxed — the owner simply is the caller.</p>
 *
 * <p>One of the two bodies carries storage of its own, because that is the case the platform has to serve for every
 * provider and not only for its own carriers: a listing of what is inside, and one item read out of it. Neither goes
 * near a vanilla container.</p>
 */
final class AcceptanceBodies implements EntityProvider {

    static final String OWNER = "lab";
    static final String BODY_ID = "lab:acceptance-body";
    /** The same kind of body, but with storage the module answers for itself. */
    static final String BAG_BODY_ID = "lab:acceptance-carrier";
    static final String BAG_ITEM_ID = "minecraft:iron_pickaxe";
    /** Uses left in {@link #BAG_ITEM_ID}; a number a caller can tell apart from an unread stack. */
    static final int BAG_REMAINING_USES = 238;

    private final String ownerId;
    private final List<String> looks = new CopyOnWriteArrayList<>();

    /**
     * @param ownerId who may command the body. The platform resolves a client call to the real local player, so the
     *                bench passes that player's id here instead of a made-up name.
     */
    AcceptanceBodies(String ownerId) {
        this.ownerId = ownerId == null || ownerId.isBlank() ? OWNER : ownerId;
    }

    List<String> looks() {
        return List.copyOf(looks);
    }

    @Override
    public Optional<EntityActor> resolve(String bodyId) {
        if (BODY_ID.equals(bodyId)) {
            return Optional.of(body(BODY_ID, EnumSet.of(EntityCapability.LOOK, EntityCapability.MOVE)));
        }
        if (BAG_BODY_ID.equals(bodyId)) {
            return Optional.of(body(BAG_BODY_ID, EnumSet.of(EntityCapability.LOOK, EntityCapability.MOVE,
                    EntityCapability.INVENTORY)));
        }
        return Optional.empty();
    }

    @Override
    public Optional<EntityActions> actions(String bodyId) {
        if (BODY_ID.equals(bodyId)) {
            return Optional.of(actions(false));
        }
        return BAG_BODY_ID.equals(bodyId) ? Optional.of(actions(true)) : Optional.empty();
    }

    /** Only the body itself, or the module that registered it, may command it. */
    @Override
    public Optional<ToolException> checkAccess(ToolCaller caller, String bodyId) {
        if (!BODY_ID.equals(bodyId) && !BAG_BODY_ID.equals(bodyId)) {
            return Optional.empty();
        }
        String actor = ActorRef.of(caller).id();
        if (BODY_ID.equals(actor) || ownerId.equals(actor) || OWNER.equals(actor)) {
            return Optional.empty();
        }
        return Optional.of(new ToolException(ToolError.NO_PERMISSION,
                "body " + bodyId + " belongs to " + OWNER + " (caller=" + actor + ", kind=" + caller.kind() + ")"));
    }

    private EntityActor body(String id, Set<EntityCapability> capabilities) {
        return new EntityActor() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String ownerModule() {
                return LabModuleRegistration.MOD_ID;
            }

            @Override
            public boolean operator() {
                // A body tool that writes the world needs an operator body; the body being an agent's own is what
                // makes that legitimate, and it is what the earlier NO_PERMISSION was about.
                return true;
            }

            @Override
            public ActorPosition position() {
                return new ActorPosition("minecraft:overworld", 0.5, 64.0, 0.5);
            }

            @Override
            public Set<EntityCapability> capabilities() {
                return capabilities;
            }
        };
    }

    /**
     * The carrier's ports.
     *
     * <p>{@code withBag} is the difference the platform cares about: a provider that reports its slots has to answer for
     * them too, so this one supplies the listing and the single-item read together. Both are the module's own data — no
     * vanilla container stands behind them, which is exactly why the platform cannot read them on its own.</p>
     */
    private EntityActions actions(boolean withBag) {
        return new EntityActions() {
            @Override
            public Optional<EntityMotionPort> motion() {
                return Optional.of(new EntityMotionPort() {
                    @Override
                    public CompletableFuture<MoveResult> move(ActorRef actor, ActorPosition target, MoveOptions options) {
                        return CompletableFuture.completedFuture(
                                new MoveResult(ActionOutcome.DONE, target, "moved to " + target));
                    }

                    @Override
                    public CompletableFuture<ActionResult> look(ActorRef actor, ActorPosition target) {
                        looks.add(target.toString());
                        return CompletableFuture.completedFuture(ActionResult.done("looked at " + target));
                    }
                });
            }

            @Override
            public Optional<EntityQueryPort> query() {
                if (!withBag) {
                    return Optional.empty();
                }
                return Optional.of(new EntityQueryPort() {
                    @Override
                    public CompletableFuture<ScanResult> scan(ActorRef actor, ScanRequest request) {
                        return CompletableFuture.completedFuture(new ScanResult(List.of(), List.of()));
                    }

                    @Override
                    public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
                        return CompletableFuture.completedFuture(new InventorySnapshot(0,
                                List.of(new InventoryEntry(ItemSlot.of(0), BAG_ITEM_ID, 1)),
                                List.of(),
                                List.of()));
                    }
                });
            }

            @Override
            public Optional<ItemInspectPort> itemInspect() {
                if (!withBag) {
                    return Optional.empty();
                }
                return Optional.of((actor, request) -> CompletableFuture.completedFuture(read(request)));
            }
        };
    }

    private static ItemInspectResult read(ItemInspectRequest request) {
        if (!ItemSlot.of(0).equals(request.at())) {
            return ItemInspectResult.failure(request.at(), "the slot is empty");
        }
        return new ItemInspectResult(ItemSlot.of(0), BAG_ITEM_ID, 1, 1, true, 12, 250, BAG_REMAINING_USES,
                "", List.of(), List.of(), "read");
    }
}
