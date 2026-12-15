package com.rheinmetal.tianshu.neoforge.gametest;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityTarget;
import com.rheinmetal.tianshu.api.entity.ItemUseTarget;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.mc.body.ActionContext;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.mc.host.PlayerLoginCache;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.Set;
import java.util.UUID;

final class BodyInteractionGameTests {

    static void entityUsePreservesReturnedItems(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "custom");
        try {
            var use = bodies.actions(actor.id()).orElseThrow().entityUse().orElseThrow();
            var inventory = bodies.state(actor.id()).orElseThrow().inventory();
            var stand = helper.spawn(EntityTypes.ARMOR_STAND, 2, 2, 1);
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            stand.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            var result = use.useOn(actor, stand.getStringUUID()).join();
            helper.assertTrue(result.outcome() == ActionOutcome.DONE
                            && stand.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET)
                            && stand.getItemBySlot(EquipmentSlot.CHEST).isEmpty()
                            && inventory.countItem(Items.IRON_CHESTPLATE) == 1,
                    Component.literal("an empty hand must receive the item at the centre of the stand"));

            // Vanilla returns a filled bucket outside the hand when the hand holds multiple empty buckets.
            var cow = helper.spawn(EntityTypes.COW, 1, 2, 2);
            inventory.setItem(12, new ItemStack(Items.BUCKET, 2));
            bodies.setActiveSlot(actor.id(), 12);
            use.useOn(actor, cow.getStringUUID()).join();
            helper.assertTrue(inventory.getItem(12).is(Items.BUCKET) && inventory.getItem(12).getCount() == 1
                            && inventory.countItem(Items.MILK_BUCKET) == 1,
                    Component.literal("milking must keep the remaining bucket and the returned milk"));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.succeed();
    }

    static void itemUseReplacesTheHeldStack(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "custom");
        try {
            var state = bodies.state(actor.id()).orElseThrow();
            var source = state.entity().blockPosition().below();
            state.level().setBlockAndUpdate(source, Blocks.WATER.defaultBlockState());
            state.entity().setXRot(90);
            state.inventory().setItem(12, new ItemStack(Items.BUCKET));
            bodies.setActiveSlot(actor.id(), 12);
            var use = bodies.actions(actor.id()).orElseThrow().itemUse().orElseThrow();
            var result = use.use(actor, ItemUseTarget.Air.INSTANCE, 0).getNow(null);
            helper.assertTrue(result != null && result.outcome() == ActionOutcome.DONE
                            && state.level().getFluidState(source).isEmpty(),
                    Component.literal("the bucket must collect the water source"));
            helper.assertTrue(state.inventory().getItem(12).is(Items.WATER_BUCKET)
                            && state.inventory().countItem(Items.WATER_BUCKET) == 1,
                    Component.literal("the filled bucket must replace the empty one in the active slot"));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.succeed();
    }

    static void entityActionsRespectDimensions(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var actor = spawn(helper, "human");
        try {
            var player = (ServerPlayer) bodies.state(actor.id()).orElseThrow().entity();
            var target = helper.spawn(EntityTypes.COW, 2, 2, 1);
            var nether = helper.getLevel().getServer().getLevel(Level.NETHER);
            helper.assertTrue(player.teleportTo(nether, player.getX(), player.getY(), player.getZ(), Set.of(), 0, 0, true)
                            && player.level() == nether, Component.literal("the actor must be in the Nether"));
            var actions = bodies.actions(actor.id()).orElseThrow();
            var id = target.getStringUUID();
            var use = actions.entityUse().orElseThrow().useOn(actor, id).join();
            var attack = actions.action().orElseThrow().attack(actor, new EntityTarget(id)).join();
            helper.assertTrue(use.outcome() == ActionOutcome.REJECTED && attack.outcome() == ActionOutcome.REJECTED,
                    Component.literal("nearby coordinates in another dimension must be out of reach"));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, actor.id()).join();
        }
        helper.succeed();
    }

    static void bodyPlayersReleaseTheirCaches(GameTestHelper helper) {
        var bodies = BodyRuntime.require();
        var server = helper.getLevel().getServer();
        var human = spawn(helper, "human");
        try {
            var id = UUID.fromString(human.id());
            helper.assertTrue(server.getPlayerList().getPlayer(id) != null && server.services().nameToIdCache().get(id).isEmpty(),
                    Component.literal("synthetic logins must stay out of the account cache"));
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, human.id()).join();
        }
        var custom = spawn(helper, "custom");
        ServerPlayer facade;
        try (var context = ActionContext.hand(custom, bodies, -1).orElseThrow()) {
            facade = context.player();
        } finally {
            bodies.release(TianshuGameTests.MOD_ID, custom.id()).join();
        }
        var players = server.getPlayerList();
        try {
            helper.assertTrue(players.getPlayerStats(facade) != facade.getStats()
                            && players.getPlayerAdvancements(facade) != facade.getAdvancements(),
                    Component.literal("a released carrier must leave no cached stats or advancements"));
        } finally {
            ((PlayerLoginCache) players).tianshu$discardUnregisteredPlayer(facade.getUUID());
        }
        helper.succeed();
    }

    private static ActorRef spawn(GameTestHelper helper, String kind) {
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(helper.getLevel().dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var body = BodyRuntime.require().spawn(TianshuGameTests.MOD_ID, kind, at).join();
        return ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
    }
}
