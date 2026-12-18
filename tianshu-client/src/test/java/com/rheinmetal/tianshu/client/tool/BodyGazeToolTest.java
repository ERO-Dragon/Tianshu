package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.GazeHit;
import com.rheinmetal.tianshu.api.entity.GazeRequest;
import com.rheinmetal.tianshu.api.entity.GazeResult;
import com.rheinmetal.tianshu.api.entity.GazeTargetKind;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyGazeToolTest {

    @BeforeEach
    void declare() {
        ClientTools.register();
        TianshuTools.register(new BodyGazeTool());
        TestBodies.register("body-1");
    }

    @AfterEach
    void clean() {
        TianshuTools.unregister(BodyGazeTool.ID);
        ClientTools.unregisterForTests();
        TianshuRuntimePorts.clear();
        EntityActors.clearForTests();
    }

    @Test
    void gazeUsesTheNamedBodyAndClampsItsRange() throws Exception {
        AtomicReference<ActorRef> seenActor = new AtomicReference<>();
        AtomicReference<GazeRequest> seenRequest = new AtomicReference<>();
        TianshuRuntimePorts.register(EntityQueryPort.class, new EntityQueryPort() {
            @Override
            public CompletableFuture<com.rheinmetal.tianshu.api.entity.ScanResult> scan(
                    ActorRef actor, com.rheinmetal.tianshu.api.entity.ScanRequest request) {
                throw new AssertionError("gaze must not scan the area");
            }

            @Override
            public CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
                seenActor.set(actor);
                seenRequest.set(request);
                return CompletableFuture.completedFuture(GazeResult.hit(new GazeHit(
                        GazeTargetKind.BLOCK,
                        "minecraft:stone",
                        "",
                        new ActorPosition("minecraft:overworld", 1.5, 64.5, 3.5),
                        3.0D,
                        new GazeHit.BlockCoordinates(1, 64, 3)), 1_730_000_000_000L));
            }

            @Override
            public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
                throw new AssertionError("gaze must not read the inventory");
            }
        });

        JsonObject result = TianshuTools.callJson(BodyGazeTool.ID,
                        JsonParser.parseString("{\"body\":\"body-1\",\"maxDistance\":100}"),
                        ToolCaller.player("p", true), ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);

        assertTrue(result.get("ok").getAsBoolean());
        assertEquals(ActorRef.Kind.BODY, seenActor.get().kind());
        assertEquals("body-1", seenActor.get().id());
        assertEquals(GazeRequest.MAX_DISTANCE, seenRequest.get().maxDistance());
        assertTrue(result.getAsJsonObject("result").get("hit").getAsBoolean());
        assertEquals("minecraft:stone", result.getAsJsonObject("result")
                .getAsJsonObject("target").get("targetId").getAsString());
        assertEquals(1, result.getAsJsonObject("result").getAsJsonObject("target")
                .getAsJsonObject("blockCoordinates").get("x").getAsInt());
        assertTrue(result.getAsJsonObject("result").get("capturedAtMillis").getAsLong() > 0L);
    }

    @Test
    void aKnownHitMayKeepItsKindAndPositionWithoutARegisteredTargetId() throws Exception {
        TianshuRuntimePorts.register(EntityQueryPort.class, new EntityQueryPort() {
            @Override
            public CompletableFuture<com.rheinmetal.tianshu.api.entity.ScanResult> scan(
                    ActorRef actor, com.rheinmetal.tianshu.api.entity.ScanRequest request) {
                throw new AssertionError("gaze must not scan the area");
            }

            @Override
            public CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
                return CompletableFuture.completedFuture(GazeResult.hit(new GazeHit(
                        GazeTargetKind.BLOCK,
                        "",
                        "",
                        new ActorPosition("minecraft:overworld", 1.5, 64.5, 3.5),
                        3.0D,
                        new GazeHit.BlockCoordinates(1, 64, 3)), 1_730_000_000_000L));
            }

            @Override
            public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
                throw new AssertionError("gaze must not read the inventory");
            }
        });

        JsonObject result = TianshuTools.callJson(BodyGazeTool.ID,
                        JsonParser.parseString("{\"body\":\"body-1\"}"),
                        ToolCaller.player("p", true), ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);

        JsonObject gaze = result.getAsJsonObject("result");
        assertTrue(gaze.get("hit").getAsBoolean());
        assertEquals("", gaze.getAsJsonObject("target").get("targetId").getAsString());
        assertEquals(1, gaze.getAsJsonObject("target").getAsJsonObject("blockCoordinates")
                .get("x").getAsInt());
        assertEquals(1_730_000_000_000L, gaze.get("capturedAtMillis").getAsLong());
    }

    @Test
    void noHitIsAResultAndNotAnUnavailableError() throws Exception {
        TianshuRuntimePorts.register(EntityQueryPort.class, new EntityQueryPort() {
            @Override
            public CompletableFuture<com.rheinmetal.tianshu.api.entity.ScanResult> scan(
                    ActorRef actor, com.rheinmetal.tianshu.api.entity.ScanRequest request) {
                throw new AssertionError("gaze must not scan the area");
            }

            @Override
            public CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
                return CompletableFuture.completedFuture(GazeResult.miss());
            }

            @Override
            public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
                throw new AssertionError("gaze must not read the inventory");
            }
        });

        JsonObject result = TianshuTools.callJson(BodyGazeTool.ID,
                        JsonParser.parseString("{\"body\":\"body-1\"}"),
                        ToolCaller.player("p", true), ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);

        assertTrue(result.get("ok").getAsBoolean());
        assertFalse(result.getAsJsonObject("result").get("hit").getAsBoolean());
        assertFalse(result.getAsJsonObject("result").has("target"));
    }
}
