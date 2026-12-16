package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.lab.tool.LabTools;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Before the configuration phase existed, Fabric exchanged login queries before admitting the player. */
public final class LabFabricMod implements ModInitializer {
    static final ResourceLocation HELLO = new ResourceLocation(LabModuleRegistration.MOD_ID, "hello");

    @Override
    public void onInitialize() {
        LabTools.register();
        ServerLoginNetworking.registerGlobalReceiver(HELLO, (server, handler, understood, buf, sync, sender) -> {
            if (!understood) {
                handler.disconnect(Component.translatableWithFallback(
                        "tianshu.lab.disconnect.client_missing", LabModuleRegistration.MOD_ID));
            }
        });
        ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, sync) ->
                sender.sendPacket(HELLO, PacketByteBufs.empty()));
    }
}
