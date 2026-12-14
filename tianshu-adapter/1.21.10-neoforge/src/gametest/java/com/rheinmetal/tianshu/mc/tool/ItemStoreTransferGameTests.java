package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Exercise rollback against Minecraft's Container contract in a real game-side test environment. */
public final class ItemStoreTransferGameTests {

    public void restoresBothStoresWhenTargetWriteThrows(GameTestHelper helper) {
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
