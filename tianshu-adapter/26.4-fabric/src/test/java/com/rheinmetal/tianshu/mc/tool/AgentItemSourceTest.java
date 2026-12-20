package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.ItemComponents;
import com.rheinmetal.tianshu.api.entity.PickedItem;
import com.rheinmetal.tianshu.api.entity.PickupResult;
import com.rheinmetal.tianshu.api.game.ActionReport;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentItemSourceTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 26.x binds item components from data, which a bare JVM test never loads.
        ItemComponents.bind();
    }

    @Test
    void aBlockedStackDoesNotHideLaterItemsThatCanMerge() {
        var inventory = new SimpleContainer(36);
        for (int slot = 0; slot < 36; slot++) {
            inventory.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        inventory.setItem(0, new ItemStack(Items.OAK_LOG, 62));
        var pickup = new AgentItemSource.Pickup(inventory);
        assertEquals(0, pickup.store(new ItemStack(Items.DIRT)));
        assertTrue(pickup.result().items().isEmpty());
        assertEquals(PickupResult.Reason.NO_SPACE, pickup.result().reason());
        assertEquals(2, pickup.store(new ItemStack(Items.OAK_LOG, 3)));
        assertEquals(64, inventory.countItem(Items.OAK_LOG));
        var result = pickup.result().withReport(ActionReport.NONE);
        assertEquals(PickupResult.Reason.NO_SPACE, result.reason());
        assertEquals(List.of(new PickedItem("minecraft:oak_log", 2)), result.items());
    }

    @Test
    void partialStackAloneExplainsWhyItemsRemain() {
        var inventory = new SimpleContainer(36);
        for (int slot = 0; slot < 36; slot++) {
            inventory.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        inventory.setItem(0, new ItemStack(Items.STONE, 63));
        var pickup = new AgentItemSource.Pickup(inventory);
        assertEquals(1, pickup.store(new ItemStack(Items.STONE, 2)));
        assertEquals(PickupResult.Reason.NO_SPACE, pickup.result().reason());
    }

    @Test
    void emptyAndFullyCollectedAreDistinctFromUnknownProviderData() {
        var pickup = new AgentItemSource.Pickup(new SimpleContainer(36));
        assertEquals(PickupResult.Reason.NOTHING_IN_RANGE, pickup.result().reason());
        assertNull(new PickupResult(List.of()).reason());
        assertEquals(2, pickup.store(new ItemStack(Items.OAK_LOG, 2)));
        assertEquals(3, pickup.store(new ItemStack(Items.OAK_LOG, 3)));
        assertEquals(PickupResult.Reason.NONE, pickup.result().reason());
        assertEquals(List.of(new PickedItem("minecraft:oak_log", 5)), pickup.result().items());
    }
}
