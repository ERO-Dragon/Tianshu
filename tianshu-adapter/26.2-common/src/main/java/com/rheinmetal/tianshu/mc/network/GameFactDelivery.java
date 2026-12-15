package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Per-tick server queue. A respawn replaces the player entity but keeps the connection and its pending facts. */
public final class GameFactDelivery {
    private final Map<UUID, List<GameFact>> pending = new LinkedHashMap<>();
    private final Predicate<ServerPlayer> accepts;
    private final BiConsumer<ServerPlayer, GameFactBatchPacket> send;

    public GameFactDelivery(Predicate<ServerPlayer> accepts, BiConsumer<ServerPlayer, GameFactBatchPacket> send) {
        this.accepts = accepts;
        this.send = send;
    }

    public void enqueue(ServerPlayer player, GameFact fact) {
        if (canDeliver(player)) {
            pending.computeIfAbsent(player.getUUID(), ignored -> new ArrayList<>()).add(fact);
        }
    }

    public void flush(MinecraftServer server) {
        if (pending.isEmpty()) {
            return;
        }
        try {
            pending.forEach((id, facts) -> {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (canDeliver(player)) {
                    for (GameFactBatch batch : new GameFactBatch(facts).split(GameFactBatch.MAX_FACTS)) {
                        send.accept(player, new GameFactBatchPacket(batch));
                    }
                }
            });
        } finally {
            pending.clear();
        }
    }

    public void disconnect(UUID player) {
        pending.remove(player);
    }

    public void clear() {
        pending.clear();
    }

    private boolean canDeliver(ServerPlayer player) {
        return player != null && player.connection != null && !PlayerBodies.isBody(player) && accepts.test(player);
    }
}
