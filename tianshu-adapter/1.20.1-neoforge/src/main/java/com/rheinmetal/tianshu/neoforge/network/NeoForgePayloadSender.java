package com.rheinmetal.tianshu.neoforge.network;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.body.PlayerPayloadSender;
import com.rheinmetal.tianshu.mc.body.WalkerBody;
import com.rheinmetal.tianshu.mc.network.AppearancePacket;
import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Forge 47's tracking distributor broadcasts to every viewer. Track the subset that negotiated our channel
 * using the same pairing events as vanilla. A connection survives player respawn and changes on reconnect.
 */
public final class NeoForgePayloadSender implements PlayerPayloadSender {
    private final Map<Integer, Set<ServerGamePacketListenerImpl>> viewers = new HashMap<>();

    public NeoForgePayloadSender(IEventBus gameBus) {
        gameBus.addListener(this::startTracking);
        gameBus.addListener(this::stopTracking);
        gameBus.addListener((ServerStoppedEvent event) -> viewers.clear());
    }

    private void startTracking(PlayerEvent.StartTracking event) {
        Entity target = event.getTarget();
        if (!(target instanceof WalkerBody) && !PlayerBodies.isBody(target)) {
            return;
        }
        if (event.getEntity() instanceof ServerPlayer player && PlayerChannels.announced(player)) {
            viewers.computeIfAbsent(target.getId(), ignored -> new HashSet<>()).add(player.connection);
        }
    }

    private void stopTracking(PlayerEvent.StopTracking event) {
        int id = event.getTarget().getId();
        var connections = viewers.get(id);
        if (connections != null && event.getEntity() instanceof ServerPlayer player) {
            connections.remove(player.connection);
            if (connections.isEmpty()) {
                viewers.remove(id);
            }
        }
    }

    @Override
    public void send(ServerPlayer player, Packet payload) {
        // A response to a first-sight request may race the end of tracking.
        if (payload instanceof AppearancePacket appearance) {
            var connections = viewers.get(appearance.entityId());
            if (connections == null || !connections.contains(player.connection)) {
                return;
            }
        }
        NeoForgeChannel.sendToPlayer(player, payload);
    }

    @Override
    public void toTracking(Entity carrier, Packet payload) {
        var server = carrier.level().getServer();
        if (server != null) {
            server.execute(() -> {
                for (var listener : viewers.getOrDefault(carrier.getId(), Set.of())) {
                    NeoForgeChannel.sendToPlayer(listener.getPlayer(), payload);
                }
            });
        }
    }
}
