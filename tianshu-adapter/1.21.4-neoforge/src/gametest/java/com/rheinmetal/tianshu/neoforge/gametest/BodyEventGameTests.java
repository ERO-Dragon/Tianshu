package com.rheinmetal.tianshu.neoforge.gametest;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BlockFace;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.client.tool.BodyActionTool;
import com.rheinmetal.tianshu.client.tool.BodyMineTool;
import com.rheinmetal.tianshu.client.tool.BodyOperations;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.rheinmetal.tianshu.protocol.payload.WorldEventTypes.*;

@GameTestHolder(TianshuGameTests.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BodyEventGameTests {
    @GameTest(template = "plaza", timeoutTicks = 200)
    public void bodyDamageAndControlChangesStayWithTheirSubject(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var session = WorldEventSession.current(ToolSide.SERVER);
        var owner = UUID.randomUUID();
        var controller = new BodyController(TianshuGameTests.MOD_ID, owner);
        var at = position(helper);
        var human = bodies.spawn(controller, "human", at).join();
        var custom = bodies.spawn(controller.moduleId(), "custom", at).join();
        var player = (ServerPlayer) bodies.state(human.id()).orElseThrow().entity();
        var mob = (LivingEntity) bodies.state(custom.id()).orElseThrow().entity();
        var seen = new ArrayList<WorldEventPayload>();
        var subscriptions = new ArrayList<Runnable>();
        try {
            for (var body : List.of(human, custom)) {
                for (String type : List.of(EVENT_BODY_DAMAGE_TAKEN, EVENT_BODY_ACCESS_CHANGED, EVENT_BODY_UNLOADED)) {
                    subscriptions.add(session.subscribe(type, body.id(), seen::add));
                }
            }
            float mobHealthBefore = mob.getHealth();
            boolean mobWasHurt = mob.hurtServer(helper.getLevel(), mob.damageSources().generic(), 2);
            helper.assertTrue(mobWasHurt, "the custom body rejected the damage source");
            helper.assertTrue(mob.getHealth() < mobHealthBefore,
                    "the custom body accepted damage without losing health: before=" + mobHealthBefore
                            + ", after=" + mob.getHealth());
            expect(seen, EVENT_BODY_DAMAGE_TAKEN, custom.id(), "", VALUE_AMOUNT, "2.0");

            float playerHealthBefore = player.getHealth();
            var playerDamage = player.damageSources().fellOutOfWorld();
            boolean playerWasHurt = player.hurtServer(helper.getLevel(), playerDamage, 1);
            helper.assertTrue(playerWasHurt, "the human body rejected the damage source");
            helper.assertTrue(player.getHealth() < playerHealthBefore,
                    "the human body accepted damage without losing health: before=" + playerHealthBefore
                            + ", after=" + player.getHealth());
            expect(seen, EVENT_BODY_DAMAGE_TAKEN, human.id(), owner.toString(), VALUE_HEALTH,
                    Float.toString(player.getHealth()));
            bodies.setAccess(human.id(), EntityAccess.TRUSTED);
            bodies.setAccess(human.id(), EntityAccess.TRUSTED);
            expect(seen, EVENT_BODY_ACCESS_CHANGED, human.id(), owner.toString(), VALUE_ACCESS, "TRUSTED");
            bodies.release(controller, human.id()).join();
            expect(seen, EVENT_BODY_UNLOADED, human.id(), owner.toString(), VALUE_ENTITY_UUID, human.id());
        } finally {
            subscriptions.forEach(Runnable::run);
            bodies.despawn(human.id());
            bodies.despawn(custom.id());
        }
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void onlyCommittedDeathsReleaseBodiesAndDropEquipment(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        String id = bodies.spawn(TianshuGameTests.MOD_ID, "custom", position(helper)).join().id();
        var state = bodies.state(id).orElseThrow();
        var mob = (LivingEntity) state.entity();
        var deaths = new ArrayList<WorldEventPayload>();
        var unsubscribe = WorldEventSession.current(ToolSide.SERVER).subscribe(EVENT_BODY_DEATH, id, deaths::add);
        try {
            bodies.setEquipment(id, EntitySlot.HEAD, new ItemStack(Items.IRON_HELMET));
            bodies.applyEquipment(state);
            cancelLethalHit(helper, mob);
        } catch (RuntimeException | Error failure) {
            unsubscribe.run();
            bodies.despawn(id);
            throw failure;
        }
        helper.startSequence().thenIdle(2).thenExecute(() -> {
            try {
                helper.assertTrue(deaths.isEmpty() && bodies.state(id).orElseThrow() == state
                                && mob.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),
                        "a cancelled death must preserve the body and its equipment");
                mob.kill(level);
                helper.assertTrue(mob.isDeadOrDying(), "the second hit must kill the custom body");
                helper.assertTrue(bodies.state(id).isEmpty(), "a dead custom body must leave the registry");
                expect(deaths, EVENT_BODY_DEATH, id, "", VALUE_ENTITY_UUID, id);
                int helmets = level.getEntitiesOfClass(ItemEntity.class, mob.getBoundingBox().inflate(4.0D),
                        drop -> drop.getItem().is(Items.IRON_HELMET))
                        .stream().mapToInt(drop -> drop.getItem().getCount()).sum();
                helper.assertValueEqual(helmets, 1, "equipment drops");
            } finally {
                unsubscribe.run();
                bodies.despawn(id);
            }
        }).thenSucceed();
    }

    @GameTest(template = "plaza")
    public void aDeadHumanLeavesThePlayerList(GameTestHelper helper) {
        var level = helper.getLevel();
        var bodies = BodyRuntime.require();
        String id = bodies.spawn(TianshuGameTests.MOD_ID, "human", position(helper)).join().id();
        var player = (ServerPlayer) bodies.state(id).orElseThrow().entity();
        var players = level.getServer().getPlayerList();
        var deaths = new ArrayList<WorldEventPayload>();
        var unsubscribe = WorldEventSession.current(ToolSide.SERVER).subscribe(EVENT_BODY_DEATH, id, deaths::add);
        try {
            cancelLethalHit(helper, player);
        } catch (RuntimeException | Error failure) {
            unsubscribe.run();
            bodies.despawn(id);
            throw failure;
        }
        helper.startSequence().thenExecute(() -> {
            helper.assertTrue(deaths.isEmpty() && bodies.state(id).isPresent()
                            && players.getPlayer(player.getUUID()) == player,
                    "a cancelled death must leave the same human online");
        }).thenIdle(22).thenExecute(() -> {
            player.kill(level);
            helper.assertTrue(player.isDeadOrDying(), "the second hit must kill the human");
        }).thenIdle(2).thenExecute(() -> {
            try {
                expect(deaths, EVENT_BODY_DEATH, id, "", VALUE_ENTITY_UUID, id);
                helper.assertTrue(bodies.state(id).isEmpty() && players.getPlayer(player.getUUID()) == null,
                        "the registry and player list must release a dead human together");
            } finally {
                unsubscribe.run();
                bodies.despawn(id);
            }
        }).thenSucceed();
    }

    private static void cancelLethalHit(GameTestHelper helper, LivingEntity entity) {
        Consumer<LivingDeathEvent> prevent = event -> {
            if (event.getEntity() == entity) {
                event.setCanceled(true);
                entity.setHealth(1.0F);
            }
        };
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, prevent);
        try {
            // Leave room for kill() to exceed this hit during vanilla's damage cooldown.
            entity.hurtServer(helper.getLevel(), entity.damageSources().fellOutOfWorld(), entity.getMaxHealth() * 2);
            helper.assertTrue(entity.isAlive() && entity.getHealth() == 1.0F, "expected a late death cancellation");
        } finally {
            NeoForge.EVENT_BUS.unregister(prevent);
        }
    }

    @GameTest(template = "plaza")
    public void partialPickupAndBorrowedToolBreakReportCommittedQuantities(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var session = WorldEventSession.current(ToolSide.SERVER);
        var caller = ToolCaller.mod(TianshuGameTests.MOD_ID);
        var body = bodies.spawn(caller.id(), "human", position(helper)).join();
        var player = (ServerPlayer) bodies.state(body.id()).orElseThrow().entity();
        var seen = new ArrayList<WorldEventPayload>();
        var pickup = session.subscribe(EVENT_BODY_ITEM_PICKUP, body.id(), seen::add);
        var broken = session.subscribe(EVENT_BODY_EQUIPMENT_BROKEN, body.id(), seen::add);
        var drop = new ItemEntity(helper.getLevel(), player.getX(), player.getY(), player.getZ(),
                new ItemStack(Items.DIAMOND, 5));
        try {
            for (int slot = 1; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
            player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 62));
            helper.getLevel().addFreshEntity(drop);
            drop.playerTouch(player);
            expect(seen, EVENT_BODY_ITEM_PICKUP, body.id(), "", VALUE_COUNT, "2");
            var tool = new ItemStack(Items.IRON_PICKAXE);
            tool.setDamageValue(tool.getMaxDamage() - 1);
            player.getInventory().setItem(0, tool);
            var actor = ActorRef.body(body.id(), caller);
            try (var discarded = ActionContext.hand(actor, bodies, 0).orElseThrow()) {
                discarded.player().onEquippedItemBroken(Items.IRON_PICKAXE, EquipmentSlot.MAINHAND);
            }
            if (!seen.isEmpty()) throw new AssertionError("discarded borrowed inventory emitted " + seen);
            try (var context = ActionContext.hand(actor, bodies, 0).orElseThrow()) {
                context.player().getAbilities().instabuild = false;
                context.player().getMainHandItem().hurtAndBreak(1, context.player(), EquipmentSlot.MAINHAND);
                if (!seen.isEmpty()) throw new AssertionError("uncommitted inventory emitted " + seen);
                context.commit();
                context.commit();
            }
            expect(seen, EVENT_BODY_EQUIPMENT_BROKEN, body.id(), "", VALUE_ITEM_ID, "minecraft:iron_pickaxe");
        } finally {
            pickup.run();
            broken.run();
            drop.discard();
            bodies.despawn(body.id());
        }
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void stoppingAnActiveMineKeepsTheBlockAndItsReceipt(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", position(helper)).join();
        var caller = ToolCaller.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        var target = helper.absolutePos(new BlockPos(2, 2, 1));
        helper.getLevel().setBlockAndUpdate(target, Blocks.OBSIDIAN.defaultBlockState());
        bodies.give(body.id(), new ItemStack(Items.DIAMOND_PICKAXE));
        bodies.setActiveSlot(body.id(), 0);
        var events = new ArrayList<WorldEventPayload>();
        var unsubscribe = WorldEventSession.current(ToolSide.SERVER)
                .subscribe(EVENT_BODY_BLOCK_BROKEN, body.id(), events::add);
        var args = new JsonObject();
        args.addProperty("x", target.getX());
        args.addProperty("y", target.getY());
        args.addProperty("z", target.getZ());
        var call = TianshuTools.callHandled(BodyMineTool.ID, args, caller, ToolSide.SERVER);
        helper.startSequence().thenIdle(5).thenExecute(() -> {
            var read = TianshuTools.callJson(BodyActionTool.ID, new JsonObject(), caller, ToolSide.SERVER).getNow(null);
            helper.assertTrue(read != null && read.get("ok").getAsBoolean(), "action query: " + read);
            var operation = read.getAsJsonObject("result").getAsJsonObject("operation");
            helper.assertTrue(operation != null && operation.get("progress").getAsDouble() > 0,
                    "mining must be in progress: " + read);
            helper.assertTrue(call.requestStop() && !call.result().isDone(),
                    "the request must leave the original call pending for the next server tick");
        }).thenIdle(2).thenExecute(() -> {
            try {
                var answer = call.result().getNow(null);
                helper.assertTrue(answer != null && !answer.get("ok").getAsBoolean()
                                && answer.get("code").getAsString().equals("CANCELLED")
                                && answer.getAsJsonObject("report").get("outcome").getAsString().equals("STOPPED"),
                        "the stopped mine must have its original receipt: " + answer);
                helper.assertTrue(helper.getLevel().getBlockState(target).is(Blocks.OBSIDIAN)
                                && events.isEmpty() && BodyOperations.current(body.id()).isEmpty(),
                        "a stopped mine must release the body without producing a break event");
            } finally {
                unsubscribe.run();
                bodies.despawn(body.id());
            }
        }).thenSucceed();
    }

    @GameTest(template = "plaza")
    public void placingAndBreakingReportOnlyCommittedBlocks(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", position(helper)).join();
        var actions = EntityActors.actions(ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID)));
        var target = helper.absolutePos(new BlockPos(2, 2, 1));
        var level = helper.getLevel();
        level.setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
        bodies.give(body.id(), new ItemStack(Items.SLIME_BLOCK));
        var events = new ArrayList<WorldEventPayload>();
        var session = WorldEventSession.current(ToolSide.SERVER);
        var placed = session.subscribe(EVENT_BODY_BLOCK_PLACED, body.id(), events::add);
        var broken = session.subscribe(EVENT_BODY_BLOCK_BROKEN, body.id(), events::add);
        var result = actions.place(new BlockPlaceRequest(target.getX(), target.getY(), target.getZ(),
                "minecraft:slime_block", BlockFace.UP)).join();
        helper.assertTrue(result.placed() && level.getBlockState(target).is(Blocks.SLIME_BLOCK), result.message());
        expect(events, EVENT_BODY_BLOCK_PLACED, body.id(), "", VALUE_BLOCK_ID, "minecraft:slime_block");
        var mine = actions.mine(new BlockTarget(level.dimension().location().toString(),
                target.getX(), target.getY(), target.getZ()));
        helper.startSequence().thenIdle(4).thenExecute(() -> {
            try {
                helper.assertTrue(mine.isDone() && level.getBlockState(target).isAir(), "the block must be gone");
                expect(events, EVENT_BODY_BLOCK_BROKEN, body.id(), "", VALUE_BLOCK_ID, "minecraft:slime_block");
            } finally {
                placed.run();
                broken.run();
                bodies.despawn(body.id());
            }
        }).thenSucceed();
    }

    private static ActorPosition position(GameTestHelper helper) {
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        return new ActorPosition(helper.getLevel().dimension().location().toString(), pos.x, pos.y, pos.z);
    }

    private static void expect(List<WorldEventPayload> events, String type, String body, String owner,
                               String field, String value) {
        if (events.size() != 1) throw new GameTestAssertException("expected exactly one " + type + ", received " + events);
        var event = events.removeFirst();
        if (!event.eventType().equals(type) || !owner.equals(event.playerId())
                || !body.equals(event.values().get(VALUE_ENTITY_UUID)) || !value.equals(event.values().get(field))) {
            throw new GameTestAssertException("incorrect body event " + event);
        }
    }
}
