package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.mc.network.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Sends one packet to one player, or to every player that can currently see an entity.
 *
 * <p>The only part of appearance sync that differs by loader: NeoForge sends through its distributor, Fabric through
 * {@code ServerPlayNetworking}. Who should receive it — everyone tracking the body, never everyone in the dimension —
 * is decided once in the shared layer, so the rule cannot drift between the two sides.</p>
 */
public interface PlayerPayloadSender {

    /** For a platform that has no way to reach a client, and for tests: dropping is the whole behaviour. */
    PlayerPayloadSender NONE = new PlayerPayloadSender() {
        @Override
        public void send(ServerPlayer player, Packet payload) {
        }

        @Override
        public void toTracking(Entity carrier, Packet payload) {
        }
    };

    void send(ServerPlayer player, Packet payload);

    /**
     * Sends to every player currently tracking this entity.
     *
     * <p>Tracking, not the whole level: a client that never saw the entity has no business caching an entity id it
     * will never unload, and entity ids are reused.</p>
     */
    void toTracking(Entity carrier, Packet payload);
}