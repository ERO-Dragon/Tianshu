package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.ItemComponents;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoriesTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ItemComponents.bind();
    }

    @Test
    void restoresEveryChangedSlotFromATransactionSnapshot() {
        SimpleContainer inventory = new SimpleContainer(4);
        inventory.setItem(0, new ItemStack(Items.STONE, 12));
        ItemStack[] before = Inventories.snapshot(inventory, inventory.getContainerSize());
        RuntimeException failure = new RuntimeException();

        inventory.setItem(0, new ItemStack(Items.STONE, 3));
        inventory.setItem(2, new ItemStack(Items.DIRT, 7));
        Inventories.restore(inventory, before, failure);

        assertEquals(12, inventory.getItem(0).getCount());
        assertTrue(inventory.getItem(2).isEmpty());
    }
}
