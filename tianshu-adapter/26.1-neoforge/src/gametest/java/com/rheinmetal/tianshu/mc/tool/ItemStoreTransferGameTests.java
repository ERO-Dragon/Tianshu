package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.neoforge.integration.NeoForgeItemStore;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.ItemStacksResourceHandler;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;

/** Exercises the same slot addressing and settlement used by the server port, with real item components. */
public final class ItemStoreTransferGameTests {
    private static final ContainerTransferRequest TAKE = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, true);
    private static final ContainerTransferRequest PUT = new ContainerTransferRequest(0, 0, 0, 1, 2, 5, false);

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
        helper.succeed();
    }

    public static void vanillaContainersControlExtraction(GameTestHelper helper) {
        final class VetoingContainer extends SimpleContainer {
            private boolean allowTake;
            private int removalCalls;

            private VetoingContainer() {
                super(2);
            }

            @Override
            public boolean canTakeItem(Container target, int slot, ItemStack stack) {
                return allowTake;
            }

            @Override
            public ItemStack removeItem(int slot, int amount) {
                removalCalls++;
                return super.removeItem(slot, Math.min(2, amount));
            }
        }

        SimpleContainer actor = new SimpleContainer(3);
        VetoingContainer chest = new VetoingContainer();
        chest.setItem(1, new ItemStack(Items.DIAMOND, 5));
        ItemStore store = new ContainerStore(chest);

        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 0,
                Component.literal("container vetoes extraction"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 5, Component.literal("veto keeps container slot"));
        helper.assertValueEqual(chest.removalCalls, 0, Component.literal("veto avoids removal"));

        chest.allowTake = true;
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 2,
                Component.literal("container controls removal amount"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 2, Component.literal("only returned items transferred"));
        helper.assertValueEqual(chest.getItem(1).getCount(), 3, Component.literal("container slot debited once"));
        helper.assertValueEqual(chest.removalCalls, 1, Component.literal("removeItem called once"));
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
        };
        ItemStore store = new NeoForgeItemStore(machine);
        machine.set(1, ItemResource.of(Items.DIAMOND), 5);
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 0, Component.literal("refused debit"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 63, Component.literal("no credit after refusal"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 5, Component.literal("machine restored"));

        actor.setItem(2, new ItemStack(Items.DIAMOND, 60));
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, TAKE).moved(), 2, Component.literal("limited extraction"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 62, Component.literal("only extracted items credited"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 3, Component.literal("machine debited"));

        machine.set(1, ItemResource.of(Items.DIAMOND), 63);
        helper.assertValueEqual(ContainerTransferSource.move(actor, store, PUT).moved(), 1, Component.literal("limited insertion"));
        helper.assertValueEqual(actor.getItem(2).getCount(), 61, Component.literal("only accepted items debited"));
        helper.assertValueEqual(machine.getAmountAsInt(1), 64, Component.literal("machine credited"));
        helper.succeed();
    }
}
