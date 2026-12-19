package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.game.InventoryQueryPort;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.concurrent.CompletableFuture;

/**
 * The local player's inventory, read on the client thread. Other players' inventories are server state and are
 * deliberately not readable here.
 */
public final class InventoryQuerySource implements InventoryQueryPort {

    @Override
    public CompletableFuture<InventorySnapshot> read() {
        Minecraft client = Minecraft.getInstance();
        return CompletableFuture.supplyAsync(() -> snapshot(client.player), client);
    }

    static InventorySnapshot snapshot(LocalPlayer player) {
        if (player == null) {
            throw new ToolException(ToolError.UNAVAILABLE, "no local player is available");
        }
        return InventorySnapshots.of(player.getInventory(), player, player.getInventory().getSelectedSlot());
    }
}
