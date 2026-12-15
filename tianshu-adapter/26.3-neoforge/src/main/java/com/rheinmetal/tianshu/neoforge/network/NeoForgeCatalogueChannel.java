package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.mc.network.ToolCatalogPacket;
import com.rheinmetal.tianshu.mc.tool.ServerCatalogueChannel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;

/** NeoForge's negotiated catalogue channel. */
public final class NeoForgeCatalogueChannel implements ServerCatalogueChannel {

    @Override
    public boolean announced(ServerPlayer player) {
        return PlayerChannels.canReceive(player, ToolCatalogPacket.TYPE);
    }

    @Override
    public void send(ServerPlayer player, List<ToolCatalogEntry> tools) {
        PacketDistributor.sendToPlayer(player, new ToolCatalogPacket(tools));
    }
}
