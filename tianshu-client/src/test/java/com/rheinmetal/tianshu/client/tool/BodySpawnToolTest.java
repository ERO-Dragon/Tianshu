package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BodyController;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorMotion;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bringing a body in is one call that answers with the body, and taking it out is the same call in reverse.
 *
 * <p>What the platform owns here is the bookkeeping around the port: which module the body belongs to, where "beside
 * the player" resolves to, and what a malformed request is refused as. What the port does with the world belongs to the
 * adapter, so it is faked.</p>
 */
class BodySpawnToolTest {

    private static final String PLAYER = "6a1e2b0c-0000-0000-0000-000000000001";

    /** A module that has not declared what it consumes cannot see the platform's own tools, so the fixture declares. */
    private static final String MODULE = "othermod";

    private final List<String> calls = new ArrayList<>();
    private ActorPosition beside = new ActorPosition("minecraft:overworld", 10.0D, 64.0D, -3.0D);
    private boolean playerOnline = true;

    @BeforeEach
    void setUp() {
        CapabilitySubscriptions.declare(MODULE,
                CapabilitySubscription.atomicFrom(CapabilitySharing.BASE_PROVIDER));
        TianshuTools.registerBuiltin(new BodySpawnTool());
        TianshuTools.registerBuiltin(new BodyReleaseTool());
        TianshuTools.setEnabled(BodySpawnTool.ID, true);
        TianshuTools.setEnabled(BodyReleaseTool.ID, true);
    }

    @AfterEach
    void clean() {
        TianshuTools.clearEnabledOverride(BodySpawnTool.ID);
        TianshuTools.clearEnabledOverride(BodyReleaseTool.ID);
        TianshuTools.unregister(BodySpawnTool.ID);
        TianshuTools.unregister(BodyReleaseTool.ID);
        TianshuRuntimePorts.clear();
        CapabilitySubscriptions.withdraw(MODULE);
    }

    /**
     * The player asking is not a coordinate: the body lands where the authoritative side says the player stands, and
     * the body records the module that asked plus the player it asked for.
     */
    @Test
    void aBodySpawnedForAPlayerLandsWhereThePlayerStands() throws Exception {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("kind", "custom");

        JsonObject envelope = TianshuTools.callJson(BodySpawnTool.ID, args,
                ToolCaller.agentFor("tianshu", PLAYER, false, ToolAutonomy.CONSERVATIVE), ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);

        assertTrue(envelope.get("ok").getAsBoolean(), envelope.toString());
        assertEquals(List.of("spawn tianshu " + PLAYER + " custom minecraft:overworld 10.0 64.0 -3.0"), calls);
        JsonObject body = envelope.getAsJsonObject("result");
        assertEquals("body-1", body.get("id").getAsString());
        assertEquals("tianshu", body.get("owner").getAsString());
        assertEquals("minecraft:overworld", body.get("dimension").getAsString());
        assertEquals(10.0D, body.get("x").getAsDouble());
    }

    /** Named coordinates go through as given, and a dimension is part of naming them. */
    @Test
    void namedCoordinatesReachThePortAsGiven() throws Exception {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("kind", "marker");
        args.addProperty("dimension", "minecraft:the_nether");
        args.addProperty("x", 4.5D);
        args.addProperty("y", 70.0D);
        args.addProperty("z", 8.0D);

        JsonObject envelope = TianshuTools.callJson(BodySpawnTool.ID, args,
                ToolCaller.mod(MODULE), ToolSide.SERVER).get(2, TimeUnit.SECONDS);

        assertTrue(envelope.get("ok").getAsBoolean(), envelope.toString());
        assertEquals(List.of("spawn othermod null marker minecraft:the_nether 4.5 70.0 8.0"), calls);
    }

    @Test
    void halfAPositionIsRefusedRatherThanCompletedFromThePlayer() {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("kind", "custom");
        args.addProperty("x", 1.0D);

        assertTrue(refusal(args).contains("INVALID_ARGS"), "half a triple names no place");
        assertTrue(calls.isEmpty(), "nothing should have been spawned");
    }

    @Test
    void coordinatesWithoutADimensionAreRefused() {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("kind", "custom");
        args.addProperty("x", 1.0D);
        args.addProperty("y", 64.0D);
        args.addProperty("z", 1.0D);

        assertTrue(refusal(args).contains("INVALID_ARGS"), "a coordinate means nothing without its dimension");
        assertTrue(calls.isEmpty());
    }

    /** A call with no player and no coordinates has nowhere to put the body, and says so instead of using the origin. */
    @Test
    void aCallWithNoPlayerAndNoCoordinatesHasNowhereToPutTheBody() {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("kind", "custom");

        assertTrue(refusal(args, ToolCaller.mod(MODULE)).contains("INVALID_ARGS"));
        assertTrue(calls.isEmpty());
    }

    /** A player who is not online stands nowhere, so there is no "beside the player" to resolve. */
    @Test
    void anOfflinePlayerHasNoPositionToStandBeside() {
        install();
        playerOnline = false;

        JsonObject args = new JsonObject();
        args.addProperty("kind", "custom");

        assertTrue(refusal(args).contains("the requesting player is not online"));
        assertTrue(calls.isEmpty());
    }

    /** A body is what gets driven; it does not recruit more bodies, and it does not release itself either. */
    @Test
    void aBodyDoesNotManageBodies() {
        install();

        JsonObject spawn = new JsonObject();
        spawn.addProperty("kind", "custom");
        ToolCaller body = ToolCaller.body("body-9", ToolCaller.agent(false));
        assertTrue(refusal(spawn, body).contains("UNSUPPORTED_ACTOR"));
        assertTrue(calls.isEmpty());
    }

    @Test
    void releaseCarriesTheIdAndTheCallersOwnership() throws Exception {
        install();

        JsonObject args = new JsonObject();
        args.addProperty("body", "body-1");

        JsonObject envelope = TianshuTools.callJson(BodyReleaseTool.ID, args,
                ToolCaller.agentFor("tianshu", PLAYER, false, ToolAutonomy.CONSERVATIVE), ToolSide.SERVER)
                .get(2, TimeUnit.SECONDS);

        assertTrue(envelope.get("ok").getAsBoolean(), envelope.toString());
        assertEquals(List.of("release tianshu " + PLAYER + " body-1"), calls);
        assertEquals("body-1", envelope.getAsJsonObject("result").get("body").getAsString());
        assertTrue(envelope.getAsJsonObject("result").get("released").getAsBoolean());
    }

    @Test
    void aReleaseWithoutAnIdIsRefusedBeforeThePort() {
        install();

        assertTrue(refusal(null, ToolCaller.mod(MODULE), BodyReleaseTool.ID).contains("INVALID_ARGS"));
        assertTrue(calls.isEmpty());
    }

    private void install() {
        TianshuRuntimePorts.register(EntitySpawnPort.class, new EntitySpawnPort() {
            @Override
            public CompletableFuture<EntityActor> spawn(String moduleId, String kind, ActorPosition position) {
                return spawn(new BodyController(moduleId, null), kind, position);
            }

            @Override
            public CompletableFuture<EntityActor> spawn(BodyController controller, String kind,
                                                        ActorPosition position) {
                calls.add("spawn " + controller.moduleId() + " " + controller.playerId() + " " + kind + " "
                        + position.dimension() + " " + position.x() + " " + position.y() + " " + position.z());
                return CompletableFuture.completedFuture(spawned(controller));
            }

            @Override
            public CompletableFuture<Void> release(String moduleId, String bodyId) {
                return release(new BodyController(moduleId, null), bodyId);
            }

            @Override
            public CompletableFuture<Void> release(BodyController controller, String bodyId) {
                calls.add("release " + controller.moduleId() + " " + controller.playerId() + " " + bodyId);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public void withdrawAll(String moduleId) {
            }
        });
        TianshuRuntimePorts.register(ActorStatusPort.class, actor -> CompletableFuture.completedFuture(
                playerOnline ? pose(actor) : ActorStatus.failure("the player is not online")));
    }

    private ActorStatus pose(ActorRef actor) {
        return new ActorStatus(actor.id(), actor.kind().name(), beside.dimension(),
                beside.x(), beside.y(), beside.z(), 0.0F, 0.0F, 20.0F, 20.0F, 20, 5.0F, 300, false, false, true,
                "survival", ActorMotion.STILL, "read");
    }

    /** What the port hands back: an identity, an owner and what it can do — the same facts the tools report. */
    private static EntityActor spawned(BodyController controller) {
        return new EntityActor() {
            @Override
            public String id() {
                return "body-1";
            }

            @Override
            public String ownerModule() {
                return controller.moduleId();
            }

            @Override
            public boolean operator() {
                return false;
            }

            @Override
            public ActorPosition position() {
                return besideOf();
            }

            @Override
            public Set<EntityCapability> capabilities() {
                return Set.of(EntityCapability.MOVE, EntityCapability.MINE);
            }

            @Override
            public Set<MoveMode> nativeMovementModes() {
                return Set.of(MoveMode.WALK);
            }

            private ActorPosition besideOf() {
                return new ActorPosition("minecraft:overworld", 10.0D, 64.0D, -3.0D);
            }
        };
    }

    private String refusal(JsonObject args) {
        return refusal(args, ToolCaller.agentFor("tianshu", PLAYER, false, ToolAutonomy.CONSERVATIVE));
    }

    private String refusal(JsonObject args, ToolCaller caller) {
        return refusal(args, caller, BodySpawnTool.ID);
    }

    private String refusal(JsonObject args, ToolCaller caller, com.rheinmetal.tianshu.api.tool.ToolId tool) {
        try {
            JsonObject envelope = TianshuTools.callJson(tool, args, caller, ToolSide.SERVER)
                    .get(2, TimeUnit.SECONDS);
            return envelope.toString();
        } catch (Exception failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return String.valueOf(cause);
        }
    }
}
