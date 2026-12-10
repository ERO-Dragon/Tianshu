package com.rheinmetal.tianshu.mc.body;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * Sends one payload to one player.
 *
 * <p>The only part of appearance sync that differs by loader: NeoForge sends through its distributor, Fabric through
 * {@code ServerPlayNetworking}. Who should receive it — every viewer in the body's dimension — is decided once in the
 * shared layer, so the rule cannot drift between the two sides.</p>
 */
@FunctionalInterface
public interface PlayerPayloadSender {

    /** For a platform that has no way to reach a client, and for tests: dropping is the whole behaviour. */
    PlayerPayloadSender NONE = (player, payload) -> {
    };

    void send(ServerPlayer player, CustomPacketPayload payload);
}