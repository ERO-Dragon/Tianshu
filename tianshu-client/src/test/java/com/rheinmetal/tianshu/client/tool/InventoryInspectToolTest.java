package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.game.InventoryEntry;
import com.rheinmetal.tianshu.api.game.InventoryQueryPort;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolHandle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryInspectToolTest {

    @BeforeEach
    void registerTools() {
        ClientTools.register();
    }

    @AfterEach
    void clean() {
        ClientTools.unregisterForTests();
        TianshuRuntimePorts.clear();
    }

    @Test
    void returnsTheOccupiedSlots() throws Exception {
        TianshuRuntimePorts.register(InventoryQueryPort.class, () -> CompletableFuture.completedFuture(
                new InventorySnapshot(2,
                        List.of(new InventoryEntry(ItemSlot.of(0), "minecraft:iron_ingot", 12)),
                        List.of(new InventoryEntry(ItemSlot.of(9), "minecraft:bread", 3)),
                        List.of(new InventoryEntry(ItemSlot.of(EntitySlot.HEAD), "minecraft:iron_helmet", 1)))));

        JsonObject envelope = TianshuTools.callJson(InventoryInspectTool.ID, JsonParser.parseString("{}"),
                ToolCaller.agent(false)).get(2, TimeUnit.SECONDS);
        assertTrue(envelope.get("ok").getAsBoolean());
        JsonObject read = envelope.getAsJsonObject("result");
        assertEquals(2, read.get("activeSlot").getAsInt());
        assertEquals(1, read.getAsJsonArray("hotbar").size());
        assertEquals(1, read.getAsJsonArray("backpack").size());
        assertEquals(1, read.getAsJsonArray("equipment").size());
    }

    @Test
    void aTypedHandleReturnsTheSameSnapshot() throws Exception {
        TianshuRuntimePorts.register(InventoryQueryPort.class, () -> CompletableFuture.completedFuture(
                new InventorySnapshot(-1,
                        List.of(new InventoryEntry(ItemSlot.of(3), "minecraft:stick", 64)), List.of(), List.of())));

        ToolHandle<EmptyArgs, InventorySnapshot> handle =
                TianshuTools.handle(InventoryInspectTool.ID, EmptyArgs.class, InventorySnapshot.class);
        InventorySnapshot snapshot = handle.call(new EmptyArgs(), ToolCaller.mod("tianshu")).get(2, TimeUnit.SECONDS);
        assertTrue(snapshot.emptyHanded());
        assertEquals(1, snapshot.hotbar().size());
        assertEquals("minecraft:stick", snapshot.hotbar().get(0).itemId());
    }

    @Test
    void withoutAPortTheToolReportsUnavailable() throws Exception {
        JsonObject envelope = TianshuTools.callJson(InventoryInspectTool.ID, JsonParser.parseString("{}"),
                ToolCaller.agent(false)).get(2, TimeUnit.SECONDS);
        assertFalse(envelope.get("ok").getAsBoolean());
        assertEquals("UNAVAILABLE", envelope.get("code").getAsString());
    }

    @Test
    void theToolIsAdvertisedAsALocalQuery() {
        assertTrue(TianshuTools.catalog(ToolCaller.agent(false)).stream()
                .anyMatch(spec -> spec.id().equals(InventoryInspectTool.ID)
                        && spec.enabled()
                        && "LOCAL".equals(spec.category().name())));
    }
}
