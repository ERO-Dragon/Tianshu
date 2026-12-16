package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.BodyRoutePort;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.mojang.authlib.GameProfile;
import net.minecraft.world.entity.player.Player;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.BodyController;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import com.rheinmetal.tianshu.api.IdSegments;
import com.rheinmetal.tianshu.api.ModIdentity;
import java.util.concurrent.CompletableFuture;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActions;
import com.rheinmetal.tianshu.api.entity.EntityProvider;
import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The server-side agent bodies of this adapter. The registry owns the carriers and their inventories; the platform
 * only sees {@link EntityActor} snapshots through {@link #resolve(String)}.
 *
 * <p>Bodies and their inventories are saved by {@link BodyPersistence}; without a running server they are memory
 * state only. A removed entity makes its body disappear rather than turning into a still body.</p>
 */
public final class BodyRegistry implements EntityProvider, EntitySpawnPort {

    private static final int INVENTORY_SIZE = 36;

    private final Map<UUID, BodyState> bodies = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Integer> activeSlots = new LinkedHashMap<>();
    private final Map<UUID, EntityAccess> accessPolicies = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> trusted = new LinkedHashMap<>();
    private final Map<UUID, EnumMap<EntitySlot, ItemStack>> equipment = new LinkedHashMap<>();
    /** Held keys per player body: a pressed key belongs to the body, not to the call that pressed it. */
    /**
     * Inputs a driver is holding, each with the tick it stops counting.
     *
     * <p>Held input is a per-tick assertion, not a latch: a driver that disappears — a module stopped, a client
     * dropped — cannot keep a body walking, so a hold expires unless it is renewed.</p>
     */
    private final Map<UUID, HeldInput> heldInputs = new LinkedHashMap<>();

    /** Routes a steered body is walking; a body walks at most one at a time. */
    private final Map<UUID, RouteRun> routeRuns = new LinkedHashMap<>();
    /**
     * The player-typed bodies, kept as their own list.
     *
     * <p>They are the only bodies the platform ticks itself, and doing that means touching the whole registry: a
     * copy of every body, every tick, so that zero of them can be visited. This list is maintained where the table is
     * and is empty in a world with no player-typed body, which is the common case.</p>
     */
    private final java.util.Set<UUID> playerBodies = new java.util.LinkedHashSet<>();

    /** How long one held input survives without being renewed: two seconds, longer than any tick hiccup. */
    private static final int INPUT_LEASE_TICKS = 40;

    private record HeldInput(com.rheinmetal.tianshu.api.entity.BodyInput input, long expiresAtTick) {
    }
    /** Degrees per tick a held turn axis asks for; the api leaves the rate to the adapter. */
    private static final float TURN_DEGREES_PER_TICK = 15.0F;
    /** How long a route may go without reaching a node or moving at all before it is called stuck. */
    private static final int ROUTE_STALL_TICKS = 60;
    /** How fast a mob body walks a route: the move control takes a speed multiplier, one is the type's own pace. */
    private static final double MOB_WALK_SPEED = 1.0D;
    /** How many nodes a caller-built route may carry, and how far from the body they may reach. */
    private static final int ROUTE_MAX_NODES = 4096;
    private static final double ROUTE_MAX_REACH = 512.0D;
    private final MinecraftServer server;
    private final ActionPlayerFactory actionPlayers;
    private final PlayerPayloadSender payloads;
    private final EntityActions actions;
    private final BodyPersistence persistence = new BodyPersistence();

    public BodyPersistence persistence() {
        return persistence;
    }

    public BodyRegistry(MinecraftServer server, ActionPlayerFactory actionPlayers,
                        com.rheinmetal.tianshu.mc.tool.BlockStorageProbe probe) {
        this(server, actionPlayers, probe, PlayerPayloadSender.NONE);
    }

    /** The server this registry belongs to; a carrier-less body resolves its level through this. */
    MinecraftServer server() {
        return server;
    }

    public BodyRegistry(MinecraftServer server, ActionPlayerFactory actionPlayers,
                        com.rheinmetal.tianshu.mc.tool.BlockStorageProbe probe,
                        PlayerPayloadSender payloads) {
        this.server = server;
        this.actionPlayers = actionPlayers;
        this.actions = new CarrierActions(server, this, probe);
        this.payloads = payloads == null ? PlayerPayloadSender.NONE : payloads;
    }

    /** The body's active main slot, or -1 when nothing is equipped. */
    public int activeSlot(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return -1;
        }
        return activeSlots.getOrDefault(id, -1);
    }

    /** Sets the active main slot; {@code slot=-1} clears it. Returns false when the body is not live. */
    public boolean setActiveSlot(String bodyId, int slot) {
        UUID id = parse(bodyId);
        if (id == null || !bodies.containsKey(id) || slot < -1 || slot >= INVENTORY_SIZE) {
            return false;
        }
        if (slot < 0) {
            activeSlots.remove(id);
        } else {
            activeSlots.put(id, slot);
        }
        return true;
    }

    /** The access policy of a body; a live body defaults to owner-only. */
    public EntityAccess access(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return EntityAccess.OWNER;
        }
        return accessPolicies.getOrDefault(id, EntityAccess.OWNER);
    }

    /** Sets the policy; owner is the default, so it is stored as "no entry". Returns false for an unknown body. */
    public boolean setAccess(String bodyId, EntityAccess access) {
        UUID id = parse(bodyId);
        if (id == null || !bodies.containsKey(id) || access == null) {
            return false;
        }
        if (access == EntityAccess.OWNER) {
            accessPolicies.remove(id);
        } else {
            accessPolicies.put(id, access);
        }
        return true;
    }

    /** The players the owner trusted for this body. */
    public Set<UUID> trusted(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return Set.of();
        }
        return Set.copyOf(trusted.getOrDefault(id, Set.of()));
    }

    public boolean trust(String bodyId, UUID player) {
        UUID id = parse(bodyId);
        if (id == null || !bodies.containsKey(id) || player == null) {
            return false;
        }
        trusted.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(player);
        return true;
    }

    public boolean untrust(String bodyId, UUID player) {
        UUID id = parse(bodyId);
        if (id == null || player == null) {
            return false;
        }
        Set<UUID> players = trusted.get(id);
        if (players == null) {
            return true;
        }
        players.remove(player);
        if (players.isEmpty()) {
            trusted.remove(id);
        }
        return true;
    }

    /** Direct player calls use the world's access settings. Module calls check their controller in EntityActors. */
    @Override
    public Optional<ToolException> checkAccess(ToolCaller caller, String bodyId) {
        if (caller == null || caller.kind() != ToolCaller.Kind.PLAYER) {
            return Optional.empty();
        }
        return callOnServer(() -> playerAccess(caller, bodyId));
    }

    private Optional<ToolException> playerAccess(ToolCaller caller, String bodyId) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null) {
            return Optional.of(BodyFailure.BODY_REQUIRED.exception());
        }
        UUID callerId = parse(caller.id());
        if (callerId != null && callerId.equals(state.owner())) {
            return Optional.empty();
        }
        EntityAccess policy = accessPolicies.getOrDefault(id, EntityAccess.OWNER);
        if (policy == EntityAccess.OPEN) {
            return Optional.empty();
        }
        if (policy == EntityAccess.TRUSTED && callerId != null
                && trusted.getOrDefault(id, Set.of()).contains(callerId)) {
            return Optional.empty();
        }
        return Optional.of(BodyFailure.PLAYER_DENIED.exception());
    }

    public EntityActor spawn(ServerPlayer owner, BodyKind kind) {
        return spawn(ModIdentity.MOD_ID, owner.getUUID(), owner.hasPermissions(2),
                BodyCarriers.resolve(ModIdentity.MOD_ID, kind.token()), owner.serverLevel(),
                owner.position(), owner.getYRot(), owner.getXRot());
    }

    @Override
    public CompletableFuture<EntityActor> spawn(String moduleId, String kind, ActorPosition position) {
        return spawn(new BodyController(moduleId, null), kind, position);
    }

    @Override
    public CompletableFuture<EntityActor> spawn(BodyController controller, String kind,
            ActorPosition position) {
        return CompletableFuture.supplyAsync(() -> {
            String moduleId = controller.moduleId();
            IdSegments.require(moduleId, "body", "owner module");
            BodyCarriers.Carrier carrier = BodyCarriers.resolve(moduleId, kind);
            var dimension = ResourceLocation.tryParse(position.dimension());
            var level = dimension == null ? null : server.getLevel(ResourceKey.create(
                    Registries.DIMENSION, dimension));
            if (level == null) {
                throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
            }
            return spawn(moduleId, controller.playerId(), false, carrier, level,
                    new Vec3(position.x(), position.y(), position.z()), 0, 0);
        }, server);
    }

    /**
     * Takes every body this module owns out of the world, on the server thread.
     *
     * <p>Called while a module stops, which may happen off the server thread (a client disconnect tears the runtime
     * down), so the work is handed to the server instead of blocking the caller. The bodies are discarded rather than
     * killed, for the same reason a module's own release discards them: withdrawing one's NPC is not a player death.</p>
     */
    @Override
    public void withdrawAll(String moduleId) {
        if (moduleId == null || moduleId.isBlank()) {
            return;
        }
        Runnable withdraw = () -> {
            for (BodyState state : List.copyOf(bodies.values())) {
                if (!moduleId.equals(state.ownerModule())) {
                    continue;
                }
                // The same teardown a module's own release uses, so a player body leaves through the player list here
                // too instead of this loop needing its own copy of the rule.
                despawn(state.id().toString());
            }
        };
        if (server.isSameThread()) {
            withdraw.run();
        } else {
            server.execute(withdraw);
        }
    }

    @Override
    public CompletableFuture<Void> release(String moduleId, String bodyId) {
        return release(new BodyController(moduleId, null), bodyId);
    }

    @Override
    public CompletableFuture<Void> release(BodyController controller, String bodyId) {
        return CompletableFuture.supplyAsync(() -> {
            UUID id = parse(bodyId);
            BodyState state = id == null ? null : bodies.get(id);
            if (state == null) {
                throw BodyFailure.BODY_REQUIRED.exception();
            }
            var refusal = controller.refusal(state.ownerModule(), state.owner());
            if (refusal.isPresent()) {
                throw refusal.get();
            }
            // One teardown path: despawn already knows that a player body leaves through the player list, and a
            // second copy here is how that rule got missed the first time.
            despawn(bodyId);
            return null;
        }, server);
    }

    private EntityActor spawn(String ownerModule, UUID playerOwner, boolean operator, BodyCarriers.Carrier carrier,
                              ServerLevel level, Vec3 at, float yaw, float pitch) {
        BodyKind kind = carrier.kind();
        // A player body's identity is its entity UUID, so the id has to exist before the entity does.
        UUID playerBodyId = kind == BodyKind.HUMAN ? UUID.randomUUID() : null;
        if (kind == BodyKind.MARKER) {
            // A marker is a name, a place and an owner, and nothing else: it has no capabilities, so there is nothing
            // an entity could be asked to do, and nobody could see or touch it. Keeping a record without an entity is
            // the whole of the kind.
            BodyState marker = new BodyState(UUID.randomUUID(), kind, "", null, playerOwner, ownerModule, operator,
                    null, level.dimension().location().toString(), new Vec3(at.x, at.y, at.z));
            bodies.put(marker.id(), marker);
            return view(marker);
        }
        Entity entity = switch (kind) {
            case MARKER -> throw new IllegalStateException("markers are recorded before an entity is chosen");
            case CUSTOM -> {
                WalkerBody walker = carrier.type().create(level);
                if (walker == null) {
                    throw BodyFailure.SPAWN_FAILED.exception();
                }
                yield walker;
            }
            case HUMAN -> PlayerBodies.create(server, level, PlayerBodies.profile(playerBodyId));
        };
        // The spawn point names a block, and a block is not a surface: standing on the middle of the block puts a
        // body inside the ground on a slab and half a block up in the air over a stair. The surface is the top of the
        // collision shape that is actually there.
        entity.moveTo(at.x, at.y, at.z, yaw, pitch);
        standOnTop(level, entity);
        if (entity instanceof net.minecraft.world.entity.Mob mob) {
            // A body is an NPC the world keeps, not a mob that wandered in: nothing about distance or idleness may
            // decide it stops existing. This is what a maid-style carrier does, and it is also the only thing that
            // keeps vanilla's despawn pass from touching a body while it stands still.
            mob.setPersistenceRequired();
        }
        if (entity instanceof net.minecraft.server.level.ServerPlayer player) {
            // The player list owns a player body: joining it also puts the entity in the level, so adding the entity
            // again would duplicate it.
            PlayerBodies.join(server, player);
        } else if (!level.addFreshEntity(entity)) {
            throw BodyFailure.SPAWN_FAILED.exception();
        }
        boolean holdsItems = carrier.spec() == null
                || carrier.spec().capabilities().contains(com.rheinmetal.tianshu.api.entity.EntityCapability.INVENTORY);
        Container inventory = switch (kind) {
            case MARKER -> null;
            // One source of truth for a player body: the player's own inventory, not a copy beside it.
            case HUMAN -> ((net.minecraft.server.level.ServerPlayer) entity).getInventory();
            // A declaration that leaves INVENTORY out says the body has nowhere to put things; giving it a
            // container anyway would make every inventory tool ask a body that cannot answer.
            default -> holdsItems ? new SimpleContainer(INVENTORY_SIZE) : null;
        };
        BodyState state = new BodyState(entity.getUUID(), kind, carrierTokenOf(entity), inventory, playerOwner,
                ownerModule, operator, entity, level.dimension().location().toString(), entity.position());
        if (carrier.spec() != null) {
            state.declareCapabilities(carrier.spec().capabilities());
            applyDeclaredHealth(entity, carrier.spec().maxHealth(), false);
        }
        bodies.put(state.id(), state);
        rememberPlayerBody(state);
        return view(state);
    }

    /**
     * Gives a declared body the hit points its declaration asked for.
     *
     * <p>Set through the vanilla attribute rather than a field of our own, so damage, healing, death and everything that
     * reads health see one number. Only a living carrier has the attribute; anything else keeps whatever it was built
     * with.</p>
     */
    private static void applyDeclaredHealth(Entity entity, float maxHealth, boolean keepCurrent) {
        if (!(entity instanceof net.minecraft.world.entity.LivingEntity living)) {
            return;
        }
        var attribute = living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        if (attribute == null) {
            return;
        }
        attribute.setBaseValue(maxHealth);
        // A freshly spawned body starts at full; a restored one keeps the damage it had, clipped to the new
        // maximum so lowering a declaration cannot leave a body above its own ceiling.
        living.setHealth(keepCurrent ? Math.min(living.getHealth(), maxHealth) : maxHealth);
    }

    /** Registry id shared by the saved record and its live entity. */
    private static String carrierTokenOf(Entity entity) {
        ResourceLocation key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return key == null ? "" : key.toString();
    }

    /** Removes the carrier from the world; returns false when the id is not a live body. */
    public boolean despawn(String bodyId) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null) {
            return false;
        }
        if (state.loaded()) {
            if (state.entity() instanceof net.minecraft.server.level.ServerPlayer player) {
                // A player body leaves through the player list, which is also what writes its save; discarding the
                // entity instead would orphan the playerdata file.
                PlayerBodies.release(server, player);
            } else {
                state.entity().discard();
            }
        }
        forget(state.id());
        return true;
    }

    /** Drops every trace of one body: the record and the per-body tables that belong to it. */
    private void forget(UUID id) {
        bodies.remove(id);
        playerBodies.remove(id);
        activeSlots.remove(id);
        accessPolicies.remove(id);
        trusted.remove(id);
        equipment.remove(id);
        heldInputs.remove(id);
        // A route outlives nothing: keeping it would leave the whole node list of a body that no longer exists.
        routeRuns.remove(id);
    }

    @Override
    public List<EntityActor> all() {
        List<EntityActor> views = new ArrayList<>();
        for (BodyState state : bodies.values()) {
            if (state.present()) {
                views.add(view(state));
            }
        }
        return List.copyOf(views);
    }

    /** Every body's full state, loaded or not; the persistence layer reads inventories from here. */
    public List<BodyState> states() {
        return List.copyOf(bodies.values());
    }


    /**
     * Plans a route for a steered body.
     *
     * <p>The search is ours ({@link BodyPathfinder}), not {@code PathNavigation}: it answers in blocks and steps, is
     * bounded, and knows about doors, thin walkable floors and the hazards it must not walk a body into. Nothing in the
     * world is created to describe the body — a player body is described by its own position and size.</p>
     */
    public java.util.concurrent.CompletableFuture<com.rheinmetal.tianshu.api.entity.BodyRoute> planRoute(
            String bodyId, com.rheinmetal.tianshu.api.entity.ActorPosition target,
            com.rheinmetal.tianshu.api.entity.RouteOptions options) {
        return supplyOnServer(() -> planRouteOnServer(bodyId, target, options));
    }

    /**
     * Plans a route; for callers already on the server thread.
     *
     * <p>The public entry points hop to the server because their callers come from anywhere. A tick action is already
     * there, and hopping again is not a no-op: a queued task cannot run while the thread that queued it waits, which is
     * how a walk turns into a frozen server.</p>
     */
    com.rheinmetal.tianshu.api.entity.BodyRoute planRouteOnServer(String bodyId,
            com.rheinmetal.tianshu.api.entity.ActorPosition target,
            com.rheinmetal.tianshu.api.entity.RouteOptions options) {
        BodyState state = bodyId == null ? null : bodies.get(parse(bodyId));
        if (state == null || !state.loaded()) {
            throw BodyFailure.BODY_REQUIRED.exception();
        }
        ServerLevel level = levelOf(state);
        if (level == null || !level.dimension().location().toString().equals(target.dimension())) {
            throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
        }
        List<com.rheinmetal.tianshu.api.entity.BodyRoute.RouteNode> nodes = BodyPathfinder.find(level,
                state.position(), new net.minecraft.world.phys.Vec3(target.x(), target.y(), target.z()),
                options == null ? com.rheinmetal.tianshu.api.entity.RouteOptions.DEFAULT : options);
        if (nodes.isEmpty()) {
            throw BodyFailure.WRONG_TARGET.exception();
        }
        return new com.rheinmetal.tianshu.api.entity.BodyRoute(target.dimension(), nodes);
    }

    /** Starts walking a route on the tick loop. */
    public java.util.concurrent.CompletableFuture<Void> followRoute(ActorRef actor,
            com.rheinmetal.tianshu.api.entity.BodyRoute route,
            com.rheinmetal.tianshu.api.entity.RouteOptions options) {
        return runOnServer(() -> followRouteOnServer(actor, route, options));
    }

    /** Starts walking a route; for callers already on the server thread. */
    RouteRun followRouteOnServer(ActorRef actor, com.rheinmetal.tianshu.api.entity.BodyRoute route,
                             com.rheinmetal.tianshu.api.entity.RouteOptions options) {
        BodyState state = state(actor.id()).orElse(null);
        if (state == null || !state.loaded()) {
            throw BodyFailure.BODY_REQUIRED.exception();
        }
        if (state.kind() != BodyKind.HUMAN && !(state.entity() instanceof net.minecraft.world.entity.Mob)) {
            // Planning is data any mover can read; walking one needs a body the platform can push along it. A player
            // body is pushed with input and a mob body through its move control, so both qualify — a marker has no
            // carrier at all, which is the case this still refuses.
            throw BodyFailure.ROUTE_UNSUPPORTED.exception();
        }
        // A caller may hand us a route of its own. It still has to be a route: a list long enough to pin the body in the
        // registry, or nodes on the other side of the world, is not something a body can walk and not something we keep.
        if (route == null || route.nodes().size() > ROUTE_MAX_NODES) {
            throw BodyFailure.WRONG_TARGET.exception();
        }
        if (!route.dimension().equals(state.level().dimension().location().toString())) {
            throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
        }
        var here = state.position();
        for (var node : route.nodes()) {
            boolean beside = Math.abs(node.x() - here.x()) <= ROUTE_MAX_REACH
                    && Math.abs(node.z() - here.z()) <= ROUTE_MAX_REACH
                    && Math.abs(node.y() - here.y()) <= ROUTE_MAX_REACH;
            if (!beside) {
                throw BodyFailure.WRONG_TARGET.exception();
            }
        }
        RouteRun run = new RouteRun(actor, route, options);
        routeRuns.put(state.id(), run);
        return run;
    }

    /** Where a body has got to on its route, if it is walking one. */
    public java.util.Optional<com.rheinmetal.tianshu.api.entity.BodyRoutePort.Progress> routeProgress(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return java.util.Optional.empty();
        }
        // The map belongs to the server thread; reading it from one is how a caller outside the tick sees a whole
        // progress value rather than half of a replaced one.
        return callOnServer(() -> routeProgressOnServer(id));
    }

    /**
     * Runs one piece of registry work on the server thread, from wherever it was asked for.
     *
     * <p>A queued task cannot run while the thread that queued it parks waiting for it, so a caller that is already on
     * the server thread (a tick action, a gametest, a tool invoked in turn) has to run inline instead of hopping.</p>
     */
    private <T> java.util.concurrent.CompletableFuture<T> supplyOnServer(java.util.function.Supplier<T> work) {
        if (server.isSameThread()) {
            try {
                return java.util.concurrent.CompletableFuture.completedFuture(work.get());
            } catch (RuntimeException failure) {
                return java.util.concurrent.CompletableFuture.failedFuture(failure);
            }
        }
        return server.submit(work);
    }

    private java.util.concurrent.CompletableFuture<Void> runOnServer(Runnable work) {
        if (server.isSameThread()) {
            try {
                work.run();
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            } catch (RuntimeException failure) {
                return java.util.concurrent.CompletableFuture.failedFuture(failure);
            }
        }
        return server.submit(work);
    }

    <T> T callOnServer(java.util.function.Supplier<T> work) {
        if (server.isSameThread()) {
            return work.get();
        }
        return server.submit(work).join();
    }
    /** Route progress; for callers already on the server thread. */
    java.util.Optional<com.rheinmetal.tianshu.api.entity.BodyRoutePort.Progress> routeProgressOnServer(UUID id) {
        return java.util.Optional.ofNullable(routeRuns.get(id)).map(RouteRun::progress);
    }

    /** Stops a route and lets go of the keys it was holding. */
    public boolean cancelRoute(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return false;
        }
        // Cancelling touches the body's held input, which is a game object: it happens on the server thread.
        return callOnServer(() -> cancelRouteOnServer(bodyId, id));
    }

    /** Stops a route; for callers already on the server thread. */
    private boolean cancelRouteOnServer(String bodyId, UUID id) {
        if (routeRuns.remove(id) == null) {
            return false;
        }
        releaseInput(bodyId);
        return true;
    }

    /** A pending move observes and releases only the run it started. */
    BodyRoutePort.Status moveStatus(UUID id, RouteRun run) {
        return routeRuns.get(id) == run ? run.status : BodyRoutePort.Status.CANCELLED;
    }

    void stopPendingMove(UUID id, RouteRun run) {
        if (moveStatus(id, run) == BodyRoutePort.Status.FOLLOWING) {
            cancelRouteOnServer(run.actor.id(), id);
        }
    }

    /** One tick of steering for every body walking a route. */
    private void routeTick() {
        if (routeRuns.isEmpty()) {
            return;
        }
        java.util.Iterator<Map.Entry<UUID, RouteRun>> walking = routeRuns.entrySet().iterator();
        while (walking.hasNext()) {
            Map.Entry<UUID, RouteRun> entry = walking.next();
            BodyState state = bodies.get(entry.getKey());
            RouteRun run = entry.getValue();
            if (run.status != com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FOLLOWING) {
                // A finished route stays readable until it is replaced or cleared: "what happened" is part of the
                // answer, and a status nobody can observe is a status nobody can act on.
                continue;
            }
            Entity carrier = state == null ? null : state.entity();
            if (carrier == null || !carrier.isAlive()) {
                run.status = com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FAILED;
                continue;
            }
            // Two ways to push a body along a planned route and one set of rules about what the route means: a
            // player body is steered with input, a mob body through its own move control, which walks towards a
            // point without planning anything. Node advancing, arrival and "stuck" below are the same for both.
            ServerPlayer player = carrier instanceof ServerPlayer asPlayer ? asPlayer : null;
            net.minecraft.world.entity.Mob mob =
                    player == null && carrier instanceof net.minecraft.world.entity.Mob asMob ? asMob : null;
            if (player == null && mob == null) {
                run.status = com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FAILED;
                continue;
            }
            if (!carrier.level().dimension().location().toString().equals(run.route.dimension())) {
                run.status = com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FAILED;
                continue;
            }
            while (run.node < run.route.nodes().size()) {
                var reached = run.route.nodes().get(run.node);
                double dx = reached.x() - carrier.getX();
                double dz = reached.z() - carrier.getZ();
                // A node is a place to put the feet, not a column: a body that walked under a balcony has not arrived
                // at the floor above it, and a body still in the wrong storey has not finished the route.
                double dy = reached.y() - carrier.getY();
                // A node names the floor level the feet belong on. Half a block of slack takes a slab or a snow layer;
                // a whole block would let a body stopped under a step count as standing on it.
                if (Math.sqrt(dx * dx + dz * dz) > run.options.tolerance() || Math.abs(dy) > 0.6D) {
                    break;
                }
                run.node++;
            }
            if (run.node >= run.route.nodes().size()) {
                run.status = com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.ARRIVED;
                if (player != null) {
                    press(player, com.rheinmetal.tianshu.api.entity.BodyInput.NEUTRAL);
                } else {
                    mob.getMoveControl().setWantedPosition(carrier.getX(), carrier.getY(), carrier.getZ(), 0.0D);
                }
                continue;
            }
            long now = server.getTickCount();
            double walked = Math.sqrt(Math.pow(carrier.getX() - run.lastX, 2)
                    + Math.pow(carrier.getZ() - run.lastZ, 2));
            if (!run.started) {
                run.started = true;
                run.lastX = carrier.getX();
                run.lastY = carrier.getY();
                run.lastZ = carrier.getZ();
                run.lastProgressTick = now;
            } else if (walked > 0.05D) {
                run.lastX = carrier.getX();
                run.lastY = carrier.getY();
                run.lastZ = carrier.getZ();
                run.lastProgressTick = now;
            } else if (now - run.lastProgressTick > ROUTE_STALL_TICKS) {
                // Nothing moved and no node was reached for three seconds: a wall the plan did not know about, a door
                // that would not open, a body held in place. Say so and let go, instead of pressing forward forever.
                run.status = com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FAILED;
                if (player != null) {
                    press(player, com.rheinmetal.tianshu.api.entity.BodyInput.NEUTRAL);
                } else {
                    mob.getMoveControl().setWantedPosition(carrier.getX(), carrier.getY(), carrier.getZ(), 0.0D);
                }
                continue;
            }
            var node = run.route.nodes().get(run.node);
            if (node.step() == com.rheinmetal.tianshu.api.entity.RouteStep.OPEN
                    && carrier.distanceToSqr(node.x(), node.y(), node.z()) < 6.25D
                    && run.opened.add(run.node)) {
                openDoor(run.actor, node);
            }
            if (mob != null) {
                // The move control walks the body towards the point and turns it; nothing here has to describe a
                // turn or a jump, and the body keeps doing the work inside the game instead of being teleported.
                mob.getMoveControl().setWantedPosition(node.x(), node.y(), node.z(), MOB_WALK_SPEED);
                continue;
            }
            double dx = node.x() - player.getX();
            double dz = node.z() - player.getZ();
            float desired = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float delta = net.minecraft.util.Mth.wrapDegrees(desired - player.getYRot());
            float turn = net.minecraft.util.Mth.clamp(-delta / TURN_DEGREES_PER_TICK, -1.0F, 1.0F);
            boolean facing = Math.abs(delta) < 45.0F;
            // The plan already knows whether this step is a climb; the geometry check stays as the fallback for a
            // caller-built route, which carries coordinates and nothing else.
            boolean jump = run.options.jump() && (node.step() == com.rheinmetal.tianshu.api.entity.RouteStep.JUMP
                    || node.step() == com.rheinmetal.tianshu.api.entity.RouteStep.SWIM
                    || node.y() > player.getY() + 0.6D || player.horizontalCollision || player.isInWater());
            press(player, new com.rheinmetal.tianshu.api.entity.BodyInput(
                    facing ? 1.0F : 0.0F, 0.0F, turn, jump, false, false));
        }
    }
    /**
     * Uses the door a route says to open, the way a player would.
     *
     * <p>Fire and forget: the answer only says whether the block accepted the use, and the walk itself reports whether
     * the body got through. Failing here leaves the body against a closed door, which the route then reports honestly as
     * not arriving instead of pretending the step happened.</p>
     */
    private void openDoor(ActorRef actor, com.rheinmetal.tianshu.api.entity.BodyRoute.RouteNode node) {
        com.rheinmetal.tianshu.api.game.BlockInteractPort port =
                com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts
                        .find(com.rheinmetal.tianshu.api.game.BlockInteractPort.class).orElse(null);
        if (port == null) {
            return;
        }
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(node.x(), node.y(), node.z());
        port.interact(actor,
                new com.rheinmetal.tianshu.api.game.BlockInteractRequest(pos.getX(), pos.getY(), pos.getZ()));
    }
    /** One route a body is walking, with the position it has reached. */
    static final class RouteRun {
        private final ActorRef actor;
        private final com.rheinmetal.tianshu.api.entity.BodyRoute route;
        private final com.rheinmetal.tianshu.api.entity.RouteOptions options;
        private int node;
        /** Nodes whose door this run has already used, so a door is not clicked every tick it is in reach. */
        private final java.util.Set<Integer> opened = new java.util.HashSet<>();
        /**
         * Where the body was when it last made progress, and on which tick.
         *
         * <p>Progress is a node reached or a real move. A route that is neither advancing nor moving is not "walking
         * slowly" — it is stuck, and the caller should be told that instead of watching {@code FOLLOWING} forever.</p>
         */
        private double lastX;
        private double lastY;
        private double lastZ;
        private long lastProgressTick;
        private boolean started;
        private com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status status =
                com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FOLLOWING;

        private RouteRun(ActorRef actor, com.rheinmetal.tianshu.api.entity.BodyRoute route,
                         com.rheinmetal.tianshu.api.entity.RouteOptions options) {
            this.actor = actor;
            this.route = route;
            this.options = options == null ? com.rheinmetal.tianshu.api.entity.RouteOptions.DEFAULT : options;
        }

        private com.rheinmetal.tianshu.api.entity.BodyRoutePort.Progress progress() {
            return new com.rheinmetal.tianshu.api.entity.BodyRoutePort.Progress(route, node, status);
        }
    }

    /**
     * One pass of what the registry does every tick.
     *
     * <p>Named for tests as well as for the host: a test that wants "a second later" should not be able to fake it
     * by calling one half of the loop.</p>
     */
    public void tickForTests() {
        refreshCarriers(server);
    }

    /**
     * Reconciles the records with the world once per server tick.
     *
     * <p>Two transitions matter and neither has a reliable event across loaders: a carrier whose chunk unloads keeps
     * its record but must not keep the entity alive, and a carrier whose chunk comes back has to find its record again.
     * Clearing and rebinding here is what makes a body survive a walk out of the loaded area without losing its owner,
     * inventory or equipment.</p>
     */    public void refreshCarriers(MinecraftServer server) {
        for (BodyState state : List.copyOf(bodies.values())) {
            if (state.loaded()) {
                Entity carrier = state.entity();
                if (carrier == null || carrier.level().isClientSide()) {
                    state.detach();
                }
                continue;
            }
            state.detach();
            Entity found = findCarrier(server, state);
            if (found != null) {
                state.attach(found);
                applyEquipment(state);
                if (state.appearance() != null) {
                    // A body whose carrier came back announces its look again; the observers never saw this entity id.
                    broadcastAppearance(state);
                }
            } else if (state.kind() == BodyKind.HUMAN && server.getPlayerList().getPlayer(state.id()) == null) {
                // Out of the player list without being asked — a kick, or an operator removing it. That is not a
                // death and not a restart: the body goes offline and stays offline until the module recalls it.
                // Logging it straight back in would make kicking it a no-op.
                if (state.shouldBeOnline()) {
                    state.setShouldBeOnline(false);
                }
            }
        }
        routeTick();
        applyHeldInputs();
        tickPlayerBodies();
    }

    /**
     * Ticks the player bodies nobody else ticks.
     *
     * <p>Vanilla drives a player from its network listener: 
     * {@code ServerGamePacketListenerImpl.tick} is the only caller of {@code ServerPlayer.doTick}, so a body whose
     * packets go nowhere would otherwise stand still however much input is pressed. Doing it after the input pass
     * means one tick consumes exactly the input set for that tick, and only bodies with no client are touched — a
     * real player is never double-ticked.</p>
     */
    /** Ticks the platform drove, for tests and for diagnosing a body that will not move. */
    public static long playerBodyTicks;

    private void tickPlayerBodies() {
        // Only the bodies the platform ticks, and nothing at all when there are none: this runs every tick of every
        // world, and the world that never holds a player-typed body should not pay for the ones that do.
        if (playerBodies.isEmpty()) {
            return;
        }
        for (UUID id : List.copyOf(playerBodies)) {
            BodyState state = bodies.get(id);
            if (state == null) {
                playerBodies.remove(id);
                continue;
            }
            if (state.entity() instanceof net.minecraft.server.level.ServerPlayer player && !player.isRemoved()) {
                playerBodyTicks++;
                player.doTick();
            }
        }
    }

    /** Keeps the list of bodies the platform ticks itself in step with the table. */
    private void rememberPlayerBody(BodyState state) {
        if (state.kind() == BodyKind.HUMAN) {
            playerBodies.add(state.id());
        } else {
            playerBodies.remove(state.id());
        }
    }

    /** Presses the keys a player body is holding. Once per tick, for every body that has a driver. */
    private void applyHeldInputs() {
        if (heldInputs.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        java.util.Iterator<Map.Entry<UUID, HeldInput>> drivers = heldInputs.entrySet().iterator();
        while (drivers.hasNext()) {
            Map.Entry<UUID, HeldInput> held = drivers.next();
            BodyState state = bodies.get(held.getKey());
            boolean player = state != null && state.entity() instanceof net.minecraft.server.level.ServerPlayer;
            if (!player || now > held.getValue().expiresAtTick()) {
                // Nobody renewed it: let go, so a vanished driver cannot leave a body walking forever.
                if (player) {
                    press((net.minecraft.server.level.ServerPlayer) state.entity(),
                            com.rheinmetal.tianshu.api.entity.BodyInput.NEUTRAL);
                }
                drivers.remove();
                continue;
            }
            // A body walking a route is driven by the route for as long as that route is following: two drivers writing
            // the same keys every tick would fight, and the later one would win by accident of ordering.
            RouteRun walking = routeRuns.get(held.getKey());
            if (walking != null
                    && walking.status == com.rheinmetal.tianshu.api.entity.BodyRoutePort.Status.FOLLOWING) {
                continue;
            }
            press((net.minecraft.server.level.ServerPlayer) state.entity(), held.getValue().input());
        }
    }

    /**
     * Holds this input for a player body, replacing whatever was held.
     *
     * <p>Only a loaded player body takes input: a mob carrier walks by navigation, and a body that is not in the world
     * has nobody to press keys on.</p>
     *
     * @return false when the id is not a live player body
     */
    public boolean driveInput(String bodyId, com.rheinmetal.tianshu.api.entity.BodyInput input) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || state.kind() != BodyKind.HUMAN || !state.loaded()) {
            return false;
        }
        heldInputs.put(id, new HeldInput(input, server.getTickCount() + INPUT_LEASE_TICKS));
        return true;
    }

    /** Releases every held key; the body then stops under its own physics. */
    public boolean releaseInput(String bodyId) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || state.kind() != BodyKind.HUMAN) {
            return false;
        }
        heldInputs.remove(id);
        if (state.entity() instanceof net.minecraft.server.level.ServerPlayer player) {
            press(player, com.rheinmetal.tianshu.api.entity.BodyInput.NEUTRAL);
        }
        return true;
    }

    /** What a player body is holding right now, or empty when it has no driver. */
    public java.util.Optional<com.rheinmetal.tianshu.api.entity.BodyInput> heldInput(String bodyId) {
        UUID id = parse(bodyId);
        HeldInput held = id == null ? null : heldInputs.get(id);
        return held == null ? java.util.Optional.empty() : java.util.Optional.of(held.input());
    }

    /**
     * Binds an appearance id to a body.
     *
     * <p>Stored with the record rather than with the carrier: an appearance is part of what the body is, so it has to
     * come back with the body after a reload, the way its inventory does.</p>
     *
     * @return false when the id names no body
     */
    public boolean bindAppearance(String bodyId, com.rheinmetal.tianshu.api.entity.AppearanceId appearance) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || state.kind() == BodyKind.MARKER) {
            // A marker has no appearance to bind: the client never receives the entity, so there is nothing to draw.
            return false;
        }
        state.bindAppearance(appearance);
        if (state.loaded()) {
            broadcastAppearance(state);
        }
        return true;
    }

    /** Returns a body to its default look. */
    public boolean clearAppearance(String bodyId) {
        return bindAppearance(bodyId, null);
    }

    /** The appearance bound to a body, or empty when it has none. */
    public java.util.Optional<com.rheinmetal.tianshu.api.entity.AppearanceId> appearance(String bodyId) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        return state == null ? java.util.Optional.empty()
                : java.util.Optional.ofNullable(state.appearance());
    }

    /** Tells every player that can see this body which appearance it is bound to. */
    private void broadcastAppearance(BodyState state) {
        Entity carrier = state.entity();
        if (carrier == null || !(carrier.level() instanceof ServerLevel level)) {
            return;
        }
        payloads.toTracking(carrier, appearancePacket(state, carrier));
    }

    /**
     * The appearance packet for a carrier entity, when it is bound to one.
     *
     * <p>For a viewer that has just started tracking: the broadcast happened before they could see it, and entity ids
     * are per session.</p>
     */
    public java.util.Optional<com.rheinmetal.tianshu.mc.network.AppearancePacket> appearanceFor(Entity carrier) {
        if (carrier == null) {
            return java.util.Optional.empty();
        }
        for (BodyState state : bodies.values()) {
            if (state.appearance() == null || state.entity() != carrier) {
                continue;
            }
            return java.util.Optional.of(appearancePacket(state, carrier));
        }
        return java.util.Optional.empty();
    }

    /** Tells one viewer what one carrier looks like; for a viewer that has just started tracking it. */
    public void sendAppearanceOf(Entity carrier, ServerPlayer viewer) {
        appearanceFor(carrier).ifPresent(packet -> payloads.send(viewer, packet));
    }

    private static com.rheinmetal.tianshu.mc.network.AppearancePacket appearancePacket(BodyState state, Entity carrier) {
        com.rheinmetal.tianshu.api.entity.AppearanceId bound = state.appearance();
        return new com.rheinmetal.tianshu.mc.network.AppearancePacket(
                carrier.getId(), bound == null ? "" : bound.toString());
    }

    /** Turns an input state into the fields the game reads for a player's own movement. */
    private static void press(net.minecraft.server.level.ServerPlayer player,
                              com.rheinmetal.tianshu.api.entity.BodyInput input) {
        player.zza = input.forward();
        player.xxa = input.strafe();
        player.setYRot(player.getYRot() - input.turn() * TURN_DEGREES_PER_TICK);
        player.setShiftKeyDown(input.sneak());
        player.setSprinting(input.sprint());
        if (input.jump() && player.onGround()) {
            player.jumpFromGround();
        }
    }

    /** The level a body belongs to, by its saved dimension; the overworld when the record names none. */

    /**
     * Puts a freshly spawned body on top of whatever occupies its cell.
     *
     * <p>A body spawned from a bare coordinate stands in the middle of a block: sunk into the ground on a slab, or
     * half a block up over a stair, and in both cases the path finder refuses the first move and placement has no
     * effect because the feet are inside a block. The surface is the top of the collision shape that is really there,
     * not the top of the block.</p>
     */
    private static void standOnTop(ServerLevel level, Entity entity) {
        net.minecraft.core.BlockPos base = entity.blockPosition();
        for (int dy = 3; dy >= -1; dy--) {
            net.minecraft.core.BlockPos cell = base.offset(0, dy, 0);
            net.minecraft.world.phys.shapes.VoxelShape shape = level.getBlockState(cell).getCollisionShape(level, cell);
            if (!shape.isEmpty()) {
                double top = cell.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
                // Onto the surface, not "at least on it": a body left hovering above the ground has no path either,
                // because vanilla path finding starts from the node the body stands in and a floating body is in none.
                if (Math.abs(entity.getY() - top) > 1.0E-4D) {
                    entity.moveTo(entity.getX(), top, entity.getZ(), entity.getYRot(), entity.getXRot());
                }
                return;
            }
        }
    }

    private ServerLevel levelOf(BodyState state) {
        String dimensionId = state.dimensionId();
        if (dimensionId.isBlank()) {
            return server.overworld();
        }
        ResourceLocation key = ResourceLocation.tryParse(dimensionId);
        return key == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, key));
    }

    /** The carrier for an unloaded record: same level, same uuid, still the shape the record says. */
    private Entity findCarrier(MinecraftServer server, BodyState state) {
        if (server == null) {
            return null;
        }
        if (state.dimensionId().isBlank()) {
            for (ServerLevel level : server.getAllLevels()) {
                Entity found = level.getEntity(state.id());
                if (matches(state, found)) {
                    return found;
                }
            }
            return null;
        }
        ResourceLocation key =
                ResourceLocation.tryParse(state.dimensionId());
        if (key == null) {
            return null;
        }
        ServerLevel level = server.getLevel(
                ResourceKey.create(Registries.DIMENSION, key));
        if (level == null) {
            return null;
        }
        Entity found = level.getEntity(state.id());
        return matches(state, found) ? found : null;
    }

    static boolean matches(BodyKind kind, String carrierToken, Entity entity) {
        if (entity == null || entity.isRemoved()
                || (!carrierToken.isEmpty() && !carrierToken.equals(carrierTokenOf(entity)))) {
            return false;
        }
        return switch (kind) {
            case MARKER -> entity instanceof Marker;
                        case CUSTOM -> entity instanceof WalkerBody;
            case HUMAN -> entity instanceof net.minecraft.server.level.ServerPlayer;
        };
    }

    private static boolean matches(BodyState state, Entity found) {
        return matches(state.kind(), state.carrierToken(), found);
    }

    /** Puts a body back after a restart; its entity already exists in the world. */
    public void restore(BodyState state, int activeSlot) {
        BodyCarriers.spec(state.carrierToken()).ifPresent(spec -> {
            state.declareCapabilities(spec.capabilities());
            if (state.loaded()) {
                // A record restored beside its own carrier gets the hit points it was declared with, not the default.
                applyDeclaredHealth(state.entity(), spec.maxHealth(), true);
            }
        });
        bodies.put(state.id(), state);
        rememberPlayerBody(state);
        if (state.kind() == BodyKind.HUMAN && state.shouldBeOnline()
                && server.getPlayerList().getPlayer(state.id()) == null) {
            // The saved flag says the body was in the world when the server stopped: log it back in. Anything that
            // takes it out later clears the flag instead, so a kick is not undone by the next load.
            ServerLevel level = levelOf(state);
            if (level != null) {
                state.attach(PlayerBodies.respawn(server, state.id(), level, state.position()));
                applyEquipment(state);
            }
        }
        if (activeSlot >= 0) {
            activeSlots.put(state.id(), activeSlot);
        }
        applyEquipment(state);
    }

    /**
     * Brings a human body back into the world where it stopped.
     *
     * <p>The counterpart of a kick: a body that went offline stays offline, and this is how a module says "come back".
     * A restart needs no call — the saved flag already says the body should be online, and {@link #restore} logs it in
     * while the world loads.</p>
     */
public java.util.concurrent.CompletableFuture<EntityActor> recall(String moduleId, String bodyId) {
        // The future is settled by the work, not beside it: a caller that asks for its body back has to learn when the
        // body is back, and a caller that asks with the wrong module has to be refused before anything happens.
        java.util.concurrent.CompletableFuture<EntityActor> done = new java.util.concurrent.CompletableFuture<>();
        UUID id = parse(bodyId);
        server.execute(() -> {
            try {
                BodyState state = id == null ? null : bodies.get(id);
                if (state == null) {
                    done.completeExceptionally(BodyFailure.BODY_REQUIRED.exception());
                    return;
                }
                if (state.kind() != BodyKind.HUMAN) {
                    done.completeExceptionally(BodyFailure.WRONG_TARGET.exception());
                    return;
                }
                // No module, no body: the ownership check is the whole reason this entry point takes a module.
                if (moduleId == null || moduleId.isBlank()) {
                    done.completeExceptionally(BodyFailure.CONTROLLER_REQUIRED.exception());
                    return;
                }
                if (!moduleId.equals(state.ownerModule())) {
                    done.completeExceptionally(BodyFailure.CONTROLLER_MISMATCH.exception());
                    return;
                }
                if (!state.loaded()) {
                    ServerLevel level = levelOf(state);
                    if (level == null) {
                        done.completeExceptionally(BodyFailure.DIMENSION_UNAVAILABLE.exception());
                        return;
                    }
                    state.setShouldBeOnline(true);
                    Entity player = PlayerBodies.respawn(server, state.id(), level, state.position());
                    state.attach(player);
                    applyEquipment(state);
                    if (state.appearance() != null) {
                        broadcastAppearance(state);
                    }
                }
                done.complete(view(state));
            } catch (RuntimeException failure) {
                done.completeExceptionally(failure);
            }
        });
        return done;
    }
    /** The item equipped on one body slot; empty when nothing is equipped there. */
    public ItemStack equipment(String bodyId, EntitySlot slot) {
        UUID id = parse(bodyId);
        if (id == null || slot == null) {
            return ItemStack.EMPTY;
        }
        EnumMap<EntitySlot, ItemStack> slots = equipment.get(id);
        return slots == null ? ItemStack.EMPTY : slots.getOrDefault(slot, ItemStack.EMPTY);
    }

    /** Replaces one equipment slot; an empty stack clears it. */
    public void setEquipment(String bodyId, EntitySlot slot, ItemStack stack) {
        UUID id = parse(bodyId);
        if (id == null || slot == null || !bodies.containsKey(id)) {
            return;
        }
        if (stack == null || stack.isEmpty()) {
            EnumMap<EntitySlot, ItemStack> slots = equipment.get(id);
            if (slots != null) {
                slots.remove(slot);
                if (slots.isEmpty()) {
                    equipment.remove(id);
                }
            }
            return;
        }
        equipment.computeIfAbsent(id, ignored -> new EnumMap<>(EntitySlot.class)).put(slot, stack.copy());
    }

    /** Pushes every equipment slot onto the carrier entity, so vanilla armour and offhand rules apply. */
    public void applyEquipment(BodyState state) {
        if (!(state.entity() instanceof LivingEntity living)) {
            return;
        }
        for (EntitySlot slot : EntitySlot.values()) {
            living.setItemSlot(mcSlot(slot), equipment(state.id().toString(), slot));
        }
    }

    private static EquipmentSlot mcSlot(EntitySlot slot) {
        return switch (slot) {
            case MAIN_HAND -> EquipmentSlot.MAINHAND;
            case OFF_HAND -> EquipmentSlot.OFFHAND;
            case HEAD -> EquipmentSlot.HEAD;
            case CHEST -> EquipmentSlot.CHEST;
            case LEGS -> EquipmentSlot.LEGS;
            case FEET -> EquipmentSlot.FEET;
        };
    }

    /** Adds items to a body's inventory, stacking first; returns how many fit. */
    public int give(String bodyId, ItemStack stack) {
        UUID id = parse(bodyId);
        if (id == null || stack.isEmpty()) {
            return 0;
        }
        BodyState state = bodies.get(id);
        if (state == null || state.inventory() == null) {
            return 0;
        }
        Container inventory = state.inventory();
        int remaining = stack.getCount();
        for (int slot = 0; slot < INVENTORY_SIZE && remaining > 0; slot++) {
            ItemStack existing = inventory.getItem(slot);
            if (existing.isEmpty()) {
                int put = Math.min(remaining, stack.getMaxStackSize());
                inventory.setItem(slot, stack.copyWithCount(put));
                remaining -= put;
            } else if (ItemStack.isSameItemSameComponents(existing, stack)
                    && existing.getCount() < existing.getMaxStackSize()) {
                int put = Math.min(remaining, existing.getMaxStackSize() - existing.getCount());
                existing.grow(put);
                remaining -= put;
            }
        }
        int added = stack.getCount() - remaining;
        if (added > 0) {
            inventory.setChanged();
        }
        return added;
    }

    /**
     * Handles a carrier death: with {@code keepInventory} the body is kept alive at full health; otherwise its
     * inventory and equipment are dropped at its position and the registry entry is removed.
     *
     * <p>Returns true when the body was kept, which tells the loader hook to cancel the death.</p>
     */
    public boolean onDeath(Entity entity, boolean keepInventory) {
        if (entity == null) {
            return false;
        }
        BodyState state = bodies.get(entity.getUUID());
        if (state == null || state.entity() != entity) {
            return false;
        }
        if (keepInventory) {
            if (entity instanceof LivingEntity living) {
                living.setHealth(living.getMaxHealth());
                living.clearFire();
            }
            return true;
        }
        dropAll(state);
        forget(state.id());
        return false;
    }

    private void dropAll(BodyState state) {
        ServerLevel level = state.level();
        Vec3 at = state.position();
        List<ItemStack> stacks = new ArrayList<>();
        if (state.inventory() != null) {
            for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
                ItemStack stack = state.inventory().getItem(slot);
                if (!stack.isEmpty()) {
                    stacks.add(stack.copy());
                    state.inventory().setItem(slot, ItemStack.EMPTY);
                }
            }
            state.inventory().setChanged();
        }
        if (equipment.containsKey(state.id())) {
            for (EntitySlot slot : EntitySlot.values()) {
                ItemStack stack = equipment(state.id().toString(), slot);
                if (stack != null && !stack.isEmpty()) {
                    stacks.add(stack.copy());
                }
                setEquipment(state.id().toString(), slot, ItemStack.EMPTY);
            }
        }
        applyEquipment(state);
        for (ItemStack stack : stacks) {
            level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(level, at.x, at.y + 0.5D, at.z,
                    stack));
        }
    }

    @Override
    public Optional<EntityActor> resolve(String bodyId) {
        return state(bodyId).map(BodyRegistry::view);
    }

    @Override
    public Optional<EntityActions> actions(String bodyId) {
        if (state(bodyId).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(actions);
    }

    Player actionPlayer(BodyState body) {
        UUID id = body.id();
        var profile = new GameProfile(id, "npc_" + id.toString().replace("-", "").substring(0, 12));
        var player = actionPlayers.create(body.level(), profile);
        Entity carrier = body.entity();
        player.moveTo(carrier.getX(), carrier.getY(), carrier.getZ(), carrier.getYRot(), carrier.getXRot());
        return player;
    }

    /** The carrier behind a body id, for the ports that need its level, position or inventory. */
    public Optional<BodyState> state(String bodyId) {
        UUID id = parse(bodyId);
        if (id == null) {
            return Optional.empty();
        }
        BodyState state = bodies.get(id);
        if (state == null || !state.present()) {
            return Optional.empty();
        }
        return Optional.of(state);
    }

    private static UUID parse(String bodyId) {
        if (bodyId == null || bodyId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(bodyId.trim());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    private static EntityActor view(BodyState state) {
        return new EntityActor() {
            @Override
            public String id() {
                return state.id().toString();
            }

            @Override
            public boolean operator() {
                return state.operator();
            }

            @Override
            public String ownerModule() {
                return state.ownerModule();
            }

            @Override
            public UUID ownerPlayer() {
                return state.owner();
            }

            @Override
            public ActorPosition position() {
                Vec3 at = state.position();
                return new ActorPosition(state.level().dimension().location().toString(), at.x, at.y, at.z);
            }

            @Override
            public Set<MoveMode> nativeMovementModes() {
                // The carrier's own declaration. Deciding it here by kind name put the router and the motion
                // implementation in disagreement: teleport works for every carrier, yet only the walker said so.
                return state.movementModes();
            }

            @Override
            public Set<EntityCapability> capabilities() {
                return state.capabilities();
            }
        };
    }

    /**
     * A body's platform data, plus its carrier while that carrier is loaded.
     *
     * <p>The data outlives the entity on purpose. Minecraft unloads an entity with its chunk and marks it removed on
     * death; neither means the body stopped existing, and the difference is exactly what the save file has to remember.
     * {@link #loaded()} is the one question a port asks before touching the carrier.</p>
     */
    public static final class BodyState {

        private final UUID id;
        private final BodyKind kind;
        /** What this body can do: the kind's set, narrowed by the declaration it was spawned from. */
        private volatile Set<EntityCapability> capabilities;
        /** Empty for legacy records until Minecraft loads their original carrier. */
        private String carrierToken;
        /** The appearance bound to this body, or null when it keeps the default look. */
        private volatile com.rheinmetal.tianshu.api.entity.AppearanceId appearance;
        private final Container inventory;
        private final UUID owner;
        private final String ownerModule;
        private final boolean operator;
        /**
         * Whether this human body should be in the world.
         *
         * <p>True from creation until something takes it out of the player list without being asked — a kick. The
         * flag survives the save, so a restart brings the body back while a kick does not.</p>
         */
        private volatile boolean shouldBeOnline = true;
        private volatile Entity entity;
        private volatile String dimensionId;
        private volatile Vec3 lastPosition;

        public BodyState(UUID id, BodyKind kind, String carrierToken, Container inventory, UUID owner, String ownerModule,
                  boolean operator, Entity entity, String dimensionId, Vec3 position) {
            this.id = id;
            this.kind = kind;
            this.capabilities = kind.capabilities();
            this.carrierToken = carrierToken;
            this.inventory = inventory;
            this.owner = owner;
            this.ownerModule = ownerModule;
            this.operator = operator;
            this.dimensionId = dimensionId == null ? "" : dimensionId;
            this.lastPosition = position == null ? Vec3.ZERO : position;
            attach(entity);
        }

        public UUID id() {
            return id;
        }

        public BodyKind kind() {
            return kind;
        }

        /** What this body can do, as narrowed by the declaration it came from. */
        public Set<EntityCapability> capabilities() {
            return capabilities;
        }

        /**
         * Narrows the body to what its declaration promised.
         *
         * <p>Intersected with the kind's own set, because a declaration describes a body but cannot grant it abilities
         * the carrier does not have — a declared type is not a way to give a marker hands.</p>
         */
        void declareCapabilities(Set<EntityCapability> declared) {
            if (declared == null) {
                return;
            }
            var narrowed = java.util.EnumSet.noneOf(EntityCapability.class);
            for (EntityCapability capability : kind.capabilities()) {
                if (declared.contains(capability)) {
                    narrowed.add(capability);
                }
            }
            this.capabilities = java.util.Collections.unmodifiableSet(narrowed);
        }

        /** Movement this body may do at the survival ceiling; declaring no {@code MOVE} means no native movement. */
        public Set<com.rheinmetal.tianshu.api.entity.MoveMode> movementModes() {
            return capabilities.contains(EntityCapability.MOVE) ? kind.movementModes() : Set.of();
        }

        public String carrierToken() {
            return carrierToken;
        }

        /** The appearance bound to this body, or null when it keeps the default look. */
        public com.rheinmetal.tianshu.api.entity.AppearanceId appearance() {
            return appearance;
        }

        void bindAppearance(com.rheinmetal.tianshu.api.entity.AppearanceId value) {
            this.appearance = value;
        }

        public Container inventory() {
            return inventory;
        }

        public String ownerModule() {
            return ownerModule;
        }

        public UUID owner() {
            return owner;
        }

        public boolean operator() {
            return operator;
        }

        /** The carrier, or null while it is unloaded. Ports must ask {@link #loaded()} before using it. */
        public Entity entity() {
            return entity;
        }

        /**
         * Whether this body exists right now.
         *
         * <p>A carrier is how a body appears in the world, not what makes it exist: a marker is a place and an owner
         * with nothing to spawn, and it is present from the moment it is recorded until it is released.</p>
         */
        public boolean present() {
            // A marker has no carrier by design; a human body is its player list entry, so an offline one is
            // still a body (its items are in playerdata). Only a mob carrier can be temporarily out of the world.
            return kind == BodyKind.MARKER || kind == BodyKind.HUMAN || loaded();
        }

        /** Whether the carrier entity is in the world; a marker never has one. */
        /** Whether the body is supposed to be in the world; a kicked human body is offline until recalled. */
        public boolean shouldBeOnline() {
            return shouldBeOnline;
        }

        void setShouldBeOnline(boolean value) {
            this.shouldBeOnline = value;
        }

        public boolean loaded() {
            Entity current = entity;
            return current != null && !current.isRemoved();
        }

        /** Where the body is; while unloaded this is where it was when its chunk let go. */
        public Vec3 position() {
            Entity current = entity;
            return current == null ? lastPosition : current.position();
        }

        public String dimensionId() {
            Entity current = entity;
            if (current != null) {
                return current.level().dimension().location().toString();
            }
            return dimensionId;
        }

        public ServerLevel level() {
            Entity current = entity;
            if (current != null) {
                return (ServerLevel) current.level();
            }
            // No carrier: the record still names its dimension, and that is where the body is.
            ServerLevel resolved = levelOf();
            if (resolved == null) {
                throw new IllegalStateException("body " + id + " names no reachable dimension");
            }
            return resolved;
        }

        private ServerLevel levelOf() {
            if (dimensionId.isBlank()) {
                return null;
            }
            var key = net.minecraft.resources.ResourceLocation.tryParse(dimensionId);
            return key == null ? null : server().getLevel(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION, key));
        }

        /** The server this body belongs to, taken from the carrier when there is one. */
        private net.minecraft.server.MinecraftServer server() {
            Entity current = entity;
            if (current != null && current.level().getServer() != null) {
                return current.level().getServer();
            }
            return BodyRuntime.current().map(BodyRegistry::server).orElse(null);
        }

        void attach(Entity candidate) {
            if (candidate == null) {
                return;
            }
            if (carrierToken.isEmpty()) {
                carrierToken = carrierTokenOf(candidate);
            }
            this.entity = candidate;
            this.dimensionId = candidate.level().dimension().location().toString();
            this.lastPosition = candidate.position();
        }

        /** Keeps where the body was, then lets go of the carrier so an unloaded chunk cannot pin it. */
        void detach() {
            Entity current = entity;
            if (current == null) {
                return;
            }
            lastPosition = current.position();
            dimensionId = current.level().dimension().location().toString();
            entity = null;
        }
    }
}
