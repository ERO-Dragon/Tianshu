package com.rheinmetal.tianshu.neoforge.gametest;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BodyActions;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.ItemHoldState.Phase;
import com.rheinmetal.tianshu.api.entity.ItemUseTarget;
import com.rheinmetal.tianshu.api.game.BlockInteractRequest;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.client.tool.BodyActionTool;
import com.rheinmetal.tianshu.client.tool.BodyItemHoldTool;
import com.rheinmetal.tianshu.client.tool.BodyOperations;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;

@GameTestHolder(TianshuGameTests.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HeldItemGameTests {

    @GameTest(template = "plaza")
    public void releaseFiresOnceInTheNewDirection(GameTestHelper helper) {
        whileHolding(helper, Items.BOW, (player, actions) -> {
            var eye = player.getEyePosition();
            actions.look(new ActorPosition(player.level().dimension().location().toString(),
                    eye.x + 8, eye.y, eye.z)).join();
            String id = actions.itemHold().join().sessionId();
            var released = actions.endItemHold(id, true).join();
            helper.assertTrue(released.phase() == Phase.RELEASED && !player.isUsingItem(),
                    "releasing the bow must end vanilla use");
            helper.assertTrue(released.report() != null && released.report().lost().stream()
                            .anyMatch(entry -> entry.itemId().equals("minecraft:arrow") && entry.count() == 1),
                    "the receipt must account for the arrow");
            helper.assertTrue(actions.endItemHold(id, true).join().equals(released),
                    "retrying release must replay the same receipt");
            var arrows = player.serverLevel().getEntitiesOfClass(Arrow.class, player.getBoundingBox().inflate(3),
                    arrow -> arrow.getOwner() == player);
            try {
                helper.assertTrue(arrows.size() == 1 && arrows.getFirst().getDeltaMovement().normalize().x > 0.95,
                        "one arrow must leave the body towards the new aim");
                helper.assertTrue(player.getInventory().countItem(Items.ARROW) == 1,
                        "a retry must not consume a second arrow");
            } finally {
                arrows.forEach(Arrow::discard);
            }
        });
    }

    @GameTest(template = "plaza")
    public void cancelKeepsAmmunitionAndStaleReleaseCannotEndTheNextDraw(GameTestHelper helper) {
        whileHolding(helper, Items.BOW, (player, actions) -> {
            String id = actions.itemHold().join().sessionId();
            var cancelled = actions.endItemHold(id, false).join();
            helper.assertTrue(cancelled.phase() == Phase.CANCELLED && !player.isUsingItem(),
                    "cancelling must put the bow down");
            helper.assertTrue(player.getInventory().countItem(Items.ARROW) == 2
                            && player.serverLevel().getEntitiesOfClass(Arrow.class, player.getBoundingBox().inflate(3),
                            arrow -> arrow.getOwner() == player).isEmpty(),
                    "cancelling a fully drawn bow must not shoot");
            var next = actions.startItemHold().join();
            assertRefused(helper, actions.endItemHold(id, true), ToolError.INVALID_ARGS);
            helper.assertTrue(player.isUsingItem() && next.sessionId().equals(actions.itemHold().join().sessionId()),
                    "a delayed release must leave the next draw active");
            actions.endItemHold(next.sessionId(), false).join();
        });
    }

    @GameTest(template = "plaza")
    public void changingSlotsInterruptsAnActiveShield(GameTestHelper helper) {
        whileHolding(helper, Items.SHIELD, (player, actions) -> {
            helper.assertTrue(player.isBlocking(), "the carrier must actually block while the shield is raised");
            BodyRuntime.require().setActiveSlot(player.getStringUUID(), 0);
            var interrupted = actions.itemHold().join();
            helper.assertTrue(interrupted.phase() == Phase.INTERRUPTED && !player.isUsingItem(),
                    "changing the active slot must lower the shield and report interruption");
            helper.assertTrue(player.getMainHandItem().is(Items.STICK), "the selected hotbar slot must follow equip");
        });
    }

    @GameTest(template = "plaza")
    public void onlyChangesToTheHeldStackInterruptUse(GameTestHelper helper) {
        whileHolding(helper, Items.SHIELD, (player, actions) -> {
            String id = actions.itemHold().join().sessionId();
            var pos = player.blockPosition().east();
            player.serverLevel().setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
            player.serverLevel().setBlockAndUpdate(pos, Blocks.LEVER.defaultBlockState());
            var result = actions.interact(new BlockInteractRequest(pos.getX(), pos.getY(), pos.getZ())).join();
            helper.assertTrue(result.interacted() && actions.itemHold().join().phase() == Phase.HOLDING
                            && player.isBlocking(), "a harmless interaction must preserve the active hand");
            assertRefused(helper, actions.use(ItemUseTarget.Air.INSTANCE, 1), ToolError.BUSY);
            actions.drop(2, 1).join();
            var interrupted = actions.itemHold().join();
            helper.assertTrue(interrupted.phase() == Phase.INTERRUPTED && !player.isBlocking()
                            && actions.endItemHold(id, true).join().equals(interrupted),
                    "dropping the shield must be observable immediately without a tick or a release");
        });
    }

    @GameTest(template = "plaza")
    public void aBorrowedHandCannotStartANativeHold(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        try {
            bodies.give(actor.id(), new ItemStack(Items.SHIELD));
            bodies.setActiveSlot(actor.id(), 0);
            var actions = EntityActors.actions(actor);
            try (var borrowed = ActionContext.hand(actor, bodies, 0).orElseThrow()) {
                assertRefused(helper, actions.startItemHold(), ToolError.BUSY);
            }
            var started = actions.startItemHold().join();
            actions.endItemHold(started.sessionId(), false).join();
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void theToolSurfaceObservesAndCancelsTheSameSession(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        String consumer = "held_item_test";
        var actor = spawn(helper, "human", consumer);
        CapabilitySubscriptions.declare(consumer, CapabilitySubscription.atomicFrom(CapabilitySharing.BASE_PROVIDER));
        try {
            bodies.give(actor.id(), new ItemStack(Items.SHIELD));
            bodies.setActiveSlot(actor.id(), 0);
            var args = new JsonObject();
            args.addProperty("body", actor.id());
            var use = args.deepCopy();
            use.addProperty("action", "start");
            var start = TianshuTools.callJson(BodyItemHoldTool.ID, use, actor.caller(), ToolSide.SERVER).getNow(null);
            helper.assertTrue(start != null && start.get("ok").getAsBoolean(), "start result: " + start);
            var token = start.getAsJsonObject("result").get("sessionId");
            var read = TianshuTools.callJson(BodyActionTool.ID, args, actor.caller(), ToolSide.SERVER).getNow(null);
            helper.assertTrue(read != null && read.get("ok").getAsBoolean(), "action result: " + read);
            var state = read.getAsJsonObject("result");
            helper.assertTrue(token.equals(state.getAsJsonObject("itemHold").get("sessionId"))
                            && state.getAsJsonObject("operation").get("tool").getAsString().equals("entity.item.hold"),
                    "the read must refer to the same active use");
            use.addProperty("action", "cancel");
            use.add("sessionId", token);
            var end = TianshuTools.callJson(BodyItemHoldTool.ID, use, actor.caller(), ToolSide.SERVER).getNow(null);
            helper.assertTrue(end != null && end.get("ok").getAsBoolean()
                            && end.getAsJsonObject("result").get("phase").getAsString().equals("CANCELLED"),
                    "cancel result: " + end);
        } finally {
            CapabilitySubscriptions.withdraw(consumer);
            bodies.release(consumer, actor.id()).join();
        }
        helper.succeed();
    }

    @GameTest(template = "plaza", timeoutTicks = 450)
    public void abandonedUseTimesOutWithoutShooting(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        var actions = EntityActors.actions(actor);
        var player = (ServerPlayer) bodies.state(actor.id()).orElseThrow().entity();
        player.setGameMode(GameType.SURVIVAL);
        player.setNoGravity(true);
        player.getInventory().setItem(0, new ItemStack(Items.BOW));
        player.getInventory().setItem(1, new ItemStack(Items.ARROW));
        bodies.setActiveSlot(actor.id(), 0);
        var started = actions.startItemHold().join();
        helper.startSequence().thenIdle(started.limitTicks() + 1).thenExecute(() -> {
            try {
                var receipt = actions.endItemHold(started.sessionId(), true).join();
                helper.assertTrue(receipt.phase() == Phase.TIMED_OUT && !player.isUsingItem(),
                        "a late release must retrieve the timeout");
                helper.assertTrue(BodyOperations.current(actor.id()).isEmpty()
                                && player.getInventory().countItem(Items.ARROW) == 1,
                        "abandoning a bow must free the hand without shooting");
            } finally {
                bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
            }
        }).thenSucceed();
    }

    @GameTest(template = "plaza")
    public void aFoodUseFinishesOnceAndGivesTheHandBack(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        var actions = EntityActors.actions(actor);
        var player = (ServerPlayer) bodies.state(actor.id()).orElseThrow().entity();
        player.setGameMode(GameType.SURVIVAL);
        player.getFoodData().setFoodLevel(10);
        player.getInventory().setItem(0, new ItemStack(Items.APPLE, 2));
        bodies.setActiveSlot(actor.id(), 0);
        var started = actions.startItemHold().join();
        helper.startSequence().thenIdle(started.limitTicks() + 2).thenExecute(() -> {
            try {
                var finished = actions.itemHold().join();
                helper.assertTrue(finished.phase() == Phase.FINISHED && !player.isUsingItem(),
                        "the food must finish without a release call");
                helper.assertTrue(player.getFoodData().getFoodLevel() > 10
                                && player.getInventory().countItem(Items.APPLE) == 1,
                        "the real player must consume exactly one apple");
                helper.assertTrue(BodyOperations.current(actor.id()).isEmpty(), "the hand must be available again");
            } finally {
                bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
            }
        }).thenSucceed();
    }

    @GameTest(template = "plaza")
    public void releasingABodyFreesItsOperationSlot(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        try {
            bodies.give(actor.id(), new ItemStack(Items.SHIELD));
            bodies.setActiveSlot(actor.id(), 0);
            EntityActors.actions(actor).startItemHold().join();
            helper.assertTrue(BodyOperations.current(actor.id()).isPresent(),
                    "the hold must occupy the body's operation slot");
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.assertTrue(BodyOperations.current(actor.id()).isEmpty(),
                "releasing a body must immediately free the operation slot");
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void aCustomBodyDeclaresUnsupportedBeforeUse(GameTestHelper helper) {
        var actor = spawn(helper, "custom");
        try {
            var actions = EntityActors.actions(actor);
            helper.assertTrue(actions.itemHold().join().phase() == Phase.UNSUPPORTED,
                    "a custom carrier must declare that it cannot sustain use");
            assertRefused(helper, actions.startItemHold(), ToolError.UNSUPPORTED_ACTOR);
        } finally {
            BodyRuntime.require().release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.succeed();
    }

    private static ActorRef spawn(GameTestHelper helper, String kind) {
        return spawn(helper, kind, TianshuGameTests.MOD_ID);
    }

    private static ActorRef spawn(GameTestHelper helper, String kind, String owner) {
        var at = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var position = new ActorPosition(helper.getLevel().dimension().location().toString(), at.x, at.y, at.z);
        var body = BodyRuntime.require().spawn(owner, kind, position).join();
        return ActorRef.body(body.id(), ToolCaller.mod(owner));
    }

    private static void whileHolding(GameTestHelper helper, Item item, BiConsumer<ServerPlayer, BodyActions> check) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        try {
            var actions = EntityActors.actions(actor);
            var player = (ServerPlayer) bodies.state(actor.id()).orElseThrow().entity();
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().setItem(0, new ItemStack(Items.STICK));
            player.getInventory().setItem(2, new ItemStack(item));
            player.getInventory().setItem(3, new ItemStack(Items.ARROW, 2));
            bodies.setActiveSlot(actor.id(), 2);
            var started = actions.startItemHold().join();
            helper.assertTrue(started.phase() == Phase.HOLDING && player.getUseItem().is(item),
                    "the real player must start using the active hotbar slot");
            assertRefused(helper, actions.startItemHold(), ToolError.BUSY);
            // Let vanilla draw the bow fully or raise the shield across actual server ticks.
            helper.startSequence().thenIdle(24).thenExecute(() -> {
                try {
                    var current = actions.itemHold().join();
                    helper.assertTrue(current.phase() == Phase.HOLDING && current.elapsedTicks() >= 20
                                    && current.sessionId().equals(started.sessionId()),
                            "the same hold must be observable across calls");
                    check.accept(player, actions);
                } finally {
                    bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
                }
            }).thenSucceed();
        } catch (RuntimeException failure) {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
            throw failure;
        }
    }

    private static void assertRefused(GameTestHelper helper, CompletableFuture<?> call, ToolError expected) {
        try {
            call.join();
            helper.fail("expected " + expected + " but the call succeeded");
        } catch (CompletionException failure) {
            helper.assertTrue(failure.getCause() instanceof ToolException error && error.code() == expected,
                    "expected " + expected + ", got " + failure.getCause());
        }
    }
}
