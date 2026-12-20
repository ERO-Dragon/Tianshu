package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.MachineOpRequest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;

/** Exercises the same slot addressing and settlement used by the server port, with real item components. */
public final class ItemStoreTransferGameTests {
    private static final ContainerTransferRequest TAKE = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, true);
    private static final ContainerTransferRequest PUT = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, false);

    public static void furnaceInsertionHonorsCapacityAndPreservesTheRemainder(GameTestHelper helper) {
        FurnaceBlockEntity furnace = new FurnaceBlockEntity(BlockPos.ZERO, Blocks.FURNACE.defaultBlockState()) {
            @Override
            public int getMaxStackSize() {
                return 4;
            }
        };
        SimpleContainer actor = new SimpleContainer(1);
        actor.setItem(0, new ItemStack(Items.RAW_IRON, 6));
        MachineOpRequest request = new MachineOpRequest(0, 0, 0, "insert_input", 0);

        var first = BlockMachineSource.insert(actor, helper.getLevel(), furnace, 0, "minecraft:furnace", request);
        helper.assertTrue(first.moved() == 4 && furnace.getItem(0).getCount() == 4
                && actor.getItem(0).getCount() == 2,
                Component.literal("an empty input slot must respect the furnace limit"));

        furnace.removeItem(0, 1);
        var second = BlockMachineSource.insert(actor, helper.getLevel(), furnace, 0, "minecraft:furnace", request);
        helper.assertTrue(second.moved() == 1 && furnace.getItem(0).getCount() == 4
                && actor.getItem(0).getCount() == 1,
                Component.literal("merging must debit only the remaining space"));
        helper.succeed();
    }

    public static void partialTransfersPreserveBothSlots(GameTestHelper helper) {
        SimpleContainer actor = new SimpleContainer(3);
        SimpleContainer chest = new SimpleContainer(2);
        ItemStore store = new ContainerStore(chest);
        actor.setItem(2, new ItemStack(Items.DIAMOND, 63));
        chest.setItem(1, new ItemStack(Items.DIAMOND, 5));

        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 1,
                Component.literal("partial take"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 64, Component.literal("actor after taking"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 4, Component.literal("chest after taking"));

        actor.setItem(2, new ItemStack(Items.DIAMOND, 5));
        chest.setItem(1, new ItemStack(Items.DIAMOND, 63));
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, PUT).moved(), 1,
                Component.literal("partial deposit"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 4, Component.literal("actor after depositing"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 64, Component.literal("chest after depositing"));
        helper.succeed();
    }

    public static void failedContainerWritesRestoreBothSlots(GameTestHelper helper) {
        SimpleContainer actor = new SimpleContainer(3);
        actor.setItem(2, new ItemStack(Items.DIAMOND, 5));
        IllegalStateException failure = new IllegalStateException("test write failed");
        SimpleContainer chest = new SimpleContainer(2) {
            @Override
            public void setChanged() {
                if (getItem(1).getCount() > 2) {
                    throw failure;
                }
                super.setChanged();
            }
        };
        chest.setItem(1, new ItemStack(Items.DIAMOND, 2));
        try {
            ContainerTransferSource.move(actor, new ContainerStore(chest), PUT);
            helper.fail(Component.literal("the target write should have failed"));
            return;
        } catch (IllegalStateException expected) {
            helper.assertTrue(expected == failure, Component.literal("original write failure"));
        }
        helper.assertValueEqual(actor.getItem(2).getCount(), 5, Component.literal("source restored"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 2, Component.literal("target restored"));

        SimpleContainer limited = new SimpleContainer(2) {
            @Override
            public void setItem(int slot, ItemStack stack) {
                super.setItem(slot, stack.copyWithCount(Math.min(2, stack.getCount())));
            }
        };
        helper.assertValueEqual(ContainerTransferSource.move(actor, new ContainerStore(limited), PUT).moved(),
                0, Component.literal("silently clamped write"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 5, Component.literal("source after clamped write"));
        helper.assertTrue(limited.getItem(1).isEmpty(), Component.literal("target after clamped write"));
        helper.succeed();
    }

    /** A write that throws once: the transfer must put both sides back the way they were. */
    public static void restoresBothStoresWhenTargetWriteThrows(GameTestHelper helper) {
        SimpleContainer source = new SimpleContainer(1);
        source.setItem(0, new ItemStack(Items.DIAMOND, 5));

        ThrowOnceContainer target = new ThrowOnceContainer();
        target.setItem(0, new ItemStack(Items.DIAMOND, 2));
        target.failNextChange();

        try {
            ItemStoreTransfer.move(new ContainerStore(source), 0, new ContainerStore(target), 0, 3);
            helper.fail(Component.literal("the transfer should propagate the target write failure"));
            return;
        } catch (IllegalStateException expected) {
            if (source.getItem(0).getCount() != 5 || target.getItem(0).getCount() != 2) {
                helper.fail(Component.literal("a failed transfer must restore both stores"));
                return;
            }
        }

        helper.succeed();
    }

    private static final class ThrowOnceContainer extends SimpleContainer {
        private boolean failNextChange;

        private ThrowOnceContainer() {
            super(1);
        }

        private void failNextChange() {
            failNextChange = true;
        }

        @Override
        public void setChanged() {
            if (failNextChange) {
                failNextChange = false;
                throw new IllegalStateException("container change failed");
            }
            super.setChanged();
        }
    }
}
