package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.mc.network.ToolCatalogPacket;
import com.rheinmetal.tianshu.mc.tool.ServerCatalogueChannel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** NeoForge negotiates the catalogue channel during configuration, before player login. */
public final class NeoForgeCatalogueChannel implements ServerCatalogueChannel {

    @Override
    public boolean announced(ServerPlayer player) {
        return PlayerChannels.canReceive(player, ToolCatalogPacket.ID);
    }

    @Override
    public void send(ServerPlayer player, List<ToolCatalogEntry> tools) {
        NeoForgeChannel.sendToPlayer(player, new ToolCatalogPacket(tools));
    }
}
