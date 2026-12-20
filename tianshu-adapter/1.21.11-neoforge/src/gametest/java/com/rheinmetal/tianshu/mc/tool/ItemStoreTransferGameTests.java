package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.MachineOpRequest;
import com.rheinmetal.tianshu.neoforge.integration.NeoForgeItemStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.ItemStacksResourceHandler;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;

/** Exercises the same slot addressing and settlement used by the server port, with real item components. */
public final class ItemStoreTransferGameTests {
    private static final ContainerTransferRequest TAKE = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, true);
    private static final ContainerTransferRequest PUT = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, false);

    public static void furnaceInsertionHonorsCapacityAndPreservesTheRemainder(GameTestHelper helper) {
        FurnaceBlockEntity furnace = new FurnaceBlockEntity(BlockPos.ZERO, Blocks.FURNACE.defaultBlockState()) {
            @Override
            public int getMaxStackSize(ItemStack stack) {
                return 4;
            }
        };
        SimpleContainer actor = new SimpleContainer(1);
        actor.setItem(0, new ItemStack(Items.RAW_IRON, 6));
        MachineOpRequest request = new MachineOpRequest(0, 0, 0, "insert_input", 0);

        var first = BlockMachineSource.insert(actor, furnace, 0, "minecraft:furnace", request,
                "the input slot is full");
        helper.assertTrue(first.moved() == 4 && furnace.getItem(0).getCount() == 4
                && actor.getItem(0).getCount() == 2,
                Component.literal("an empty input slot must respect the furnace limit"));

        furnace.removeItem(0, 1);
        var second = BlockMachineSource.insert(actor, furnace, 0, "minecraft:furnace", request,
                "the input slot is full");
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

        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 1, Component.literal("partial take"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 64, Component.literal("actor after taking"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 4, Component.literal("chest after taking"));

        actor.setItem(2, new ItemStack(Items.DIAMOND, 5));
        chest.setItem(1, new ItemStack(Items.DIAMOND, 63));
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, PUT).moved(), 1, Component.literal("partial deposit"));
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

        SimpleContainer differentItem = new SimpleContainer(2);
        differentItem.setItem(1, new ItemStack(Items.EMERALD, 5));
        helper.assertValueEqual(0, ContainerTransferSource.move(actor, new ContainerStore(differentItem), PUT).moved(),
                Component.literal("different target item"));
        helper.assertValueEqual(5, actor.getItem(2).getCount(), Component.literal("source after item refusal"));
        helper.assertValueEqual(5, differentItem.getItem(1).getCount(), Component.literal("target after item refusal"));

        SimpleContainer locked = new SimpleContainer(2) {
            @Override
            public boolean canTakeItem(Container target, int slot, ItemStack stack) {
                return false;
            }
        };
        locked.setItem(1, new ItemStack(Items.DIAMOND, 5));
        helper.assertValueEqual(0, ContainerTransferSource.move(actor, new ContainerStore(locked), TAKE).moved(),
                Component.literal("refused debit"));
        helper.assertValueEqual(5, actor.getItem(2).getCount(), Component.literal("no credit after refusal"));
        helper.assertValueEqual(5, locked.getItem(1).getCount(), Component.literal("source restored"));
        helper.succeed();
    }

    public static void machineTransfersCommitOnlyMatchingAmounts(GameTestHelper helper) {
        SimpleContainer actor = new SimpleContainer(3);
        actor.setItem(2, new ItemStack(Items.DIAMOND, 63));
        ItemStacksResourceHandler machine = new ItemStacksResourceHandler(2) {
            @Override
            public int extract(int index, ItemResource resource, int amount, TransactionContext transaction) {
                // This machine dispenses pairs. It refuses the final debit if only one item fits.
                return amount < 2 ? 0 : super.extract(index, resource, 2, transaction);
            }

            @Override
            public int insert(int index, ItemResource resource, int amount, TransactionContext transaction) {
                return super.insert(index, resource, Math.min(2, amount), transaction);
            }
        };
        ItemStore store = new NeoForgeItemStore(machine);
        machine.set(1, ItemResource.of(Items.EMERALD), 5);
        helper.assertValueEqual(0, ContainerTransferSource.move(actor, store, PUT).moved(),
                Component.literal("different machine item"));
        helper.assertValueEqual(63, actor.getItem(2).getCount(), Component.literal("machine refusal preserves actor"));
        helper.assertValueEqual(5, machine.getAmountAsInt(1), Component.literal("machine refusal preserves target"));

        machine.set(1, ItemResource.of(Items.DIAMOND), 5);
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 0, Component.literal("refused debit"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 63, Component.literal("no credit after refusal"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 5, Component.literal("machine restored"));

        actor.setItem(2, new ItemStack(Items.DIAMOND, 60));
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 2, Component.literal("limited extraction"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 62, Component.literal("only extracted items credited"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 3, Component.literal("machine debited"));

        // The slot advertises more space than this operation accepts. Roll back both partial writes.
        helper.assertValueEqual(0, ContainerTransferSource.move(actor, store, PUT).moved(),
                Component.literal("silently clamped write"));
        helper.assertValueEqual(62, actor.getItem(2).getCount(), Component.literal("source after clamped write"));
        helper.assertValueEqual(3, machine.getAmountAsInt(1), Component.literal("machine restored"));

        machine.set(1, ItemResource.of(Items.DIAMOND), 63);
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, PUT).moved(), 1, Component.literal("limited insertion"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 61, Component.literal("only accepted items debited"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 64, Component.literal("machine credited"));
        machineWriteFailuresRespectCommit(helper);
        helper.succeed();
    }

    private static void machineWriteFailuresRespectCommit(GameTestHelper helper) {
        SimpleContainer actor = new SimpleContainer(3);
        actor.setItem(2, new ItemStack(Items.DIAMOND, 5));
        IllegalStateException failure = new IllegalStateException();
        ItemStacksResourceHandler machine = new ItemStacksResourceHandler(2) {
            @Override
            public int insert(int index, ItemResource resource, int amount, TransactionContext transaction) {
                super.insert(index, resource, amount, transaction);
                throw failure;
            }
        };
        try {
            ContainerTransferSource.move(actor, new NeoForgeItemStore(machine), PUT);
            helper.fail(Component.literal("the target write should have failed"));
            return;
        } catch (IllegalStateException expected) {
            helper.assertTrue(expected == failure, Component.literal("original write failure"));
        }
        helper.assertValueEqual(5, actor.getItem(2).getCount(), Component.literal("source restored"));
        helper.assertValueEqual(0, machine.getAmountAsInt(1), Component.literal("machine restored"));

        // A root-commit listener runs after both slots have committed. Its exception must not refund the actor.
        ItemStacksResourceHandler listener = new ItemStacksResourceHandler(2) {
            @Override
            protected void onContentsChanged(int index, ItemStack previousContents) {
                throw failure;
            }
        };
        try {
            ContainerTransferSource.move(actor, new NeoForgeItemStore(listener), PUT);
            helper.fail(Component.literal("the target write should have failed"));
            return;
        } catch (RuntimeException expected) {
            helper.assertTrue(expected.getCause() == failure, Component.literal("original write failure"));
        }
        helper.assertTrue(actor.getItem(2).isEmpty(), Component.literal("only accepted items debited"));
        helper.assertValueEqual(5, listener.getAmountAsInt(1), Component.literal("machine credited"));
    }
}
