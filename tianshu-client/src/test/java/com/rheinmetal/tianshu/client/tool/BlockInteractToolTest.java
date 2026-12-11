package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.BlockInteractRequest;
import com.rheinmetal.tianshu.api.game.BlockInteractResult;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockInteractToolTest {

    @BeforeEach
    void clearThrottle() {
        TianshuTools.clearRateLimits();
    }

    @BeforeEach
    void registerTool() {
        ClientTools.register();
    }

    @AfterEach
    void clean() {
        TianshuTools.unregister(BlockInteractTool.ID);
        TianshuTools.unregister(BodyInteractTool.ID);
        ClientTools.unregisterForTests();
        TianshuRuntimePorts.clear();
        EntityActors.clearForTests();
    }

    private static JsonObject envelope(String json, ToolCaller caller) throws Exception {
        return TianshuTools.callJson(BlockInteractTool.ID, JsonParser.parseString(json), caller, ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);
    }

    @Test
    void aPlayerMayOperateABlockWithoutAnOperator() throws Exception {
        TianshuRuntimePorts.register(BlockInteractPort.class, (playerId, request) -> CompletableFuture.completedFuture(
                new BlockInteractResult("minecraft:oak_door", true, "operated")));
        TianshuTools.registerBuiltin(new BlockInteractTool());

        // On by default: pressing a door is what the player may do by hand, and no operator is involved.
        JsonObject allowed = envelope("{\"x\":1,\"y\":2,\"z\":3}", ToolCaller.player("p", true));
        assertTrue(allowed.get("ok").getAsBoolean());
        assertEquals("minecraft:oak_door",
                allowed.getAsJsonObject("result").get("blockId").getAsString());
    }

    @Test
    void neitherAnAgentNorAModMayOperateABlock() throws Exception {
        TianshuTools.registerBuiltin(new BlockInteractTool());
        TianshuTools.setEnabled(BlockInteractTool.ID, true);

        JsonObject denied = envelope("{\"x\":1,\"y\":2,\"z\":3}", ToolCaller.agent(false));
        assertFalse(denied.get("ok").getAsBoolean());
        // The player side serves the player; a module drives a body and uses entity.interact instead.
        assertEquals("UNSUPPORTED_ACTOR", denied.get("code").getAsString());
    }

    @Test
    void aBodyInteractsThroughTheEntitySide() throws Exception {
        java.util.concurrent.atomic.AtomicReference<ActorRef> seen = new java.util.concurrent.atomic.AtomicReference<>();
        TianshuRuntimePorts.register(BlockInteractPort.class, new BlockInteractPort() {
            @Override
            public CompletableFuture<BlockInteractResult> interact(String playerId, BlockInteractRequest request) {
                throw new AssertionError("a body call must not fall back to the player path");
            }

            @Override
            public CompletableFuture<BlockInteractResult> interact(ActorRef actor, BlockInteractRequest request) {
                seen.set(actor);
                return CompletableFuture.completedFuture(
                        new BlockInteractResult("minecraft:oak_door", true, "operated"));
            }
        });
        TianshuTools.registerBuiltin(new BodyInteractTool());
        TianshuTools.setEnabled(BodyInteractTool.ID, true);
        TestBodies.register("body-1", EntityCapability.USE);

        JsonObject allowed = TianshuTools
                .callJson(BodyInteractTool.ID, JsonParser.parseString("{\"x\":1,\"y\":2,\"z\":3}"),
                        ToolCaller.body("body-1", ToolCaller.agent(true)), ToolSide.SERVER)
                .get(2, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(allowed.get("ok").getAsBoolean());
        assertEquals("body-1", seen.get().id());
        assertEquals(ActorRef.Kind.BODY, seen.get().kind());
    }

    @Test
    void aBodyWithoutUseIsRefusedAsUnsupported() throws Exception {
        TianshuTools.registerBuiltin(new BlockInteractTool());
        TianshuTools.setEnabled(BlockInteractTool.ID, true);
        TestBodies.register("float", EntityCapability.MOVE, EntityCapability.LOOK);

        JsonObject refused = envelope("{\"x\":1,\"y\":2,\"z\":3}", ToolCaller.body("float", ToolCaller.agent(true)));
        assertFalse(refused.get("ok").getAsBoolean());
        assertEquals("UNSUPPORTED_ACTOR", refused.get("code").getAsString());
    }

    @Test
    void withoutAPortTheToolReportsUnavailable() throws Exception {
        TianshuTools.registerBuiltin(new BlockInteractTool());
        TianshuTools.setEnabled(BlockInteractTool.ID, true);

        JsonObject result = envelope("{\"x\":1,\"y\":2,\"z\":3}", ToolCaller.player("p", true));
        assertFalse(result.get("ok").getAsBoolean());
        assertEquals("UNAVAILABLE", result.get("code").getAsString());
    }

    @Test
    void theDeclarationShipsWithTheClient() {
        assertTrue(TianshuTools.catalog(ToolCaller.agent(false)).stream()
                .noneMatch(spec -> spec.id().equals(BlockInteractTool.ID)),
                "a server tool is not advertised before its catalog arrives");
    }

    @Test
    void aPlayerMayDriveABodyThroughTheEntitySide() throws Exception {
        java.util.concurrent.atomic.AtomicReference<ActorRef> seen = new java.util.concurrent.atomic.AtomicReference<>();
        TianshuRuntimePorts.register(BlockInteractPort.class, new BlockInteractPort() {
            @Override
            public CompletableFuture<BlockInteractResult> interact(String playerId, BlockInteractRequest request) {
                throw new AssertionError("a named body must not fall back to the player path");
            }

            @Override
            public CompletableFuture<BlockInteractResult> interact(ActorRef actor, BlockInteractRequest request) {
                seen.set(actor);
                return CompletableFuture.completedFuture(
                        new BlockInteractResult("minecraft:oak_door", true, "operated"));
            }
        });
        TianshuTools.registerBuiltin(new BodyInteractTool());
        TianshuTools.setEnabled(BodyInteractTool.ID, true);
        TestBodies.register("body-1", EntityCapability.USE);

        JsonObject allowed = TianshuTools
                .callJson(BodyInteractTool.ID,
                        JsonParser.parseString("{\"x\":1,\"y\":2,\"z\":3,\"body\":\"body-1\"}"),
                        ToolCaller.player("p", true), ToolSide.SERVER)
                .get(2, java.util.concurrent.TimeUnit.SECONDS);

        assertTrue(allowed.get("ok").getAsBoolean());
        assertEquals(ActorRef.Kind.BODY, seen.get().kind());
        assertEquals("body-1", seen.get().id());
    }
}