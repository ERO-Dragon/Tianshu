package com.rheinmetal.tianshu.lab;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientLoginConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.chat.Component;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Match each server's hello to the login that received it, including when a previous connection was cancelled. */
public final class LabFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        LabModuleRegistration.announce();
        Set<ClientHandshakePacketListenerImpl> confirmed = ConcurrentHashMap.newKeySet();
        ClientLoginNetworking.registerGlobalReceiver(LabFabricMod.HELLO, (client, handler, buf, listeners) -> {
            confirmed.add(handler);
            return CompletableFuture.completedFuture(PacketByteBufs.empty());
        });
        ClientLoginConnectionEvents.DISCONNECT.register((handler, client) -> confirmed.remove(handler));
        ClientPlayConnectionEvents.INIT.register((handler, client) -> {
            // INIT runs inside the play listener's constructor. The connection still carries its login listener.
            var connection = handler.getConnection();
            if (!confirmed.remove(connection.getPacketListener())) {
                connection.disconnect(Component.translatable("tianshu.lab.disconnect.peer_missing"));
            }
        });
    }
}
