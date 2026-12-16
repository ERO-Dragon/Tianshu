package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.mc.network.ToolCatalogPacket;
import com.rheinmetal.tianshu.mc.network.Wire;
import com.rheinmetal.tianshu.mc.tool.ServerCatalogueChannel;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** Fabric reports catalogue availability at login and on later channel changes. */
public final class FabricCatalogueChannel implements ServerCatalogueChannel {

    @Override
    public boolean announced(ServerPlayer player) {
        return player.connection != null && ServerPlayNetworking.canSend(player, ToolCatalogPacket.ID);
    }

    @Override
    public void send(ServerPlayer player, List<ToolCatalogEntry> tools) {
        ServerPlayNetworking.send(player, ToolCatalogPacket.ID, Wire.buffer(new ToolCatalogPacket(tools)));
    }
}
