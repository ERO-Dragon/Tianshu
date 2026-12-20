package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.BodyRoutePort;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.LogSink;
import com.mojang.authlib.GameProfile;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.BodyController;
import net.minecraft.core.BlockPos;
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
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import com.rheinmetal.tianshu.mc.tool.Inventories;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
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
    /**
     * A refused spawn says where it was refused and why.
     *
     * <p>The caller gets one code ({@code body.spawn.failed}) because there is one thing to do about it, and until this
     * existed that code was also all anyone had: a body that would not appear left no line to act on. The reason goes
     * here instead of into the code, so the contract stays one failure and the log still says what to move.</p>
     */
    private static final LogSink LOGGER = LogSink.SYSTEM;

    private final Map<UUID, BodyState> bodies = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Integer> activeSlots = new LinkedHashMap<>();
    private final Map<UUID, EntityAccess> accessPolicies = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> trusted = new LinkedHashMap<>();
    private final Map<UUID, EnumMap<EntitySlot, ItemStack>> equipment = new LinkedHashMap<>();
    private final Map<ServerPlayer, ActionContext> borrowed = new IdentityHashMap<>();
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
    private final HumanItemHolds itemHolds = new HumanItemHolds(this);
    private final BodyPersistence persistence = new BodyPersistence();

    HumanItemHolds itemHolds() {
        return itemHolds;
    }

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
        BodyState body = id == null ? null : bodies.get(id);
        if (body == null || slot < -1 || slot >= INVENTORY_SIZE) {
            return false;
        }
        if (slot != activeSlots.getOrDefault(id, -1)) {
            itemHolds.interrupt(id, "the active slot changed");
        }
        if (slot < 0) {
            activeSlots.remove(id);
        } else {
            activeSlots.put(id, slot);
            if (Inventory.isHotbarSlot(slot) && body.entity() instanceof ServerPlayer player) {
                player.getInventory().selected = slot;
            }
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
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || access == null) {
            return false;
        }
        if (accessPolicies.getOrDefault(id, EntityAccess.OWNER) != access) {
            if (access == EntityAccess.OWNER) accessPolicies.remove(id);
            else accessPolicies.put(id, access);
            BodyEvents.accessChanged(state, access);
        }
        return true;
    }

    /** Loading a saved policy is not a new grant. */
    void restoreAccess(UUID id, EntityAccess policy, Set<UUID> players) {
        if (policy != EntityAccess.OWNER) accessPolicies.put(id, policy);
        if (!players.isEmpty()) trusted.put(id, new LinkedHashSet<>(players));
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
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || player == null) {
            return false;
        }
        if (trusted.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(player)) {
            BodyEvents.trustChanged(state, player, true);
        }
        return true;
    }

    public boolean untrust(String bodyId, UUID player) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || player == null) {
            return false;
        }
        Set<UUID> players = trusted.get(id);
        if (players != null && players.remove(player)) {
            if (players.isEmpty()) trusted.remove(id);
            BodyEvents.trustChanged(state, player, false);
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
    public CompletableFuture<EntityActor> spawn(BodyController controller, String kind, ActorPosition position) {
        return spawn(controller, kind, position, CancellationSignal.NEVER);
    }

    @Override
    public CompletableFuture<EntityActor> spawn(BodyController controller, String kind, ActorPosition position,
                                                 CancellationSignal cancellation) {
        return supplyOnServer(() -> {
            cancellation.throwIfCancelled();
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
        });
    }

    @Override
    public void withdrawAll(String moduleId) {
        if (moduleId == null || moduleId.isBlank()) {
            return;
        }
        Runnable withdraw = () -> {
            for (BodyState state : List.copyOf(bodies.values())) {
                if (moduleId.equals(state.ownerModule())) {
                    despawn(state);
                }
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
        return release(controller, bodyId, CancellationSignal.NEVER);
    }

    @Override
    public CompletableFuture<Void> release(BodyController controller, String bodyId, CancellationSignal cancellation) {
        return runOnServer(() -> {
            cancellation.throwIfCancelled();
            UUID id = parse(bodyId);
            BodyState state = id == null ? null : bodies.get(id);
            if (state == null) {
                throw BodyFailure.BODY_REQUIRED.exception();
            }
            var refusal = controller.refusal(state.ownerModule(), state.owner());
            if (refusal.isPresent()) {
                throw refusal.get();
            }
            if (!despawn(state)) {
                throw BodyFailure.BODY_UNLOADED.exception();
            }
        });
    }

    private EntityActor spawn(String ownerModule, UUID playerOwner, boolean operator, BodyCarriers.Carrier carrier,
                              ServerLevel level, Vec3 at, float yaw, float pitch) {
        BodyKind kind = carrier.kind();
        if (kind == BodyKind.MARKER) {
            // A marker is a name, a place and an owner, and nothing else: it has no capabilities, so there is nothing
            // an entity could be asked to do, and nobody could see or touch it. Keeping a record without an entity is
            // the whole of the kind.
            BodyState marker = new BodyState(UUID.randomUUID(), kind, "", null, playerOwner, ownerModule, operator,
                    null, level.dimension().location().toString(), new Vec3(at.x, at.y, at.z));
            bodies.put(marker.id(), marker);
            return view(marker);
        }
        EntityType<?> type = kind == BodyKind.HUMAN ? EntityType.PLAYER : carrier.type();
        Vec3 feet = spawnPosition(level, at, type.getDimensions());
        Entity entity;
        Container inventory = null;
        if (kind == BodyKind.HUMAN) {
            entity = PlayerBodies.spawn(this, level, feet, yaw, pitch);
        } else {
            WalkerBody walker = carrier.type().create(level);
            if (walker == null) {
                LOGGER.warn("body.spawn.uncreateable kind=" + kind + " type=" + carrier.type());
                throw BodyFailure.SPAWN_FAILED.exception();
            }
            walker.moveTo(feet.x, feet.y, feet.z, yaw, pitch);
            walker.setPersistenceRequired();
            if (!level.addFreshEntity(walker)) {
                LOGGER.warn("body.spawn.refused_by_level kind=" + kind + " feet=" + feet);
                throw BodyFailure.SPAWN_FAILED.exception();
            }
            entity = walker;
            if (carrier.spec() == null || carrier.spec().capabilities().contains(EntityCapability.INVENTORY)) {
                inventory = new SimpleContainer(INVENTORY_SIZE);
            }
        }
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
        return state(bodyId).map(this::despawn).orElse(false);
    }

    private boolean despawn(BodyState state) {
        // A custom carrier in an unloaded chunk is still saved by Minecraft. Keep its UUID for reattachment.
        if (!state.present()) {
            return false;
        }
        if (state.kind() == BodyKind.HUMAN) {
            PlayerBodies.release(server.getPlayerList(), state.id());
        } else if (state.kind() == BodyKind.CUSTOM) {
            state.entity().discard();
        }
        forget(state.id());
        return true;
    }

    /** Drops every trace of one body: the record and the per-body tables that belong to it. */
    private void forget(UUID id) {
        itemHolds.forget(id);
        BodyState state = bodies.remove(id);
        activeSlots.remove(id);
        accessPolicies.remove(id);
        trusted.remove(id);
        equipment.remove(id);
        clearControls(id);
        if (state != null) {
            state.detach();
        }
    }

    /** A kick ends the current login, but a server shutdown should bring the body back on restart. */
    void disconnected(ServerPlayer player) {
        BodyState state = bodies.get(player.getUUID());
        if (state != null && state.entity() == player) {
            disconnectBody(state);
        }
    }

    private void disconnectBody(BodyState state) {
        itemHolds.interrupt(state.id(), "the body disconnected");
        state.detach();
        if (server.isRunning() && !server.isStopped()) {
            state.setShouldBeOnline(false);
        }
        clearControls(state.id());
    }

    private void clearControls(UUID id) {
        playerBodies.remove(id);
        heldInputs.remove(id);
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
    <T> CompletableFuture<T> supplyOnServer(java.util.function.Supplier<T> work) {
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
        return callOnServer(() -> cancelRouteOnServer(id));
    }

    /** Stops a route; for callers already on the server thread. */
    private boolean cancelRouteOnServer(UUID id) {
        RouteRun run = routeRuns.remove(id);
        if (run == null) {
            return false;
        }
        if (run.status == BodyRoutePort.Status.FOLLOWING) {
            heldInputs.remove(id);
            BodyState state = bodies.get(id);
            stopSteering(state == null ? null : state.entity());
        }
        return true;
    }

    private static void stopSteering(Entity carrier) {
        if (carrier instanceof ServerPlayer player) {
            press(player, com.rheinmetal.tianshu.api.entity.BodyInput.NEUTRAL);
        } else if (carrier instanceof net.minecraft.world.entity.Mob mob) {
            mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0.0D);
        }
    }

    /** A pending move observes and releases only the run it started. */
    BodyRoutePort.Status moveStatus(UUID id, RouteRun run) {
        if (run.status == BodyRoutePort.Status.FOLLOWING && routeRuns.get(id) != run) {
            return BodyRoutePort.Status.CANCELLED;
        }
        return run.status;
    }

    void stopPendingMove(UUID id, RouteRun run) {
        if (moveStatus(id, run) == BodyRoutePort.Status.FOLLOWING) {
            cancelRouteOnServer(id);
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
                stopSteering(carrier);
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
                stopSteering(carrier);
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
                stopSteering(carrier);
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
                stopSteering(carrier);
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
     * Reconciles the records with the world once per server tick.
     *
     * <p>Two transitions matter and neither has a reliable event across loaders: a carrier whose chunk unloads keeps
     * its record but must not keep the entity alive, and a carrier whose chunk comes back has to find its record again.
     * Clearing and rebinding here is what makes a body survive a walk out of the loaded area without losing its owner,
     * inventory or equipment.</p>
     */
    public void refreshCarriers(MinecraftServer server) {
        for (BodyState state : List.copyOf(bodies.values())) {
            if (state.kind() == BodyKind.MARKER || !state.shouldBeOnline()) {
                continue;
            }
            if (state.loaded()) {
                Entity carrier = state.entity();
                if (carrier == null || carrier.level().isClientSide()) {
                    state.detach();
                }
                continue;
            }
            Entity found = state.kind() == BodyKind.HUMAN
                    ? server.getPlayerList().getPlayer(state.id()) : findCarrier(server, state);
            if (matches(state, found)) {
                state.attach(found);
                applyEquipment(state);
                if (state.appearance() != null) {
                    // A body whose carrier came back announces its look again; the observers never saw this entity id.
                    broadcastAppearance(state);
                }
            } else if (state.kind() == BodyKind.HUMAN) {
                disconnectBody(state);
            } else {
                state.detach();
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
                itemHolds.beforeTick(player);
                player.doTick();
                itemHolds.afterTick(player);
            }
        }
    }

    /** Keeps the list of bodies the platform ticks itself in step with the table. */
    private void rememberPlayerBody(BodyState state) {
        if (state.kind() == BodyKind.HUMAN && state.loaded()) {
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

    /** Only a surface intersecting the requested feet can raise the body. A ceiling needs clearance. */
    private static Vec3 spawnPosition(ServerLevel level, Vec3 at, EntityDimensions dimensions) {
        var bounds = dimensions.makeBoundingBox(at);
        double floor = at.y;
        for (var shape : level.getBlockCollisions(null, bounds)) {
            for (var box : shape.toAabbs()) {
                if (box.minY <= at.y && box.intersects(bounds)) {
                    floor = Math.max(floor, box.maxY);
                }
            }
        }
        Vec3 feet = new Vec3(at.x, floor, at.z);
        var box = dimensions.makeBoundingBox(feet);
        if (level.getBlockCollisions(null, box).iterator().hasNext()) {
            LOGGER.warn("body.spawn.blocked requested=" + at + " feet=" + feet
                    + " size=" + dimensions.width() + "x" + dimensions.height()
                    + " occupied=" + occupied(level, box));
            throw BodyFailure.SPAWN_FAILED.exception();
        }
        return feet;
    }

    /** What is in the way, by id and position: a refusal that names the block is one a reader can act on. */
    private static String occupied(ServerLevel level, net.minecraft.world.phys.AABB box) {
        StringBuilder found = new StringBuilder();
        for (BlockPos pos : BlockPos.betweenClosed(
                BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            var state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            found.append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock())).append('@')
                    .append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ()).append(' ');
        }
        return found.toString();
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
            case HUMAN -> PlayerBodies.isBody(entity);
        };
    }

    private static boolean matches(BodyState state, Entity found) {
        return matches(state.kind(), state.carrierToken(), found);
    }

    /** Restore the recorded online state before publishing a body. */
    public void restore(BodyState state, int activeSlot) {
        BodyCarriers.spec(state.carrierToken()).ifPresent(spec -> {
            state.declareCapabilities(spec.capabilities());
            if (state.loaded()) {
                // A record restored beside its own carrier gets the hit points it was declared with, not the default.
                applyDeclaredHealth(state.entity(), spec.maxHealth(), true);
            }
        });
        if (state.kind() == BodyKind.HUMAN && state.shouldBeOnline() && !state.loaded()
                && !bringOnline(state)) {
            state.setShouldBeOnline(false);
        }
        bodies.put(state.id(), state);
        rememberPlayerBody(state);
        setActiveSlot(state.id().toString(), activeSlot);
    }

    private boolean bringOnline(BodyState state) {
        if (state.loginInProgress) {
            throw BodyFailure.BODY_UNLOADED.exception("body login is already in progress");
        }
        state.loginInProgress = true;
        try {
            ServerLevel level = levelOf(state);
            if (level == null) {
                return false;
            }
            // A startup restore is published after login; a recall can be released by a login listener.
            boolean recalling = bodies.get(state.id()) == state;
            ServerPlayer player = PlayerBodies.restore(this, state.id(), level, state.position());
            if (recalling && bodies.get(state.id()) != state) {
                // The record left the registry while it was logging in (a recall or kick). A player attached after
                // that point has no owner, so the login is released instead of being published.
                PlayerBodies.release(server.getPlayerList(), state.id());
                throw BodyFailure.BODY_REQUIRED.exception();
            }
            state.attach(player);
            state.setShouldBeOnline(true);
            return true;
        } finally {
            state.loginInProgress = false;
        }
    }

    @Override
    public CompletableFuture<EntityActor> recall(String moduleId, String bodyId) {
        return supplyOnServer(() -> {
            BodyState state = state(bodyId).orElseThrow(() -> BodyFailure.BODY_REQUIRED.exception());
            if (state.kind() != BodyKind.HUMAN) {
                throw BodyFailure.WRONG_TARGET.exception();
            }
            if (moduleId == null || moduleId.isBlank()) {
                throw BodyFailure.CONTROLLER_REQUIRED.exception();
            }
            if (!moduleId.equals(state.ownerModule())) {
                throw BodyFailure.CONTROLLER_MISMATCH.exception();
            }
            if (!state.loaded()) {
                if (!bringOnline(state)) {
                    throw BodyFailure.DIMENSION_UNAVAILABLE.exception();
                }
                rememberPlayerBody(state);
                if (state.appearance() != null) {
                    broadcastAppearance(state);
                }
            }
            return view(state);
        });
    }

    /** The item equipped on one body slot; empty when nothing is equipped there. */
    public ItemStack equipment(String bodyId, EntitySlot slot) {
        UUID id = parse(bodyId);
        if (id == null || slot == null) {
            return ItemStack.EMPTY;
        }
        BodyState state = bodies.get(id);
        if (state != null && state.kind() == BodyKind.HUMAN) {
            return state.entity() instanceof ServerPlayer player && !player.isRemoved()
                    ? player.getItemBySlot(McSlots.of(slot)) : ItemStack.EMPTY;
        }
        EnumMap<EntitySlot, ItemStack> slots = equipment.get(id);
        return slots == null ? ItemStack.EMPTY : slots.getOrDefault(slot, ItemStack.EMPTY);
    }

    /** Replaces one equipment slot; an empty stack clears it. */
    public void setEquipment(String bodyId, EntitySlot slot, ItemStack stack) {
        UUID id = parse(bodyId);
        BodyState state = id == null ? null : bodies.get(id);
        if (state == null || slot == null) {
            return;
        }
        if (state.kind() == BodyKind.HUMAN) {
            if (state.entity() instanceof ServerPlayer player && !player.isRemoved()) {
                player.setItemSlot(McSlots.of(slot), stack == null ? ItemStack.EMPTY : stack.copy());
            }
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

    /** Human equipment lives in playerdata, including the hotbar stack currently selected. */
    public void applyEquipment(BodyState state) {
        if (state.kind() != BodyKind.CUSTOM || !(state.entity() instanceof LivingEntity living)) {
            return;
        }
        for (EntitySlot slot : EntitySlot.values()) {
            living.setItemSlot(McSlots.of(slot), equipment(state.id().toString(), slot));
        }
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
        return Inventories.add(state.inventory(), stack, INVENTORY_SIZE);
    }

    /** Whether this registry knows the entity as the live carrier of one of its bodies. */
    public boolean tracks(Entity entity) {
        return entity != null && state(entity.getStringUUID())
                .map(state -> state.entity() == entity)
                .orElse(false);
    }

    /**
     * During the cancellable phase, restore a protected body and ask the loader to cancel its death.
     *
     * <p>NeoForge posts its death event as the first instruction of {@code die}, before vanilla marks the entity
     * dead, so this path must not look at {@code isDeadOrDying()}. Only {@code KEEP_INVENTORY} bodies are protected;
     * anything else is settled by {@link #completeDeath(LivingEntity)} once vanilla has decided the death really
     * happens.</p>
     */
    public boolean preventDeath(LivingEntity entity) {
        if (!(entity.level() instanceof ServerLevel level)) {
            return false;
        }
        BodyState state = bodies.get(entity.getUUID());
        if (state == null || state.entity() != entity
                || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_KEEPINVENTORY)) {
            return false;
        }
        itemHolds.interrupt(state.id(), "the body died");
        entity.setHealth(entity.getMaxHealth());
        entity.clearFire();
        return true;
    }

    /**
     * Settle custom equipment before vanilla drops loot, and player logins after vanilla finishes death.
     *
     * <p>Player deaths are scheduled for the next tick; on Fabric {@code AFTER_DEATH} can fire twice for a player
     * (the shared living-entity mixin and the server-player mixin both call it), and the second call is a no-op
     * because this guard only settles a record that is still present and still owned by that entity.</p>
     */
    public void completeDeath(LivingEntity entity) {
        BodyState state = bodies.get(entity.getUUID());
        if (state == null || state.entity() != entity || !entity.isDeadOrDying()) {
            return;
        }
        itemHolds.interrupt(state.id(), "the body died");
        BodyEvents.died(state);
        if (entity instanceof ServerPlayer) {
            despawn(state);
            return;
        }
        dropAll(state);
        forget(state.id());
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

    void track(ServerPlayer player, ActionContext context) {
        borrowed.put(player, context);
    }

    void untrack(ServerPlayer player) {
        borrowed.remove(player);
    }

    ActionContext borrowedBy(ServerPlayer player) {
        return borrowed.get(player);
    }

    boolean hasBorrowedPlayer(UUID bodyId) {
        return borrowed.keySet().stream().anyMatch(player -> bodyId.equals(player.getUUID()));
    }

    ServerPlayer actionPlayer(BodyState body) {
        UUID id = body.id();
        var profile = new GameProfile(id, "npc_" + id.toString().replace("-", "").substring(0, 12));
        Entity carrier = body.entity();
        ServerPlayer player;
        try {
            player = actionPlayers.create(body.level(), profile);
        } finally {
            // A facade shares its human's UUID. Vanilla may rebind that login's progress during construction.
            if (carrier instanceof ServerPlayer owner) {
                owner.getAdvancements().setPlayer(owner);
            }
        }
        player.moveTo(carrier.getX(), carrier.getY(), carrier.getZ(), carrier.getYRot(), carrier.getXRot());
        player.setOnGround(carrier.onGround());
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
                return new ActorPosition(state.dimensionId(), at.x, at.y, at.z);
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
        /** Guards a login that is in flight, so a login listener cannot recall the same body recursively. */
        private boolean loginInProgress;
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
            if (kind == BodyKind.HUMAN) {
                return entity instanceof ServerPlayer player && !player.isRemoved() ? player.getInventory() : null;
            }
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
            // Vanilla caches by UUID. Share the data between actions on a loaded carrier, then release the
            // stats and advancement listeners along with that carrier, including on chunk unload.
            if (kind == BodyKind.CUSTOM && current.level() instanceof ServerLevel level) {
                ((PlayerLoginCache) level.getServer().getPlayerList()).tianshu$discardUnregisteredPlayer(id);
            }
            BodyEvents.unloaded(this);
        }
    }
}
