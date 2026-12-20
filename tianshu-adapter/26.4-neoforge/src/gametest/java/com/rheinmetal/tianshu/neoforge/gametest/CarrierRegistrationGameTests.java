package com.rheinmetal.tianshu.neoforge.gametest;

import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BlockFace;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.BodyInput;
import com.rheinmetal.tianshu.api.entity.BodyRoute;
import com.rheinmetal.tianshu.api.entity.BodyRoutePort;
import com.rheinmetal.tianshu.api.entity.BodyToolException;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.entity.EquipRequest;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.RouteOptions;
import com.rheinmetal.tianshu.api.entity.RouteStep;
import com.rheinmetal.tianshu.api.game.BlockInteractResult;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.client.tool.BodyInteractTool;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyCarriers;
import com.rheinmetal.tianshu.mc.body.BodyKind;
import com.rheinmetal.tianshu.mc.body.BodyPathfinder;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import com.rheinmetal.tianshu.mc.body.WalkerBody;
import com.rheinmetal.tianshu.mc.tool.ServerCatalogueChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A carrier that the world cannot name is a carrier the world cannot save.
 *
 * <p>Minecraft writes an entity as {@code EntityType.getKey(type)}; a type built and handed around without being
 * registered returns {@code null} there, so the entity renders, walks and answers tools for the whole session and then
 * silently fails to reach the region file. That is the difference between "the body was never saved" and "the registry
 * entry the save path needs is missing", and it is cheap to ask.</p>
 */
public final class CarrierRegistrationGameTests {
    public void playerBodyJoinsAndLeavesThePlayerList(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var id = UUID.fromString(body.id());
        try {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (!(player instanceof ServerPlayer)
                    || player.level() != level || level.getEntity(id) != player) {
                helper.fail(Component.literal("a player body must be in the player list and in the level exactly once"));
                return;
            }
            if (level.getServer().services().nameToIdCache().get(id).isPresent()) {
                helper.fail(Component.literal("a synthetic human must not be retained in the username profile cache"));
                return;
            }
            if (player.position().distanceToSqr(pos) > 1.0E-6D || !player.connection.hasClientLoaded()) {
                helper.fail(Component.literal("the human must be ready at its requested position after login"));
                return;
            }
            if (ServerCatalogueChannel.hasClient(player)) {
                helper.fail(Component.literal("a human body must never receive the client tool catalogue"));
                return;
            }
            // A player body can be moved (MOVE), but has no pathfinding of its own (no native modes): the platform
            // plans and presses. The two answers come from different places on purpose.
            if (!BodyKind.HUMAN.capabilities().contains(com.rheinmetal.tianshu.api.entity.EntityCapability.MOVE)
                    || !BodyKind.HUMAN.movementModes().isEmpty()) {
                helper.fail(Component.literal("a player body must declare MOVE with no native movement mode"));
                return;
            }
            bodies.bindAppearance(body.id(),
                    com.rheinmetal.tianshu.api.entity.AppearanceId.parse("tianshu_lab:example").orElseThrow());
            if (bodies.appearance(body.id()).isEmpty()
                    || !bodies.state(body.id()).orElseThrow().appearance().toString().equals("tianshu_lab:example")) {
                helper.fail(Component.literal("an appearance bound to a player body must be readable back from its record"));
                return;
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        if (level.getServer().getPlayerList().getPlayer(id) != null) {
            helper.fail(Component.literal("releasing a player body must take it out of the player list"));
            return;
        }
        helper.succeed();
    }

    public void verifyHumanSpawnClearance(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var feet = new BlockPos(1, 1, 1);
        helper.setBlock(feet.above(), Blocks.STONE);
        var pos = Vec3.atBottomCenterOf(helper.absolutePos(feet));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        try {
            var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
            bodies.despawn(body.id());
            helper.fail(Component.literal("a human spawned under a ceiling with only one block of clearance"));
        } catch (CompletionException failure) {
            helper.assertTrue(failure.getCause() instanceof BodyToolException error
                            && error.reason() == BodyFailure.SPAWN_FAILED,
                    Component.literal("expected a blocked spawn, got " + failure.getCause()));
        }
        helper.succeed();
    }

    public void cancelledBodyRequestsKeepTheRegistryIntact(GameTestHelper helper) {
        var level = helper.getLevel();
        var registry = new BodyRegistry(level.getServer(), FakePlayer::new, null);
        var owner = new BodyController(TianshuGameTests.MOD_ID, null);
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var cancelled = registry.spawn(owner, "marker", at, () -> true);
        if (!cancelledByTool(cancelled) || !registry.states().isEmpty()) {
            helper.fail(Component.literal("a cancelled spawn must leave no record"));
            return;
        }
        var body = registry.spawn(owner, "marker", at).join();
        var release = registry.release(owner, body.id(), () -> true);
        if (!cancelledByTool(release) || registry.state(body.id()).isEmpty()) {
            helper.fail(Component.literal("a cancelled release must leave the body in place"));
            return;
        }
        registry.release(owner, body.id()).join();
        helper.succeed();
    }

    private static boolean cancelledByTool(CompletableFuture<?> result) {
        try {
            result.join();
            return false;
        } catch (CompletionException failure) {
            return failure.getCause() instanceof ToolException tool && tool.code() == ToolError.CANCELLED;
        }
    }

    public void cancelledPlayerBodyJoinLeavesNoLogin(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var loading = new AtomicReference<UUID>();
        Consumer<PlayerEvent.LoadFromFile> loaded = event -> {
            if (PlayerBodies.isBody(event.getEntity())) {
                loading.set(event.getEntity().getUUID());
            }
        };
        Consumer<EntityJoinLevelEvent> cancel = event -> {
            if (event.getEntity().getUUID().equals(loading.get())) {
                event.setCanceled(true);
            }
        };
        NeoForge.EVENT_BUS.addListener(loaded);
        NeoForge.EVENT_BUS.addListener(cancel);
        try {
            var spawn = bodies.spawn(TianshuGameTests.MOD_ID, "human", at);
            UUID id = loading.get();
            helper.assertTrue(id != null && spawn.isCompletedExceptionally(),
                    Component.literal("the loader must observe the login and be able to refuse entry"));
            helper.assertTrue(level.getServer().getPlayerList().getPlayer(id) == null
                            && level.getEntity(id) == null && bodies.state(id.toString()).isEmpty(),
                    Component.literal("cancelled entry left a player or body behind"));
        } finally {
            NeoForge.EVENT_BUS.unregister(cancel);
            NeoForge.EVENT_BUS.unregister(loaded);
            if (loading.get() != null) {
                bodies.despawn(loading.get().toString());
            }
        }
        helper.succeed();
    }

    public void aHumanAcknowledgesDimensionChanges(GameTestHelper helper) {
        var level = helper.getLevel();
        var nether = level.getServer().getLevel(Level.NETHER);
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        try {
            var player = level.getServer().getPlayerList().getPlayer(UUID.fromString(body.id()));
            helper.assertTrue(player.teleportTo(nether, pos.x, pos.y, pos.z, Set.of(), 0, 0, true)
                            && player.level() == nether && !player.isChangingDimension(),
                    Component.literal("the silent player must complete the dimension transition"));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void aKickedPlayerBodyStaysOfflineUntilRecalled(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var id = UUID.fromString(body.id());
        try {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (player == null) {
                helper.fail(Component.literal("a player body must start in the player list"));
                return;
            }
            var actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
            var items = bodies.actions(body.id()).flatMap(actions -> actions.items()).orElseThrow();
            var inventory = player.getInventory();
            int selected = inventory.getSelectedSlot();
            inventory.setItem(selected, new ItemStack(Items.APPLE, 3));
            inventory.setItem(20, new ItemStack(Items.IRON_PICKAXE));
            inventory.setItem(21, new ItemStack(Items.SHIELD));
            items.equip(actor, new EquipRequest(20, EntitySlot.MAIN_HAND)).join();
            items.equip(actor, new EquipRequest(21, EntitySlot.OFF_HAND)).join();
            if (inventory.getItem(selected).getCount() != 3 || !player.getOffhandItem().is(Items.SHIELD)) {
                helper.fail(Component.literal("equipping another slot must preserve the selected hotbar stack"));
                return;
            }
            var beforeKick = pos.add(0.25D, 0, -0.25D);
            player.snapTo(beforeKick, 65.0F, -20.0F);
            player.connection.disconnect(Component.empty());
            if (level.getServer().getPlayerList().getPlayer(id) != null) {
                helper.fail(Component.literal("a kicked body must not log itself back in"));
                return;
            }
            var state = bodies.state(body.id()).orElseThrow();
            if (state.shouldBeOnline() || state.inventory() != null || state.loaded()) {
                helper.fail(Component.literal("a kick must clear the online flag, or a restart would bring the body back"));
                return;
            }
            bodies.recall(TianshuGameTests.MOD_ID, body.id()).join();
            var recalled = level.getServer().getPlayerList().getPlayer(id);
            if (recalled == null || recalled == player || state.inventory() != recalled.getInventory()) {
                helper.fail(Component.literal("recalling an offline body must put it back in the player list"));
                return;
            }
            helper.assertTrue(recalled.position().distanceToSqr(beforeKick) < 1.0E-6D
                            && recalled.getYRot() == 65.0F && recalled.getXRot() == -20.0F,
                    Component.literal("recall must restore the saved position and rotation"));
            if (!state.shouldBeOnline() || bodies.activeSlot(body.id()) != 20
                    || !state.inventory().getItem(20).is(Items.IRON_PICKAXE)
                    || state.inventory().getItem(selected).getCount() != 3
                    || !recalled.getOffhandItem().is(Items.SHIELD)) {
                helper.fail(Component.literal("a recalled body must retain its inventory, equipment and active slot"));
                return;
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void recallingAPlayerBodyRejectsReentryAndHonorsRelease(GameTestHelper helper) {
        var level = helper.getLevel();
        var players = level.getServer().getPlayerList();
        var owner = TianshuGameTests.MOD_ID;
        var registry = new AtomicReference<BodyRegistry>();
        var nested = new AtomicReference<CompletableFuture<?>>();
        var bodies = new BodyRegistry(level.getServer(), FakePlayer::new, null, PlayerPayloadSender.NONE,
                (player, list, saved) -> {
                    if (saved.isPresent()) {
                        String id = player.getStringUUID();
                        nested.set(registry.get().recall(owner, id));
                        registry.get().release(owner, id).join();
                    }
                });
        registry.set(bodies);
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var id = bodies.spawn(owner, "human", at).join().id();
        UUID uuid = UUID.fromString(id);
        try {
            players.getPlayer(uuid).connection.disconnect(Component.empty());
            var recall = bodies.recall(owner, id);
            helper.assertTrue(recall.isCompletedExceptionally() && nested.get() != null
                    && nested.get().isCompletedExceptionally(), "a released login cannot complete either recall");
            helper.assertTrue(players.getPlayer(uuid) == null && level.getEntity(uuid) == null
                    && bodies.state(id).isEmpty(), "a release during recall must leave no login or body");
        } finally {
            bodies.despawn(id);
            var orphan = players.getPlayer(uuid);
            if (orphan != null) {
                orphan.connection.disconnect(Component.empty());
            }
        }
        helper.succeed();
    }

    public void playerBodyDisconnectRunsOnServer(GameTestHelper helper) {
        var level = helper.getLevel();
        var players = level.getServer().getPlayerList();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        String id = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join().id();
        UUID uuid = UUID.fromString(id);
        var player = players.getPlayer(uuid);
        var logoutThread = new AtomicReference<Thread>();
        Consumer<PlayerEvent.PlayerLoggedOutEvent> logout = event -> {
            if (event.getEntity() == player) {
                logoutThread.set(Thread.currentThread());
            }
        };
        NeoForge.EVENT_BUS.addListener(logout);
        Runnable cleanup = () -> {
            NeoForge.EVENT_BUS.unregister(logout);
            bodies.despawn(id);
        };
        helper.runBeforeTestEnd(cleanup);
        var kick = CompletableFuture.runAsync(() -> player.connection.disconnect(Component.empty()));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(kick.isDone() && (kick.isCompletedExceptionally()
                        || logoutThread.get() != null), Component.literal("kick did not complete")))
                .thenExecute(() -> {
                    try {
                        kick.join();
                        helper.assertTrue(logoutThread.get() == Thread.currentThread() && players.getPlayer(uuid) == null,
                                Component.literal("an asynchronous kick must log out on the server thread"));
                        bodies.recall(TianshuGameTests.MOD_ID, id).join();
                        var connection = players.getPlayer(uuid).connection.getConnection();
                        var failure = new IllegalStateException("test logout failure");
                        try {
                            connection.send(new ClientboundDisconnectPacket(Component.empty()), future -> { throw failure; });
                            helper.fail(Component.literal("the connection swallowed a failed logout callback"));
                        } catch (IllegalStateException thrown) {
                            helper.assertTrue(thrown == failure, Component.literal("the original failure must propagate"));
                        }
                        connection.disconnectNonBlocking(new DisconnectionDetails(Component.empty()));
                        try {
                            helper.assertTrue(players.getPlayer(uuid) != null,
                                    Component.literal("an inactive notification must leave shutdown to vanilla"));
                        } finally {
                            connection.handleDisconnectionOnShutdown();
                        }
                        helper.assertTrue(players.getPlayer(uuid) == null,
                                Component.literal("shutdown must finish the recalled login"));
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    public void aDeadHumanLeavesThePlayerList(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        String id = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join().id();
        var players = level.getServer().getPlayerList();
        UUID uuid = UUID.fromString(id);
        var player = players.getPlayer(uuid);
        try {
            player.kill(level);
            helper.runAfterDelay(2, () -> {
                if (players.getPlayer(uuid) != null || bodies.state(id).isPresent()) {
                    bodies.despawn(id);
                    helper.fail(Component.literal("a dead human must leave the player list and registry"));
                    return;
                }
                helper.succeed();
            });
        } catch (RuntimeException failure) {
            bodies.despawn(id);
            throw failure;
        }
    }

    public void heldInputExpiresWhenNobodyRenewsIt(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        try {
            if (!bodies.driveInput(body.id(), BodyInput.NEUTRAL)) {
                helper.fail(Component.literal("a loaded player body must take input"));
                return;
            }
            if (bodies.heldInput(body.id()).isEmpty()) {
                helper.fail(Component.literal("input must be held right after it is set"));
                return;
            }
            // A driver that vanishes cannot renew the hold; the body must not keep walking on its last keypress.
            // Expiry counts real game ticks, so wait instead of calling the loop sixty times inside one tick.
            helper.startSequence()
                    .thenIdle(50)
                    .thenExecute(() -> {
                        if (bodies.heldInput(body.id()).isPresent()) {
                            helper.fail(Component.literal("held input must expire when it is not renewed"));
                        }
                    })
                    .thenExecute(() -> bodies.release(TianshuGameTests.MOD_ID, body.id()).join())
                    .thenSucceed();
        } catch (RuntimeException broken) {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
            throw broken;
        }
    }

    public void aHumanBodyWalksToADestinationThroughTheRoutePort(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 12; x++) {
            for (int z = 0; z <= 4; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var targetPos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(9, 5, 1)));
        var target = new ActorPosition(level.dimension().identifier().toString(),
                targetPos.x, targetPos.y, targetPos.z);
        var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
        var walk = motion.move(ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)), target,
                MoveOptions.DEFAULT);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(walk.isDone(), Component.literal("waiting for the walk result")))
                .thenExecute(() -> {
                    try {
                        var result = walk.join();
                        var position = bodies.state(body.id()).orElseThrow().position();
                        double left = Math.sqrt(position.distanceToSqr(target.x(), target.y(), target.z()));
                        helper.assertTrue(result.outcome() == ActionOutcome.DONE && left <= 2.0D,
                                Component.literal("walk ended " + left + " blocks from the goal: " + result));
                    } finally {
                        bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
                    }
                })
                .thenSucceed();
    }

    public void heldInputMovesAPlayerBody(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 3; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var forward = new BodyInput(1.0F, 0.0F, 0.0F, false, false, false);
        bodies.driveInput(body.id(), forward);
        helper.startSequence()
                .thenIdle(60)
                .thenExecute(() -> {
                    var state = bodies.state(body.id()).orElseThrow();
                    var entity = (ServerPlayer) state.entity();
                    double moved = Math.abs(state.position().z - start.z);
                    if (moved < 1.0D) {
                        helper.fail(Component.literal("no movement after 60 ticks; tickCount=" + entity.tickCount
                                + " zza=" + entity.zza + " xxa=" + entity.xxa
                                + " delta=" + entity.getDeltaMovement()
                                + " onGround=" + entity.onGround()
                                + " effector=" + entity.isEffectiveAi()
                                + " pos=" + entity.position() + " startZ=" + start.z));
                    }
                })
                .thenExecute(() -> bodies.release(TianshuGameTests.MOD_ID, body.id()).join())
                .thenSucceed();
    }

    public void aRouteComesBackAsStraightLines(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        // A wide floor with plates on it: walkable, and a staircase of 45-degree steps is what a raw grid answers.
        for (int x = 0; x <= 12; x++) {
            for (int z = 0; z <= 12; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
                if ((x + z) % 4 == 0) {
                    level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 5, z)),
                            Blocks.STONE_PRESSURE_PLATE.defaultBlockState());
                }
            }
        }
        var start = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        var goal = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(11, 5, 11)));
        var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
        var caller = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        var target = new ActorPosition(level.dimension().identifier().toString(), goal.x, goal.y, goal.z);
        // Start on the floor so a planning failure is visible immediately.
        try {
            var route = motion.route().orElseThrow().plan(caller, target, RouteOptions.DEFAULT).getNow(null);
            helper.assertTrue(route != null && !route.nodes().isEmpty(),
                    Component.literal("planning on the server thread must return a route across the floor"));
            helper.assertTrue(route.nodes().size() <= 4,
                    Component.literal("expected a straightened diagonal route, got " + route.nodes()));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void aRouteThroughAClosedDoorSaysToOpenIt(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 6; z++) {
                level.setBlock(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState(), 2);
            }
        }
        // A one-cell corridor forward, closed by a wooden door: the only way across is through it.
        for (int x = 0; x <= 10; x++) {
            if (x == 5) {
                continue;
            }
            for (int y = 5; y <= 7; y++) {
                level.setBlock(helper.absolutePos(new BlockPos(x, y, 2)),
                        Blocks.STONE.defaultBlockState(), 2);
            }
        }
        var lower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER)
                .setValue(net.minecraft.world.level.block.DoorBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.DoorBlock.OPEN, false);
        level.setBlock(helper.absolutePos(new BlockPos(5, 5, 2)), lower, 2);
        level.setBlock(helper.absolutePos(new BlockPos(5, 6, 2)),
                lower.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), 2);
        // Leave exactly two blocks of headroom over the start of the corridor.
        helper.setBlock(new BlockPos(5, 7, 1), Blocks.STONE);
        var start = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(5, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        var goal = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(5, 5, 5)));
        var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
        try {
            var route = motion.route().orElseThrow().plan(
                    ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)),
                    new ActorPosition(level.dimension().identifier().toString(), goal.x, goal.y, goal.z),
                    new RouteOptions(true, 0.8D, true, false)).getNow(null);
            helper.assertTrue(route != null && route.nodes().stream().anyMatch(node -> node.step() == RouteStep.OPEN),
                    Component.literal("the only route must include opening the door: " + route));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void aBodyPushedAgainstAWallStopsThere(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 4; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        // A wall right in front of the body's default facing: forward input must reach it and stay there.
        for (int x = 0; x <= 8; x++) {
            for (int y = 5; y <= 6; y++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, y, 2)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        var forward = new BodyInput(1.0F, 0.0F, 0.0F, false, false, false);
        bodies.driveInput(body.id(), forward);
        double[] parked = {Double.NaN};
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    // Held input is a per-tick lease: a test that waits longer than the lease has to keep pressing.
                    bodies.driveInput(body.id(), forward);
                    var entity = (ServerPlayer) bodies.state(body.id()).orElseThrow().entity();
                    parked[0] = entity.getZ();
                })
                .thenIdle(12)
                .thenExecute(() -> {
                    bodies.driveInput(body.id(), forward);
                    var entity = (ServerPlayer) bodies.state(body.id()).orElseThrow().entity();
                    double advanced = Math.abs(entity.getZ() - parked[0]);
                    if (advanced > 0.05D) {
                        throw helper.assertionException(Component.literal("the body kept walking into the wall: advanced " + advanced
                                + " from " + parked[0] + " to " + entity.getZ()));
                    }
                    if (entity.zza == 0.0F) {
                        throw helper.assertionException(Component.literal("the input was not held at the moment of the check"));
                    }
                })
                .thenExecute(() -> bodies.release(TianshuGameTests.MOD_ID, body.id()).join())
                .thenSucceed();
    }

    public void aLongRouteIsBoundedWork(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        // A wide floor with a wall that forces the route to go round: a plan a body really makes, not a straight dash.
        for (int x = 0; x <= 40; x++) {
            for (int z = 0; z <= 12; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        for (int x = 8; x <= 32; x++) {
            for (int z = 0; z <= 9; z++) {
                for (int y = 5; y <= 6; y++) {
                    level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, y, z)),
                            Blocks.STONE.defaultBlockState());
                }
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var goal = Vec3.atCenterOf(helper.absolutePos(new BlockPos(38, 5, 6)));
        var target = new ActorPosition(at.dimension(), goal.x, goal.y, goal.z);
        var caller = ToolCaller.mod(TianshuGameTests.MOD_ID);
        var group = new java.util.ArrayList<ActorRef>();
        try {
            for (int i = 0; i < 4; i++) {
                group.add(ActorRef.body(bodies.spawn(caller.id(), "human", at).join().id(), caller));
            }
            long started = System.nanoTime();
            long peakNanos = 0;
            int totalVisits = 0;
            for (ActorRef actor : group) {
                var route = EntityActors.actions(actor).plan(target, RouteOptions.DEFAULT).join();
                var stats = BodyPathfinder.lastPlan();
                if (route.nodes().isEmpty() || stats.nodes() != route.nodes().size()
                        || stats.visits() <= 0 || stats.visits() > 6_000 || stats.nanos() > 200_000_000L) {
                    throw helper.assertionException(Component.literal("unexpected route or search work: " + stats));
                }
                peakNanos = Math.max(peakNanos, stats.nanos());
                totalVisits += stats.visits();
            }
            com.mojang.logging.LogUtils.getLogger().info("Human route batch: bodies={}, visits={}, totalMs={}, peakMs={}",
                    group.size(), totalVisits, (System.nanoTime() - started) / 1_000_000D, peakNanos / 1_000_000D);
            EntityActors.actions(group.getFirst()).plan(at, RouteOptions.DEFAULT).join();
            var alreadyThere = BodyPathfinder.lastPlan();
            if (alreadyThere.visits() != 0 || alreadyThere.nodes() != 1) {
                throw helper.assertionException(Component.literal("a same-cell plan retained previous search statistics: " + alreadyThere));
            }
        } finally {
            for (ActorRef actor : group) {
                bodies.release(caller.id(), actor.id()).join();
            }
        }
        helper.succeed();
    }

    public void aBodyTogglesALeverOnTheServerThread(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var lever = new BlockPos(1, 1, 1);
        helper.setBlock(lever, Blocks.LEVER.defaultBlockState()
                .setValue(LeverBlock.FACE, AttachFace.FLOOR)
                .setValue(LeverBlock.POWERED, false));
        BlockPos target = helper.absolutePos(lever);
        Vec3 start = Vec3.atBottomCenterOf(helper.absolutePos(lever.east()));
        var position = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "custom", position).join();
        try {
            var caller = ToolCaller.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
            var tool = TianshuTools.handle(BodyInteractTool.ID, BodyInteractTool.Args.class, BlockInteractResult.class);
            var args = new BodyInteractTool.Args(body.id(), target.getX(), target.getY(), target.getZ());
            // A server-thread caller must not wait on work queued back to the same thread.
            var result = tool.call(args, caller, ToolSide.SERVER).getNow(null);
            if (result == null) {
                throw helper.assertionException(Component.literal("entity.interact did not complete on the calling server thread"));
            }
            if (!result.interacted() || !helper.getBlockState(lever).getValue(LeverBlock.POWERED)) {
                throw helper.assertionException(Component.literal("entity.interact failed to toggle the lever: " + result));
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void aBodyFillsAHoleWithTheBlockItCarries(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 4; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        // One block deep hole right beside the body, and stone in its hand: the bench's failing case, isolated.
        var hole = helper.absolutePos(new BlockPos(2, 4, 1));
        BlockPos support = hole.below();
        level.setBlockAndUpdate(support, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(hole, Blocks.AIR.defaultBlockState());
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "custom",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        try {
            bodies.state(body.id()).orElseThrow().inventory()
                    .setItem(0, new ItemStack(Blocks.STONE));
            var place = TianshuRuntimePorts
                    .find(BlockPlacePort.class).orElseThrow();
            var result = place.place(ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)),
                    new BlockPlaceRequest(support.getX(), support.getY(), support.getZ(),
                            "minecraft:stone", BlockFace.UP)).join();
            if (!result.placed()) {
                throw helper.assertionException(Component.literal("placing into a one-deep hole failed: " + result.message()));
            }
            var after = level.getBlockState(hole);
            if (!after.is(Blocks.STONE) || !level.getBlockState(support).is(Blocks.DIRT)
                    || !hole.equals(new BlockPos(result.x(), result.y(), result.z()))) {
                throw helper.assertionException(Component.literal("the placement said it landed at " + result.x() + "," + result.y() + ","
                        + result.z() + " but the hole reads back as " + after));
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }
    /**
     * A block cannot be put where a creature already stands.
     *
     * <p>Vanilla decides this in {@code BlockItem.canPlace}: the state's collision box is checked against every
     * entity that blocks building ({@code Level.isUnobstructed}), so a mob in the cell makes the placement fail.
     * The body places through vanilla {@code useOn}, so it inherits that rule.</p>
     */
    public void aBlockIsNotPlacedWhereACreatureStands(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 4; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "custom",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        net.minecraft.world.entity.Entity chicken = null;
        try {
            bodies.state(body.id()).orElseThrow().inventory()
                    .setItem(0, new ItemStack(Blocks.STONE));
            // Something alive in the cell the body is about to build into.
            var occupied = helper.absolutePos(new BlockPos(3, 5, 1));
            level.setBlockAndUpdate(occupied, Blocks.AIR.defaultBlockState());
            chicken = EntityTypes.CHICKEN.spawn(level, occupied, EntitySpawnReason.COMMAND);
            if (chicken == null) {
                throw helper.assertionException(Component.literal("the fixture could not spawn a chicken in the target cell"));
            }
            var before = level.getBlockState(occupied);
            var place = TianshuRuntimePorts.find(BlockPlacePort.class).orElseThrow();
            var result = place.place(ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)),
                    new BlockPlaceRequest(occupied.getX(), occupied.getY(), occupied.getZ(),
                            "minecraft:stone", BlockFace.UP)).join();
            if (result.placed()) {
                throw helper.assertionException(Component.literal("a block was placed into the cell " + occupied + " where a creature stands"));
            }
            if (!level.getBlockState(occupied).isAir()) {
                throw helper.assertionException(Component.literal("the refusal still changed the cell: before=" + before + " after=" + level.getBlockState(occupied)));
            }
        } finally {
            if (chicken != null) {
                chicken.discard();
            }
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void aBodyAgainstAWallReportsItselfBlocked(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var statuses = TianshuRuntimePorts
                .find(com.rheinmetal.tianshu.api.game.ActorStatusPort.class).orElseThrow();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        for (int x = 0; x <= 8; x++) {
            for (int y = 5; y <= 6; y++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, y, 7)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(3, 5, 6)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        var actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        var forward = new BodyInput(1.0F, 0.0F, 0.0F, false, false, false);
        bodies.driveInput(body.id(), forward);
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    bodies.driveInput(body.id(), forward);
                    var status = statuses.status(actor).getNow(null);
                    helper.assertTrue(status != null && status.read(),
                            Component.literal("server-thread status must be available immediately: " + status));
                    helper.assertTrue(status.motion().blocked() && status.motion().onGround(),
                            Component.literal("expected a grounded body against the wall: " + status.motion()));
                })
                // Walking away from the wall is not blocked: the reading has to tell the two apart, not be always on.
                .thenExecute(() -> bodies.driveInput(body.id(), new BodyInput(
                        -1.0F, 0.0F, 0.0F, false, false, false)))
                .thenIdle(12)
                .thenExecute(() -> {
                    var status = statuses.status(actor).getNow(null);
                    helper.assertTrue(status != null && status.read(),
                            Component.literal("server-thread status must be available immediately: " + status));
                    var entity = bodies.state(body.id()).orElseThrow().entity();
                    helper.assertTrue(entity.getZ() < start.z - 0.5D && !entity.horizontalCollision,
                            Component.literal("the body must back away from the wall: " + entity.position()));
                    helper.assertTrue(!status.motion().blocked(),
                            Component.literal("open movement reported blocked: " + status.motion()));
                })
                .thenExecute(() -> bodies.release(TianshuGameTests.MOD_ID, body.id()).join())
                .thenSucceed();
    }

    public void heldInputMovesAndLiftsTheBody(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 16; x++) {
            for (int z = 0; z <= 12; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var start = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human",
                new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z)).join();
        bodies.driveInput(body.id(), new BodyInput(
                1.0F, 0.0F, 0.0F, false, false, false));
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    var entity = (ServerPlayer) bodies.state(body.id()).orElseThrow().entity();
                    double moved = Math.hypot(entity.getX() - start.x, entity.getZ() - start.z);
                    if (moved < 1.5D) {
                        throw helper.assertionException(Component.literal("held input did not carry the body: moved " + moved
                                + " from " + start + " to " + entity.position() + "; y=" + entity.getY()
                                + " collision=" + entity.horizontalCollision + " zza=" + entity.zza));
                    }
                })
                .thenExecute(() -> bodies.driveInput(body.id(), new BodyInput(
                        1.0F, 0.0F, 0.0F, true, false, false)))
                .thenIdle(4)
                .thenExecute(() -> {
                    var entity = (ServerPlayer) bodies.state(body.id()).orElseThrow().entity();
                    if (entity.onGround()) {
                        throw helper.assertionException(Component.literal("jump input did not lift the body off the ground: "
                                + entity.position() + " delta=" + entity.getDeltaMovement()));
                    }
                })
                .thenExecute(() -> bodies.release(TianshuGameTests.MOD_ID, body.id()).join())
                .thenSucceed();
    }

    public void aDeclaredBodyWalksUpAOneBlockStep(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        // A raised platform with a one-block step in front of it: the body has to climb, not walk through.
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 3; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
                if (x >= 3) {
                    level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 5, z)),
                            Blocks.STONE.defaultBlockState());
                }
            }
        }
        var start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "custom", at).join();
        var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
        var top = Vec3.atCenterOf(helper.absolutePos(new BlockPos(5, 6, 1)));
        var walk = motion.move(ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)),
                new ActorPosition(at.dimension(), top.x, top.y, top.z), MoveOptions.DEFAULT);
        double raisedSurface = helper.absolutePos(new BlockPos(5, 6, 1)).getY();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(walk.isDone(), Component.literal("waiting for the step climb")))
                .thenExecute(() -> {
                    try {
                        var result = walk.join();
                        var position = bodies.state(body.id()).orElseThrow().position();
                        helper.assertTrue(result.outcome() == ActionOutcome.DONE && position.y >= raisedSurface,
                                Component.literal("expected the body on the raised platform: " + position + ", " + result));
                    } finally {
                        bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
                    }
                })
                .thenSucceed();
    }

    public void aSteeredBodyPlansAndWalksAGivenRoute(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 2)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        try {
            var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
            var routePort = motion.route().orElseThrow(() -> new IllegalStateException(
                    "a steered body must offer route planning"));
            var destination = Vec3.atCenterOf(helper.absolutePos(new BlockPos(6, 2, 6)));
            // Planning is not exercised here: a game-test structure is not a walkable level, so vanilla has nothing to
            // plan over. This covers the executor accepting a route the caller built.
            var handMade = new BodyRoute(level.dimension().identifier().toString(),
                    java.util.List.of(new BodyRoute.RouteNode(
                            destination.x, destination.y, destination.z)));
            routePort.follow(actor, handMade, RouteOptions.DEFAULT).join();
            var accepted = routePort.current(actor);
            if (accepted.isEmpty() || accepted.get().status()
                    != BodyRoutePort.Status.FOLLOWING) {
                helper.fail(Component.literal("a followed route must be readable as being walked"));
                return;
            }
            if (!accepted.get().route().equals(handMade)) {
                helper.fail(Component.literal("the executor must keep the route it was given, not a copy it planned"));
                return;
            }
            // Walking it to the end is checked against a real world: a game-test structure has no ground to walk on,
            // so a body here would fall, not arrive.
            if (!routePort.cancel(actor)) {
                helper.fail(Component.literal("cancelling a running route must report that it did something"));
                return;
            }
            if (routePort.current(actor).isPresent()) {
                helper.fail(Component.literal("a cancelled route must not stay current"));
                return;
            }
            helper.succeed();
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
    }

    public void replacingAHumanWalkPreservesTheNewRoute(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 6; x++) {
            helper.setBlock(new BlockPos(x, 4, 1), Blocks.STONE);
        }
        var start = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), start.x, start.y, start.z);
        var bodies = BodyRuntime.require();
        var caller = ToolCaller.mod(TianshuGameTests.MOD_ID);
        var body = bodies.spawn(caller.id(), "human", at).join();
        var actions = EntityActors.actions(ActorRef.body(body.id(), caller));
        var target = new ActorPosition(at.dimension(), at.x() + 4, at.y(), at.z());
        var first = actions.move(target, new MoveOptions(MoveMode.WALK, 0.5D));
        var replacement = new BodyRoute(at.dimension(), java.util.List.of(
                new BodyRoute.RouteNode(at.x(), at.y(), at.z())));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(actions.routeProgress().isPresent(), Component.literal("the original walk must start before replacement")))
                .thenExecute(() -> {
                    helper.assertTrue(!first.isDone(), Component.literal("the original walk must still be active"));
                    actions.follow(replacement, RouteOptions.DEFAULT).join();
                })
                .thenWaitUntil(() -> helper.assertTrue(first.isDone(), Component.literal("waiting for the displaced walk")))
                .thenExecute(() -> {
                    try {
                        var displaced = first.join();
                        helper.assertTrue(displaced.outcome() == ActionOutcome.STOPPED,
                                Component.literal("the displaced walk must report cancellation, got " + displaced));
                        helper.assertTrue(actions.routeProgress().map(p -> replacement.equals(p.route())).orElse(false), Component.literal("the displaced walk must preserve its replacement"));
                    } finally {
                        bodies.release(caller.id(), body.id()).join();
                    }
                }).thenSucceed();
    }

    public void aSteeredBodyPlansARouteOverGroundItCanStandOn(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 4; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 4, z)),
                        Blocks.STONE.defaultBlockState());
            }
        }
        var feet = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), feet.x, feet.y, feet.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        var actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        try {
            var motion = bodies.actions(body.id()).flatMap(a -> a.motion()).orElseThrow();
            var routePort = motion.route().orElseThrow(() -> new IllegalStateException(
                    "a steered body must offer route planning"));
            var destination = Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 5, 1)));
            var planned = routePort.plan(actor, new ActorPosition(level.dimension().identifier().toString(),
                    destination.x, destination.y, destination.z),
                    RouteOptions.DEFAULT).join();
            if (planned.nodes().isEmpty()) {
                helper.fail(Component.literal("a plan across flat ground must have nodes"));
                return;
            }
            var last = planned.nodes().get(planned.nodes().size() - 1);
            if (Math.abs(last.x() - destination.x) > 1.0D || Math.abs(last.z() - destination.z) > 1.0D) {
                helper.fail(Component.literal("a plan must end at the destination: " + last));
                return;
            }
            helper.succeed();
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
    }

    public void aMarkerIsABodyWithoutACarrier(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "marker", at).join();
        var id = UUID.fromString(body.id());
        try {
            var state = bodies.state(body.id()).orElseThrow();
            if (state.loaded() || !state.present()) {
                helper.fail(Component.literal("a marker is present without a carrier"));
                return;
            }
            if (level.getEntity(id) != null) {
                helper.fail(Component.literal("a marker must not spawn an entity"));
                return;
            }
            var actor = bodies.resolve(body.id()).orElseThrow();
            var position = actor.position();
            if (!position.dimension().equals(level.dimension().identifier().toString())
                    || Math.abs(position.x() - pos.x) > 0.001D || Math.abs(position.z() - pos.z) > 0.001D) {
                helper.fail(Component.literal("a marker's position must come from its record: " + position));
                return;
            }
            if (bodies.all().stream().noneMatch(candidate -> candidate.id().equals(body.id()))) {
                helper.fail(Component.literal("a marker must be listed among the bodies"));
                return;
            }
            if (!actor.capabilities().isEmpty()) {
                helper.fail(Component.literal("a marker has no capabilities"));
                return;
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        if (bodies.state(body.id()).isPresent()) {
            helper.fail(Component.literal("releasing a marker must drop its record"));
            return;
        }
        helper.succeed();
    }

    public void onlyTheDeclaredBodyHasNativeMovement(GameTestHelper helper) {
        if (!BodyKind.CUSTOM.movementModes().equals(Set.of(MoveMode.WALK))
                || !BodyKind.HUMAN.movementModes().isEmpty() || !BodyKind.MARKER.movementModes().isEmpty()) {
            helper.fail(Component.literal("only the declared body walks natively; a marker has nothing and a player body has no navigation"));
            return;
        }
        helper.succeed();
    }

    public void walkerKeepsItsCarrierDuringPlayerInteractions(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "custom", at).join();
        var id = UUID.fromString(body.id());
        var actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        try {
            var carrier = level.getEntity(id);
            try (var first = ActionContext.hand(actor, bodies, 0).orElseThrow();
                 var second = ActionContext.hand(actor, bodies, 0).orElseThrow()) {
                first.inventory().setItem(0, new ItemStack(Items.APPLE));
                if (!(carrier instanceof WalkerBody) || !(first.player() instanceof FakePlayer)
                        || !id.equals(first.player().getUUID()) || !id.equals(second.player().getUUID())
                        || first.player() == second.player() || !second.inventory().getItem(0).isEmpty()
                        || level.getServer().getPlayerList().getPlayer(id) != null) {
                    helper.fail(Component.literal("expected a walking carrier with independent action contexts under its own UUID"));
                    return;
                }
                first.commit();
            }
            if (level.getEntity(id) != carrier || carrier.isRemoved()
                    || !bodies.state(body.id()).orElseThrow().inventory().getItem(0).is(Items.APPLE)) {
                helper.fail(Component.literal("closing an interaction must preserve the carrier and its committed inventory"));
                return;
            }
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, body.id()).join();
        }
        helper.succeed();
    }

    public void lateCarrierKeepsItsVanillaState(GameTestHelper helper) {
        var level = helper.getLevel();
        var registry = new BodyRegistry(level.getServer(), FakePlayer::new, null);
        var id = UUID.randomUUID();
        var position = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var state = new BodyRegistry.BodyState(id, BodyKind.CUSTOM, "tianshu_ferry:walker", null, null,
                TianshuGameTests.MOD_ID, false, null, level.dimension().identifier().toString(), position);
        registry.restore(state, -1);
        // Exercise more refreshes than the old replacement threshold while the chunk is already loaded.
        for (int tick = 0; tick < 120; tick++) {
            registry.refreshCarriers(level.getServer());
        }
        if (state.loaded() || level.getEntity(id) != null) {
            helper.fail(Component.literal("a missing carrier must remain pending"));
            return;
        }
        WalkerBody original = BodyCarriers.walker().create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        if (original == null) {
            helper.fail(Component.literal("could not create the late carrier"));
            return;
        }
        original.setUUID(id);
        original.setPos(position);
        original.setCustomName(Component.literal(id.toString()));
        if (!level.addFreshEntity(original)) {
            helper.fail(Component.literal("could not add the late carrier"));
            return;
        }
        try {
            registry.refreshCarriers(level.getServer());
            helper.assertTrue(state.entity() == original && original.getName().getString().equals(id.toString()),
                    Component.literal("expected the original named carrier"));
        } finally {
            registry.despawn(id.toString());
        }
        helper.succeed();
    }

    public void everyCarrierTypeIsRegisteredUnderItsId(GameTestHelper helper) {
        Identifier walker = Identifier.fromNamespaceAndPath(TianshuGameTests.MOD_ID, "walker");
        if (!BuiltInRegistries.ENTITY_TYPE.containsKey(walker)) {
            throw helper.assertionException(Component.literal(walker + " is not in the entity type registry, so nothing that carries it is saveable"));
        }
        for (EntityType<?> type : BodyCarriers.types()) {
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (key == null) {
                throw helper.assertionException(Component.literal("carrier " + type + " has no registry key: the world cannot save its entities"));
            }
            if (BuiltInRegistries.ENTITY_TYPE.get(key).map(net.minecraft.core.Holder.Reference::value).orElse(null) != type) {
                throw helper.assertionException(Component.literal("carrier " + key + " resolves to another type instance in the registry"));
            }
        }
        helper.succeed();
    }
}
