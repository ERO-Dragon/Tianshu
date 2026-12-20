package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.ItemComponents;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CraftSettlementTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 26.x binds item components from data, which a bare JVM test never loads.
        ItemComponents.bind();
    }

    private static final class Actor implements ToolActor {
        final SimpleContainer bag = new SimpleContainer(36);
        final List<ItemStack> dropped = new ArrayList<>();
        int dropLimit = Integer.MAX_VALUE;
        public Container inventory() { return bag; }
        public int activeSlot() { return -1; }
        public Vec3 position() { return Vec3.ZERO; }
        public boolean operator() { return false; }
        public ServerLevel level() { return null; }
        // This double exists for the inventory arithmetic only, so it is never asked for the living entity behind it.
        public LivingEntity living() { return null; }
        public Drop drop(ItemStack stack) {
            if (dropped.size() >= dropLimit) {
                throw new IllegalStateException("drop refused");
            }
            dropped.add(stack);
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            return new Drop(new DroppedItem(id, stack.getCount()), () -> dropped.remove(stack));
        }
    }

    @Test
    void anExactIngredientCanDisplaceAnEarlierFlexibleOne() {
        var inventory = new SimpleContainer(new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.BIRCH_PLANKS));
        var either = net.minecraft.world.item.crafting.Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var oak = net.minecraft.world.item.crafting.Ingredient.of(Items.OAK_PLANKS);
        assertArrayEquals(new int[]{1, 0}, CraftSource.assignIngredients(inventory, List.of(either, oak)));
    }

    @Test
    void partialFitDropsOnlyTheRemainingOutput() {
        Actor actor = new Actor();
        for (int i = 0; i < 36; i++) actor.bag.setItem(i, new ItemStack(Items.STONE, 64));
        actor.bag.setItem(0, new ItemStack(Items.OAK_LOG, 2));
        actor.bag.setItem(1, new ItemStack(Items.OAK_PLANKS, 62));
        List<DroppedItem> drops = CraftSource.settle(actor, new int[]{0}, new ItemStack(Items.OAK_PLANKS, 4), List.of());
        assertEquals(List.of(new DroppedItem("minecraft:oak_planks", 2)), drops);
        assertEquals(64, actor.bag.getItem(1).getCount());
        assertEquals(1, actor.bag.getItem(0).getCount());
        assertEquals(1, actor.dropped.size());
        assertTrue(actor.dropped.getFirst().is(Items.OAK_PLANKS));
        assertEquals(2, actor.dropped.getFirst().getCount());
    }

    @Test
    void aRefusedRemainderRevertsInputsStoredOutputAndEarlierDrops() {
        Actor actor = new Actor();
        for (int slot = 0; slot < 36; slot++) {
            actor.bag.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        actor.bag.setItem(0, new ItemStack(Items.OAK_LOG, 2));
        actor.bag.setItem(1, new ItemStack(Items.OAK_PLANKS, 62));
        actor.dropLimit = 1;
        assertThrows(IllegalStateException.class, () -> CraftSource.settle(actor, new int[]{0},
                new ItemStack(Items.OAK_PLANKS, 4), List.of(new ItemStack(Items.BUCKET))));
        assertEquals(2, actor.bag.countItem(Items.OAK_LOG));
        assertEquals(62, actor.bag.countItem(Items.OAK_PLANKS));
        assertTrue(actor.dropped.isEmpty());
    }

    @Test
    void emptyMilkBucketsReturnAlongsideTheCake() {
        Actor actor = new Actor();
        for (int i = 0; i < 3; i++) actor.bag.setItem(i, new ItemStack(Items.MILK_BUCKET));
        var bucket = new ItemStack(Items.BUCKET);
        CraftSource.settle(actor, new int[]{0, 1, 2}, new ItemStack(Items.CAKE), List.of(bucket, bucket, bucket));
        assertEquals(3, actor.bag.countItem(Items.BUCKET));
        assertEquals(1, actor.bag.countItem(Items.CAKE));
        assertEquals(0, actor.bag.countItem(Items.MILK_BUCKET));
        assertTrue(actor.dropped.isEmpty());
    }
}
