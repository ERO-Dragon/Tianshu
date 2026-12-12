package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.server.level.ServerPlayer;

/**
 * Tells the owning client that its inventory changed on the server.
 *
 * <p>A server-side inventory edit is not automatically visible to the player who owns it. The client keeps its own
 * copy of the inventory and learns about changes through the container menu, which broadcasts on its own schedule and
 * only for edits it is told about. A tool that moves items therefore has to say so: without this, an item granted or a
 * recipe crafted through the tool layer is in the player's inventory and simultaneously not on their screen until they
 * open an inventory screen and the menu happens to refresh.</p>
 *
 * <p>Nothing here decides what changed — that is the caller's business; this only makes the change visible.</p>
 */
public final class InventorySync {

    private InventorySync() {
    }

    /** Announces a server-side inventory change for whichever player this actor is, if any. */
    public static void inventoryChanged(ToolActor holder) {
        if (holder == null) {
            return;
        }
        if (holder.living() instanceof ServerPlayer player) {
            player.containerMenu.broadcastChanges();
            player.inventoryMenu.broadcastChanges();
        }
    }
}