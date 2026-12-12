package com.rheinmetal.tianshu.mc.network;

import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameFactWireTest {
    @Test
    void playerAddressedEventSurvivesTheMinecraftCodecAndRoutesToTheMatchingBody() {
        UUID player = UUID.randomUUID();
        var event = new WorldEventPayload("maid:stamina", player.toString(), "minecraft:overworld",
                Map.of("entityUuid", "maid-a", "value", "15"), 123L);
        var observed = new ArrayList<WorldEventPayload>();
        var unrelated = new ArrayList<WorldEventPayload>();
        try (var client = WorldEventSession.open(ToolSide.CLIENT);
             var server = WorldEventSession.openServer((recipient, message) -> {
                 assertEquals(player, recipient);
                 var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
                 try {
                     var packet = new GameFactBatchPacket(List.of(GameFact.fromEvent(message)));
                     GameFactBatchPacket.STREAM_CODEC.encode(buffer, packet);
                     GameFactBatchPacket.STREAM_CODEC.decode(buffer).toEvents(recipient.toString())
                             .forEach(client::publish);
                 } finally {
                     buffer.release();
                 }
             })) {
            client.subscribe(event.eventType(), "maid-a", observed::add);
            client.subscribe(event.eventType(), "maid-b", unrelated::add);
            server.publishToPlayer(event);
            assertEquals(List.of(event), observed);
            assertEquals(List.of(), unrelated);
        }
    }
}
