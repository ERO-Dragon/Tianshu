package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BlockTarget;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.BodyFailure;
import com.rheinmetal.tianshu.api.entity.BodyToolException;
import com.rheinmetal.tianshu.api.assembly.ServerTickPort;
import com.rheinmetal.tianshu.api.entity.EntityActionPort;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.entity.EntityItemPort;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolSpec;
import com.rheinmetal.tianshu.client.host.game.ClientGameContextPort;
import com.rheinmetal.tianshu.client.host.game.GamePlayerPose;
import com.rheinmetal.tianshu.lab.LabModuleRegistration;
import com.rheinmetal.tianshu.lab.LabWorkflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * One real invocation per tool: what a module would call, and the effect the world must show afterwards.
 *
 * <p>The rest of the suite proves that a tool is registered, documented, reachable and answers an envelope. That is
 * not the same claim as "it works": an envelope with {@code ok=false} proves the validator ran, and 58 of the 67 tools
 * were only ever seen refusing an empty argument. A model that reads such a report learns nothing about whether
 * {@code entity.mine} mines.</p>
 *
 * <p>So each entry here is a worked example  - the argument a module would send, what it should do, and the read that
 * shows it happened. They run in order against one live body, because the interesting tools build on each other: mine
 * a block, pick up the drop, equip it, put it back down, hand it over. A step that cannot run for want of a fixture
 * says so through {@link NotApplicable}; a step that runs and does not do its job is a failure with the tool's own
 * refusal text.</p>
 *
 * <p>A tool with no example is reported as exactly that. The report lists them by name, so the gap stays visible in
 * every run instead of living in someone's memory.</p>
 */
final class ToolExercises {

    /** Surface blocks that drop themselves when a body with bare hands breaks them. */
    private static final Map<String, String> SELF_DROPPING = Map.ofEntries(
            Map.entry("minecraft:grass_block", "minecraft:dirt"),
            Map.entry("minecraft:dirt", "minecraft:dirt"),
            Map.entry("minecraft:coarse_dirt", "minecraft:coarse_dirt"),
            Map.entry("minecraft:rooted_dirt", "minecraft:rooted_dirt"),
            Map.entry("minecraft:podzol", "minecraft:podzol"),
            Map.entry("minecraft:sand", "minecraft:sand"),
            Map.entry("minecraft:red_sand", "minecraft:red_sand"),
            Map.entry("minecraft:gravel", "minecraft:gravel"),
            Map.entry("minecraft:oak_log", "minecraft:oak_log"),
            Map.entry("minecraft:birch_log", "minecraft:birch_log"),
            Map.entry("minecraft:spruce_log", "minecraft:spruce_log"));

    /**
     * How long one call may take. Generous on purpose: a body breaking stone with bare hands needs about eight
     * seconds, and a case that calls that a timeout is measuring its own impatience rather than the tool.
     */
    private static final long CALL_TIMEOUT_SECONDS = 25L;

    /** A break is timed work and may be slow on purpose; see {@link #callSlow}. */
    private static final long SLOW_CALL_TIMEOUT_SECONDS = 90L;

    private ToolExercises() {
    }

    /** Thrown by an example whose world is not there: counted as a skip with the reason, never as a pass. */
    static final class NotApplicable extends RuntimeException {
        NotApplicable(String reason) {
            super(reason);
        }
    }

    /** Releases each acquired fixture, including after partial preparation. */
    static final class Fixtures implements AutoCloseable {
        private final List<AutoCloseable> acquired = new ArrayList<>();

        EntityActor spawn(EntitySpawnPort port, String kind, ActorPosition at) throws Exception {
            EntityActor body = await(AcceptanceEnvironment.readServer(() ->
                    port.spawn(LabModuleRegistration.MOD_ID, kind, at)), "spawning " + kind);
            ownBody(port, body.id());
            return body;
        }

        void own(AutoCloseable fixture) {
            acquired.add(fixture);
        }

        void ownBody(EntitySpawnPort port, String id) {
            own(() -> {
                try {
                    await(AcceptanceEnvironment.readServer(() -> port.release(LabModuleRegistration.MOD_ID, id)),
                            "releasing body " + id);
                } catch (java.util.concurrent.ExecutionException failed) {
                    if (!(failed.getCause() instanceof BodyToolException body)
                            || body.reason() != BodyFailure.BODY_REQUIRED) {
                        throw failed;
                    }
                }
            });
        }

        @Override
        public void close() throws Exception {
            Exception failure = null;
            while (!acquired.isEmpty()) {
                try {
                    acquired.removeLast().close();
                } catch (Exception | AssertionError problem) {
                    if (failure == null) {
                        failure = new IllegalStateException("fixture cleanup failed: " + problem, problem);
                    } else {
                        failure.addSuppressed(problem);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    /** Coordinates and supplies shared by the examples in this development world. */
    static final class Stage {
        private final Fixtures fixtures;
        private final String bodyId;
        private final String spareBodyId;
        private final String playerId;
        private final String dimension;
        private final int feetX;
        private final int feetY;
        private final int feetZ;
        private final int holeX;
        private final int holeY;
        private final int holeZ;
        private final int secondHoleX;
        private final int secondHoleY;
        private final int secondHoleZ;
        private final int mineX;
        private final int mineY;
        private final int mineZ;
        private final String mineBlockId;
        private final boolean mineSoft;
        private final String carriedItem;
        private final String secondPlacementItem;
        private final String groundId;
        private final boolean secondHole;
        /** Furnace and chest the container and machine examples work with, once a session can place them. */
        private Kit kit;
        private WalkCourse walk;

        private Stage(Fixtures fixtures, String bodyId, String spareBodyId, String playerId, String dimension,
                      int feetX, int feetY, int feetZ, List<Solid> taken, Solid mine, boolean mineSoft,
                      String carriedItem, String groundId) {
            this.fixtures = fixtures;
            this.bodyId = bodyId;
            this.spareBodyId = spareBodyId;
            this.playerId = playerId;
            this.dimension = dimension;
            this.feetX = feetX;
            this.feetY = feetY;
            this.feetZ = feetZ;
            Solid first = taken.isEmpty() ? null : taken.get(0);
            Solid second = taken.size() < 2 ? null : taken.get(1);
            this.holeX = first == null ? 0 : first.x();
            this.holeY = first == null ? 0 : first.y();
            this.holeZ = first == null ? 0 : first.z();
            this.secondHoleX = second == null ? 0 : second.x();
            this.secondHoleY = second == null ? 0 : second.y();
            this.secondHoleZ = second == null ? 0 : second.z();
            this.secondHole = second != null;
            this.secondPlacementItem = second == null ? null : SELF_DROPPING.get(second.id());
            this.mineX = mine.x();
            this.mineY = mine.y();
            this.mineZ = mine.z();
            this.mineBlockId = mine.id();
            this.mineSoft = mineSoft;
            this.carriedItem = carriedItem;
            this.groundId = groundId;
        }

        String bodyId() {
            return bodyId;
        }

        String spareBodyId() {
            return spareBodyId;
        }

        String playerId() {
            return playerId;
        }

        String dimension() {
            return dimension;
        }

        int feetX() {
            return feetX;
        }

        int feetY() {
            return feetY;
        }

        int feetZ() {
            return feetZ;
        }

        int holeX() {
            return holeX;
        }

        int holeY() {
            return holeY;
        }

        int holeZ() {
            return holeZ;
        }

        /** Whether the scene found a second hole for a second placement. */
        boolean hasSecondHole() {
            return secondHole;
        }

        int secondHoleX() {
            return secondHoleX;
        }

        int secondHoleY() {
            return secondHoleY;
        }

        int secondHoleZ() {
            return secondHoleZ;
        }

        int mineX() {
            return mineX;
        }

        int mineY() {
            return mineY;
        }

        int mineZ() {
            return mineZ;
        }

        String carriedItem() {
            return carriedItem;
        }

        String groundId() {
            return groundId;
        }

        /** The block {@code entity.mine} is expected to break. */
        String mineBlockId() {
            return mineBlockId;
        }

        /** Whether that block is one a bare hand can break quickly; stone is not. */
        boolean mineSoft() {
            return mineSoft;
        }

        /**
         * Finds two blocks to take out and one to leave standing, then fills the body's hands.
         *
         * <p>Two, because {@code entity.place} and {@code entity.place.line} each put one block back and neither can
         * share; one left standing, because {@code entity.mine} has to break something that is still there.</p>
         */
        static Stage prepare(Fixtures fixtures) throws Exception {
            EntitySpawnPort spawn = TianshuRuntimePorts.find(EntitySpawnPort.class).orElse(null);
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (spawn == null || TianshuRuntimePorts.find(ServerTickPort.class).isEmpty() || pose == null || pose.dimensionId().isBlank()) {
                return null;
            }
            String playerId = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
            if (playerId == null || playerId.isBlank()) {
                return null;
            }
            GamePlayerPose standing = settledPose(pose, playerId);
            int feetX = (int) Math.floor(standing.x()) + 1;
            int feetY = (int) Math.floor(standing.y());
            int feetZ = (int) Math.floor(standing.z());
            EntityActor body = fixtures.spawn(spawn, "custom",
                    new ActorPosition(standing.dimensionId(), feetX + 0.5D, feetY, feetZ + 0.5D));
            require(body.capabilities().contains(EntityCapability.INVENTORY),
                    "the custom fixture carrier must declare an inventory");
            EntityActor spare = fixtures.spawn(spawn, "marker",
                    new ActorPosition(standing.dimensionId(), feetX + 1.5D, feetY, feetZ + 0.5D));
            // Read as the module, not as the player: the player-side bucket is a ten-per-second token bucket for a
            // hostile client, and a fixture that hammers it starves the very example it is preparing.
            ToolCaller reader = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
            // One pass over the neighbourhood, stopping as soon as it has what the scene needs: a scene that reads
            // forty positions before it starts is a scene the server has to answer forty times.
            List<Solid> supported = new ArrayList<>();
            for (int[] candidate : CANDIDATES) {
                int bx = feetX + candidate[0];
                int by = feetY + candidate[1];
                int bz = feetZ + candidate[2];
                String id = bodyBlockAtOrNothing(body.id(), bx, by, bz, reader);
                if (id.isEmpty() || "minecraft:air".equals(id) || "minecraft:water".equals(id)
                        || "minecraft:lava".equals(id)) {
                    continue;
                }
                Solid solid = new Solid(bx, by, bz, id);
                // A hole is shallow: a body with bare hands takes seconds over anything hard, and a fixture that
                // mines three layers down spends the case's whole budget digging.
                if (by < feetY && by >= feetY - 2 && SELF_DROPPING.containsKey(id)
                        && (bx != feetX || bz != feetZ) && (bx != feetX - 1 || bz != feetZ)) {
                    String below = bodyBlockAt(body.id(), bx, by - 1, bz, reader);
                    if (!below.isEmpty() && !"minecraft:air".equals(below)
                            && supported.stream().noneMatch(other -> stacked(solid, other))) {
                        supported.add(solid);
                    }
                }
                if (supported.size() >= 2) {
                    break;
                }
            }
            List<Solid> taken = supported;
            Solid first = taken.isEmpty() ? null : taken.getFirst();
            Solid second = taken.size() < 2 ? null : taken.get(1);
            ActorRef actor = ActorRef.body(body.id(), ToolCaller.mod(LabModuleRegistration.MOD_ID));
            EntityActionPort actions = TianshuRuntimePorts.find(EntityActionPort.class)
                    .orElseThrow(() -> new IllegalStateException("no action port on this side"));
            for (Solid target : taken) {
                var mined = await(AcceptanceEnvironment.readServer(() -> actions.mine(actor,
                        new BlockTarget(standing.dimensionId(), target.x(), target.y(), target.z()))), "mining " + target);
                require(mined.outcome() == ActionOutcome.DONE, "fixture mining failed: " + mined);
            }
            settle();
            EntityItemPort items = TianshuRuntimePorts.find(EntityItemPort.class).orElseThrow();
            await(AcceptanceEnvironment.readServer(() -> items.pickup(actor, 6)), "collecting the fixture drops");
            // What is left standing, read after the digging: entity.mine gets a block that is still there, and never
            // the one the body is standing on, because a body that breaks its own footing spends the rest of the mine
            // falling.
            Solid mine = null;
            boolean mineSoft = false;
            for (Solid candidate : solidNeighbours(body.id(), reader, feetX, feetY, feetZ)) {
                if (taken.contains(candidate) || under(candidate, first) || under(candidate, second)
                        || (candidate.x() == feetX && candidate.z() == feetZ)) {
                    continue;
                }
                // Soil first: a bare hand over stone makes progress a fraction of a block per second, and a case that
                // waits out a stone block is measuring patience rather than the mine.
                if (mine == null) {
                    mine = candidate;
                }
                if (SELF_DROPPING.containsKey(candidate.id())) {
                    mine = candidate;
                    mineSoft = true;
                    break;
                }
            }
            if (mine == null) {
                throw new NotApplicable("every solid block within reach is taken up by the holes, so entity.mine"
                        + " has nothing left to prove itself on");
            }
            // What the body actually holds, read instead of predicted: a bare hand leaves stone on the ground, so
            // what came out of the hole is the world's answer, not the fixture's expectation.
            String carried = null;
            for (Solid hole : taken) {
                String drop = SELF_DROPPING.get(hole.id());
                if (drop != null && holds(bodyInventory(body.id(), reader), drop)) {
                    carried = drop;
                    break;
                }
            }
            Stage stage = new Stage(fixtures, body.id(), spare.id(), playerId, standing.dimensionId(), feetX, feetY, feetZ,
                    taken, mine, mineSoft, carried, first == null ? mine.id() : first.id());
            stage.stock();
            return stage;
        }

        /**
         * The first thing the body is holding, or {@code null} when its hands are empty.
         *
         * <p>Read, not predicted: a bare hand leaves stone on the ground, and a fixture that assumes the hole dropped
         * an item ends up testing its own assumption. An empty answer is not a failure — the item examples say what
         * they need and skip with that reason.</p>
         */
        private static String cargoOf(String bodyId, ToolCaller reader) throws Exception {
            JsonObject view = bodyInventory(bodyId, reader);
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject slot = entry.getAsJsonObject();
                JsonElement count = slot.get("count");
                if (count != null && count.getAsInt() > 0 && slot.has("itemId")) {
                    return slot.get("itemId").getAsString();
                }
            }
            return null;
        }


        private static JsonObject bodyInventory(String id, ToolCaller reader) throws Exception {
            JsonObject envelope = call(tool("entity.inventory"), args("body", id), reader, ToolSide.SERVER);
            require(okOf(envelope), "inventory read failed: " + shortEnvelope(envelope));
            JsonObject view = result(envelope);
            require(view.has("slots") && view.get("slots").isJsonArray(), "invalid inventory: " + view);
            return view;
        }

        /** The scene in one line, so a failed assertion names the world it failed in. */
        String describe() {
            return "feet=" + feetX + "," + feetY + "," + feetZ
                    + " hole=" + holeX + "," + holeY + "," + holeZ
                    + " hole2=" + secondHoleX + "," + secondHoleY + "," + secondHoleZ
                    + " mine=" + mineX + "," + mineY + "," + mineZ
                    + " ground=" + groundId + " carried=" + carriedItem;
        }

        /** Why the kit is missing, when the session could not build one. */
        private String kitRefusal;

        /** Stocks the bench once, or remembers why it could not: every dependent example then says the same thing. */
        void stock() throws Exception {
            try {
                kit = buildKit(this);
            } catch (NotApplicable refused) {
                kitRefusal = refused.getMessage();
            }
        }

        Kit kitOrSkip() {
            if (kit != null) {
                return kit;
            }
            throw new NotApplicable(kitRefusal == null
                    ? "this session has no furnace, chest or crafting table to offer" : kitRefusal);
        }

    }

    /** One example: the call and the read that must show the effect. */
    record Exercise(String effect, boolean needsOperator, ToolSide side, Call call, Check check) {
    }

    /**
     * The blocks and items the container, crafting and machine examples work with.
     *
     * <p>Those tools need something to work on: a furnace, a chest, ingredients. A bench cannot invent them out of the
     * world it borrowed, so it builds them with the server's own actions — which is why this kit exists only where those
     * actions are on, and every example that needs it says so in its skip reason when they are not.</p>
     *
     */
    record Kit(int furnaceX, int furnaceY, int furnaceZ, int chestX, int chestY, int chestZ,
               int tableX, int tableY, int tableZ) {
    }

    /**
     * A body tool, called the way a module's logic calls it: on the authoritative side.
     *
     * <p>The client-side path rewrites a caller to the local player, and a player who is not the body's owner is
     * refused  - that refusal is the ownership rule working, not a tool failing. A module that owns the body reaches it
     * through the server side, which is exactly what {@code ACC-ENT-4} and {@code ACC-XEN-2} pin from both directions.
     * </p>
     */
    private static Exercise onServer(String effect, boolean needsOperator, Call call, Check check) {
        return new Exercise(effect, needsOperator, ToolSide.SERVER, call, check);
    }

    /** A player-side tool: reads the session's own inventory, world and client. */
    private static Exercise onClient(String effect, boolean needsOperator, Call call, Check check) {
        return new Exercise(effect, needsOperator, ToolSide.CLIENT, call, check);
    }

    interface Call {
        JsonObject apply(Stage stage, ToolCaller caller, ToolSide side) throws Exception;
    }

    interface Check {
        void accept(Stage stage, JsonObject envelope) throws Exception;
    }

    /** The example for every tool this file knows how to exercise, keyed by id. */
    static Map<ToolId, Exercise> examples() {
        Map<ToolId, Exercise> examples = new LinkedHashMap<>();
        bodyReads(examples);
        bodyActions(examples);
        movementExamples(examples);
        var oak = LabWorkflow.REPLANT_OAK;
        examples.put(ToolId.of(oak.namespace(), oak.name()), onServer("collects two logs and replants the oak", false,
                ToolExercises::harvestOak, (stage, receipt) ->
                        require(result(receipt).getAsJsonObject("outputs").get("planted").getAsBoolean(),
                                "the workflow did not confirm planting")));
        playerReads(examples);
        queries(examples);
        looseTools(examples);
        toolsWaitingForAFixture(examples);
        serverActions(examples);
        return examples;
    }

    /**
     * Tools this file deliberately does not exercise, with the reason the report prints.
     *
     * <p>Empty today: the bench's reference workflow is exercised like any other entry now that it declares inputs —
     * calling it is what proves the arguments reach its nodes and its declared outputs come back.</p>
     */
    /**
     * Tools that exist but have no example here, each with the reason.
     *
     * <p>The reference workflow is one: running it would mine the fixture the other examples stand on. Its nodes are
     * exercised one by one instead, so the workflow entry point is the only part this surface does not call.</p>
     */
    static Map<ToolId, String> notPartOfTheSurface() {
        return Map.of(ToolId.of(LabModuleRegistration.MOD_ID, "workflow.gather"),
                "the bench reference plan mines, which would disturb the fixture; its nodes are exercised one by one");
    }

    private static void bodyReads(Map<ToolId, Exercise> examples) {
        examples.put(tool("entity.status"), onServer("names the live body and its dimension", false,
                (stage, caller, side) -> call(tool("entity.status"), args("body", stage.bodyId()), caller, side),
                (stage, envelope) -> {
                    JsonObject status = result(envelope);
                    require(stage.bodyId().equals(status.get("id").getAsString()),
                            "status named " + status.get("id").getAsString() + " instead of the body");
                    require(stage.dimension().equals(status.get("dimension").getAsString()),
                            "status put the body in " + status.get("dimension").getAsString());
                }));

        examples.put(tool("entity.list"), onServer("lists the live body", false,
                (stage, caller, side) -> call(tool("entity.list"), new JsonObject(), caller, side),
                (stage, envelope) -> require(String.valueOf(envelope.get("result")).contains(stage.bodyId()),
                        "the list does not name " + stage.bodyId())));

        examples.put(tool("entity.inventory"), onServer("reads the body's own slots", false,
                (stage, caller, side) -> call(tool("entity.inventory"), args("body", stage.bodyId()), caller, side),
                (stage, envelope) -> {
                    JsonObject view = result(envelope);
                    require(view.has("slots") && view.get("slots").isJsonArray(), "no slots array: " + view);
                    if (stage.carriedItem() != null) {
                        require(view.getAsJsonArray("slots").size() > 0,
                                "the body picked a drop up but its inventory is empty");
                    }
                }));

        examples.put(tool("entity.item.inspect"), onServer("reads one slot of the body's inventory", false,
                (stage, caller, side) -> call(tool("entity.item.inspect"),
                        args("body", stage.bodyId(), "slot", firstOccupiedSlot(stage, caller, side)), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty slot answer")));

        examples.put(tool("entity.inspect"), onServer("reads a nearby player as an entity", false,
                (stage, caller, side) -> call(tool("entity.inspect"),
                        args("body", stage.bodyId(), "entity", stage.playerId()), caller, side),
                (stage, envelope) -> require(String.valueOf(envelope.get("result")).contains(stage.playerId()),
                        "the read did not name the player it was asked about")));

        examples.put(tool("entity.world.survey"), onServer("surveys the world through the body", false,
                (stage, caller, side) -> call(tool("entity.world.survey"),
                        args("body", stage.bodyId(), "biome", "minecraft:plains", "radius", 256), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty survey answer")));

        examples.put(tool("entity.world.info"), onServer("reads the world through the body", false,
                (stage, caller, side) -> call(tool("entity.world.info"), args("body", stage.bodyId()), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty world view")));

        examples.put(tool("entity.block.inspect"), onServer("reads a block through the body", false,
                (stage, caller, side) -> call(tool("entity.block.inspect"),
                        args("body", stage.bodyId(), "x", stage.mineX(), "y", stage.mineY(), "z", stage.mineZ()),
                        caller, side),
                (stage, envelope) -> require(blockIdOf(envelope).length() > 0, "no block id in the answer")));

        // Reads the block entity.mine below is about to break, while it is still there: the player-side twin of the
        // read above, and the only pair that proves both halves of the split agree on what one position holds.
        examples.put(tool("block.inspect"), onClient("reads the same block as the player", false,
                (stage, caller, side) -> call(tool("block.inspect"),
                        args("x", stage.mineX(), "y", stage.mineY(), "z", stage.mineZ()),
                        caller, side),
                (stage, envelope) -> require(blockIdOf(envelope).length() > 0, "no block id")));

        examples.put(tool("entity.scan"), onServer("finds blocks around the body", false,
                (stage, caller, side) -> call(tool("entity.scan"),
                        args("body", stage.bodyId(), "radius", 8, "limit", 16, "blocks", "minecraft:stone"),
                        caller, side),
                (stage, envelope) -> require(result(envelope).has("blocks"), "no blocks list in the answer")));

        examples.put(tool("entity.craft.available"), onServer("lists what the body could craft", false,
                (stage, caller, side) -> call(tool("entity.craft.available"),
                        args("body", stage.bodyId(), "limit", 8), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty craftable list")));

        examples.put(tool("entity.world.locate"), onServer("locates a biome from the body", false,
                (stage, caller, side) -> call(tool("entity.world.locate"),
                        args("body", stage.bodyId(), "biome", "minecraft:plains", "radius", 256), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty locate answer")));
    }

    private static void bodyActions(Map<ToolId, Exercise> examples) {
        examples.put(tool("entity.look"), onServer("turns the body towards a point", false,
                (stage, caller, side) -> call(tool("entity.look"),
                        args("body", stage.bodyId(), "x", stage.feetX() + 3, "y", stage.feetY(),
                                "z", stage.feetZ() + 3, "dimension", stage.dimension()), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "no look result")));


        // The walk moves the body, and the placement examples aim from where the body stands, so it runs after
        // them: a scene is stable only for as long as nothing in it moves.

        examples.put(tool("entity.mine"), onServer("breaks a block and the world loses it", false,
                (stage, caller, side) -> {
                    // The budget is a break's, not a query's: see callSlow. A hard block is still the mine working.
                    JsonObject broken = callSlow(tool("entity.mine"),
                            args("body", stage.bodyId(), "x", stage.mineX(), "y", stage.mineY(),
                                    "z", stage.mineZ()), caller, side);
                    require(outcome(broken).equals("DONE"),
                            "the mine answered " + outcome(broken) + ": " + detail(broken));
                    return broken;
                },
                (stage, envelope) -> {
                    settle();
                    String after = bodyBlockAt(stage.bodyId(), stage.mineX(), stage.mineY(), stage.mineZ(),
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                    require("minecraft:air".equals(after),
                            "the block at " + stage.mineX() + "," + stage.mineY() + "," + stage.mineZ()
                                    + " is still " + after + " after the body mined it");

                }));

        examples.put(tool("entity.pickup"), onServer("collects the drop into the body", false,
                (stage, caller, side) -> call(tool("entity.pickup"), args("body", stage.bodyId(), "radius", 5), caller, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "no pickup result")));



        examples.put(tool("entity.place.line"), onServer("places a line of the carried block", false,
                (stage, caller, side) -> {
                    if (stage.carriedItem() == null) {
                        throw new NotApplicable("the ground here is " + stage.groundId()
                                + ", so there is nothing to place a line of");
                    }
                    return call(tool("entity.place.line"),
                            args("body", stage.bodyId(), "item", stage.carriedItem(),
                                    "x", stage.holeX(), "y", stage.holeY(), "z", stage.holeZ(),
                                    "direction", "up", "count", 1), caller, side);
                },
                (stage, envelope) -> {
                    settle();
                    // The line aims for itself, so the check follows where it says it put the block instead of
                    // assuming it landed on the hole the fixture had in mind. Both are worth knowing: a tool that
                    // reports a position the world does not agree with is exactly what this pair catches.
                    int[] where = firstPlaced(envelope);
                    String after = bodyBlockAt(stage.bodyId(), where[0], where[1], where[2],
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                    require(stage.carriedItem().equals(after),
                            "the line reported a block at " + where[0] + "," + where[1] + "," + where[2]
                                    + ", where the world reads back as " + after);
                }));

        examples.put(tool("entity.equip"), onServer("puts the carried stack in the body's hand", false,
                (stage, caller, side) -> {
                    if (stage.carriedItem() == null) {
                        throw new NotApplicable("the ground here is " + stage.groundId() + ", which drops nothing without a tool");
                    }
                    return call(tool("entity.equip"), args("body", stage.bodyId(), "slot", 0, "target", "main"),
                            caller, side);
                },
                (stage, envelope) -> require(result(envelope).size() > 0, "no equip answer")));

        examples.put(tool("entity.attack"), onServer("strikes a disposable living body", false,
                (stage, caller, side) -> {
                    ActorPosition at = bodyPosition(stage.bodyId());
                    try (Fixtures encounter = new Fixtures()) {
                        EntityActor target = encounter.spawn(TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow(),
                                "custom", new ActorPosition(at.dimension(), at.x() + 1, at.y(), at.z()));
                        return call(tool("entity.attack"),
                                args("body", stage.bodyId(), "entity", target.id()), caller, side);
                    }
                },
                (stage, envelope) -> require("DONE".equals(outcome(envelope)), "strike did not land: " + envelope)));

        examples.put(tool("entity.place"), onServer("puts a carried block back into the world", false,
                (stage, caller, side) -> {
                    if (!stage.hasSecondHole()) {
                        throw new NotApplicable("the ground here is " + stage.groundId()
                                + ", and the body only found one hole to fill");
                    }
                    // The first placement can consume the only item of its kind. The second hole
                    // has its own drop, which may be a different block on mixed ground.
                    if (!holds(Stage.bodyInventory(stage.bodyId(), caller), stage.secondPlacementItem)) {
                        throw new NotApplicable("the second hole's drop is unavailable: " + stage.secondPlacementItem);
                    }
                    JsonObject placed = call(tool("entity.place"),
                            // Aimed at the support below the hole with face up, because that is what a placement
                            // means: the block lands on the face it was aimed at, not on the position clicked.
                            args("body", stage.bodyId(), "item", stage.secondPlacementItem, "x", stage.secondHoleX(),
                                    "y", stage.secondHoleY() - 1, "z", stage.secondHoleZ(), "face", "up"),
                            caller, side);
                    require(outcome(placed).equals("DONE") || okOf(placed),
                            "the place answered " + outcome(placed) + ": " + detail(placed));
                    return placed;
                },
                (stage, envelope) -> {
                    settle();
                    String after = bodyBlockAt(stage.bodyId(), stage.secondHoleX(), stage.secondHoleY(), stage.secondHoleZ(),
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                    require(stage.secondPlacementItem.equals(after),
                            "the placed block reads back as " + after + " instead of " + stage.secondPlacementItem);

                }));

        examples.put(tool("entity.drop"), onServer("drops the carried stack at the body's feet", false,
                (stage, caller, side) -> {
                    if (stage.carriedItem() == null) {
                        throw new NotApplicable("the ground here is " + stage.groundId() + ", so the body carries nothing to drop");
                    }
                    JsonObject dropped = call(tool("entity.drop"),
                            args("body", stage.bodyId(), "slot", firstOccupiedSlot(stage, caller, side), "count", 0),
                            caller, side);
                    // Collect it again: the stack is still in the world, and the rest of the examples still need it.
                    call(tool("entity.pickup"), args("body", stage.bodyId(), "radius", 5), caller, side);
                    return dropped;
                },
                (stage, envelope) -> require(result(envelope).size() > 0, "no drop answer")));

        examples.put(tool("entity.give"), onServer("hands the stack to the player standing there", false,
                (stage, caller, side) -> {
                    if (stage.carriedItem() == null) {
                        throw new NotApplicable("the ground here is " + stage.groundId() + ", so the body carries nothing to hand over");
                    }
                    call(tool("entity.pickup"), args("body", stage.bodyId(), "radius", 5), caller, side);
                    JsonObject handed = call(tool("entity.give"),
                            args("body", stage.bodyId(), "slot", firstOccupiedSlot(stage, caller, side),
                                    "count", 0, "target", stage.playerId()),
                            caller, side);
                    // What it handed over lands at the player's feet, inside the body's reach: take it back, so the
                    // hand-over costs the world nothing but the gesture.
                    call(tool("entity.pickup"), args("body", stage.bodyId(), "radius", 6), caller, side);
                    return handed;
                },
                (stage, envelope) -> require(result(envelope).size() > 0, "no hand-over answer")));
    }

    /**
     * The body's first non-empty slot, asked rather than assumed.
     *
     * <p>Equipping moves the stack to the hand and a drop moves it to the ground; the next pickup puts it wherever
     * the inventory finds room, which is not slot 0. A worked example that keeps saying "slot 0" ends up testing the
     * bench's guess about slot allocation instead of the tool it names.</p>
     */
    private static int firstOccupiedSlot(Stage stage, ToolCaller caller, ToolSide side) throws Exception {
        JsonObject envelope = call(tool("entity.inventory"), args("body", stage.bodyId()), caller, side);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the body's inventory could not be read: " + codeOf(envelope));
        }
        JsonObject view = result(envelope);
        if (!view.has("slots") || !view.get("slots").isJsonArray()) {
            throw new AssertionError("no slots array in " + shortEnvelope(envelope));
        }
        for (JsonElement entry : view.getAsJsonArray("slots")) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            JsonElement count = slot.get("count");
            if (count != null && count.getAsInt() > 0 && slot.has("slot")) {
                return slot.get("slot").getAsInt();
            }
        }
        throw new NotApplicable("the body has nothing in its inventory to handle");
    }

    /**
     * A slot the player really has something in.
     *
     * <p>Slot zero is an assumption: whether it holds anything depends on what the session was doing before, and a
     * case that fails on an empty slot is failing on its own guess. The inventory is asked first, and a player who is
     * carrying nothing says so instead of turning it into a red case.</p>
     */
    private static int occupiedPlayerSlot(ToolCaller reader, ToolSide side) throws Exception {
        JsonObject envelope = call(tool("inventory.inspect"), new JsonObject(), reader, side);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the player's inventory could not be read: " + codeOf(envelope));
        }
        JsonObject view = result(envelope);
        if (view.has("slots") && view.get("slots").isJsonArray()) {
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject slot = entry.getAsJsonObject();
                JsonElement count = slot.get("count");
                if (count != null && count.getAsInt() > 0 && slot.has("slot")) {
                    return slot.get("slot").getAsInt();
                }
            }
        }
        throw new NotApplicable("the player is carrying nothing, so there is no slot to read");
    }

    /** Whether the inventory view holds {@code itemId} in any slot. */
    private static boolean holds(JsonObject inventoryView, String itemId) {
        if (!inventoryView.has("slots") || !inventoryView.get("slots").isJsonArray()) {
            return false;
        }
        for (JsonElement entry : inventoryView.getAsJsonArray("slots")) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject slot = entry.getAsJsonObject();
            JsonElement count = slot.get("count");
            JsonElement id = slot.get("itemId");
            if (count != null && count.getAsInt() > 0 && id != null && itemId.equals(id.getAsString())) {
                return true;
            }
        }
        return false;
    }
    /**
     * A call that waits out the caller's rate limit instead of failing on it.
     *
     * <p>The limiter is a real gate for player-driven calls — two writes a second — and that is exactly what these
     * actions are. A fixture that fires three of them in a row is the thing that is wrong, not the gate, so the honest
     * answer is to wait for the bucket rather than to report the platform refusing its own bench.</p>
     */
    private static JsonObject callWhileLimited(ToolId tool, JsonObject args, ToolCaller caller, ToolSide side)
            throws Exception {
        JsonObject answer = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            answer = call(tool, args, caller, side);
            if (!"RATE_LIMITED".equals(codeOf(answer))) {
                return answer;
            }
            Thread.sleep(700L);
        }
        return answer;
    }
    private static Kit buildKit(Stage stage) throws Exception {
        ToolCaller server = operatorCaller(stage);
        Object[][] stock = {{"minecraft:oak_planks", 8}, {"minecraft:coal", 8}, {"minecraft:raw_iron", 4}};
        for (Object[] entry : stock) {
            JsonObject given = callWhileLimited(tool("server.give"), args("item", entry[0], "count", entry[1]),
                    server, ToolSide.SERVER);
            fixtureAccepted(given, "stocking " + entry[0]);
        }
        // A give that answered but landed nowhere would turn every example that follows into its own mystery.
        settle();
        JsonObject stocked = call(tool("inventory.inspect"), new JsonObject(), ToolCaller.player("lab", true),
                ToolSide.CLIENT);
        if (!okOf(stocked) || !holds(result(stocked), "minecraft:oak_planks")) {
            throw new IllegalStateException("the bench could not confirm the stock reached the player: "
                    + shortEnvelope(stocked));
        }
        // Off to the side of the body's own working spot, and off the line it walks later: the kit must not become
        // the reason a different example fails to move.
        int gy = stage.feetY();
        int gz = stage.feetZ() - 2;
        BlockSpot furnaceAt = new BlockSpot(stage.feetX() - 1, gy, gz);
        BlockSpot chestAt = new BlockSpot(stage.feetX() + 1, gy, gz);
        BlockSpot tableAt = new BlockSpot(stage.feetX(), gy, gz);
        ToolCaller reader = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
        for (BlockSpot spot : List.of(furnaceAt, chestAt, tableAt)) {
            if (!"minecraft:air".equals(bodyBlockAt(stage.bodyId(), spot.x(), spot.y(), spot.z(), reader))) {
                throw new NotApplicable("the bench needs three empty positions near the player");
            }
        }
        place(stage, server, furnaceAt, "minecraft:furnace");
        place(stage, server, chestAt, "minecraft:chest");
        place(stage, server, tableAt, "minecraft:crafting_table");
        return new Kit(furnaceAt.x(), furnaceAt.y(), furnaceAt.z(), chestAt.x(), chestAt.y(), chestAt.z(),
                tableAt.x(), tableAt.y(), tableAt.z());
    }

    /** One position the kit occupies, so a mistake in the order of six numbers cannot pass as a coordinate. */
    record BlockSpot(int x, int y, int z) {
    }

    private static void fixtureAccepted(JsonObject envelope, String action) {
        if ("NO_PERMISSION".equals(codeOf(envelope)) || "DISABLED".equals(codeOf(envelope))) {
            throw new NotApplicable(action + ": " + shortEnvelope(envelope));
        }
        if (!okOf(envelope) || !answered(envelope)) {
            throw new IllegalStateException(action + ": " + shortEnvelope(envelope));
        }
    }

    private static void place(Stage stage, ToolCaller server, BlockSpot spot, String blockId) throws Exception {
        place(stage, server, spot, blockId, Set.of(blockId));
    }

    private static void place(Stage stage, ToolCaller server, BlockSpot spot, String blockId,
                              Set<String> expectedAtCleanup) throws Exception {
        fixtureAccepted(setBlock(server, spot, blockId), "placing " + blockId);
        stage.fixtures.own(() -> {
            GamePlayerPose pose = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (pose == null || !stage.dimension().equals(pose.dimensionId())) {
                throw new IllegalStateException("cannot clear " + spot + " outside the fixture dimension");
            }
            String current = bodyBlockAt(stage.bodyId(), spot.x(), spot.y(), spot.z(),
                    ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
            if ("minecraft:air".equals(current) && expectedAtCleanup.contains(current)) return;
            if (!expectedAtCleanup.contains(current)) {
                throw new IllegalStateException("expected " + blockId + " at " + spot + ", found " + current);
            }
            JsonObject removed = setBlock(server, spot, "minecraft:air");
            if (!okOf(removed)) {
                throw new IllegalStateException("clearing " + spot + ": " + shortEnvelope(removed));
            }
        });
    }

    private static JsonObject setBlock(ToolCaller caller, BlockSpot spot, String block) throws Exception {
        return callWhileLimited(tool("server.setblock"), args("x", spot.x(), "y", spot.y(), "z", spot.z(),
                "block", block), caller, ToolSide.SERVER);
    }

    /** The body's first empty inventory slot: a hand-over into an occupied slot is refused, and rightly so. */
    private static int freeBodySlot(Stage stage, ToolCaller reader) throws Exception {
        JsonObject envelope = call(tool("entity.inventory"), args("body", stage.bodyId()), reader, ToolSide.SERVER);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the body's inventory could not be read: " + codeOf(envelope));
        }
        java.util.Set<Integer> taken = new java.util.HashSet<>();
        JsonObject view = result(envelope);
        if (view.has("slots") && view.get("slots").isJsonArray()) {
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (entry.isJsonObject() && entry.getAsJsonObject().has("slot")) {
                    taken.add(entry.getAsJsonObject().get("slot").getAsInt());
                }
            }
        }
        for (int slot = 0; slot < 36; slot++) {
            if (!taken.contains(slot)) {
                return slot;
            }
        }
        throw new NotApplicable("the body's inventory is full");
    }
    /**
     * The player-side call, made as the player.
     *
     * <p>A player-side tool refuses an agent caller: "a agent drives a body, so it uses the entity-side tool". The bench
     * is not that agent here, it is the player whose inventory it is filling, so the call carries the player's identity
     * and runs on the side the player's own tools run on.</p>
     */
    private static JsonObject playerCall(ToolId tool, JsonObject args, ToolCaller ignored, ToolSide side)
            throws Exception {
        return callWhileLimited(tool, args, ToolCaller.player(localPlayer(), true), ToolSide.CLIENT);
    }

    /**
     * Puts {@code count} of {@code itemId} from the player's inventory into the bench chest.
     *
     * <p>The container slot named here is where the stack is meant to land, and a slot that already holds something
     * cannot take it, so the fixture offers the first few slots in turn and stops at the one that accepted: the chest's
     * occupancy is the world's business, not something the bench can assume.</p>
     */
    private static JsonObject fillChest(Stage stage, Kit kit, String itemId, int count, ToolCaller reader)
            throws Exception {
        int from = playerSlotOf(itemId, reader);
        JsonObject last = null;
        for (int slot = 0; slot < 9; slot++) {
            last = playerCall(tool("container.transfer"), args("x", kit.chestX(), "y", kit.chestY(),
                    "z", kit.chestZ(), "containerSlot", slot, "playerSlot", from, "count", count, "toPlayer", false),
                    null, null);
            JsonObject result = last.has("result") && last.get("result").isJsonObject()
                    ? last.getAsJsonObject("result") : new JsonObject();
            if (okOf(last) && (!result.has("moved") || result.get("moved").getAsInt() > 0)) {
                return last;
            }
        }
        throw new AssertionError("the chest would not take any " + itemId + ": " + shortEnvelope(last));
    }

    /**
     * Moves items out of the chest into the body until it holds {@code itemId}.
     *
     * <p>The chest already carries what earlier examples left in it, so which slot holds what is not something the
     * fixture can know up front: it takes from the container's slots in order and stops at the first one that delivers
     * what the caller asked for.</p>
     */
    private static void takeFromChest(Stage stage, Kit kit, String itemId, int needed, ToolCaller reader)
            throws Exception {
        for (int slot = 0; slot < 9 && bodyCount(stage, itemId) < needed; slot++) {
            int missing = needed - bodyCount(stage, itemId);
            call(tool("entity.transfer"), args("body", stage.bodyId(), "x", kit.chestX(), "y", kit.chestY(),
                    "z", kit.chestZ(), "containerSlot", slot, "playerSlot", freeBodySlot(stage, reader),
                    "count", Math.min(missing, 8), "toPlayer", true), reader, ToolSide.SERVER);
        }
        if (bodyCount(stage, itemId) < needed) {
            throw new AssertionError("the chest never handed the body " + needed + " of " + itemId);
        }
    }

    /** How many of {@code itemId} the body is carrying, from the authoritative inventory. */
    private static int bodyCount(Stage stage, String itemId) throws Exception {
        return bodyCount(stage.bodyId(), itemId);
    }

    private static int bodyCount(String body, String itemId) throws Exception {
        JsonObject envelope = call(tool("entity.inventory"), args("body", body),
                ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL), ToolSide.SERVER);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the body's inventory could not be read: " + codeOf(envelope));
        }
        int total = 0;
        JsonObject view = result(envelope);
        if (view.has("slots") && view.get("slots").isJsonArray()) {
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject slot = entry.getAsJsonObject();
                JsonElement id = slot.get("itemId");
                JsonElement count = slot.get("count");
                if (id != null && count != null && itemId.equals(id.getAsString())) {
                    total += count.getAsInt();
                }
            }
        }
        return total;
    }

    private static String localPlayer() throws Exception {
        String id = AcceptanceEnvironment.readGame(ClientGameContextPort::playerId);
        if (id == null || id.isBlank()) {
            throw new NotApplicable("no world is loaded, so there is no player to act as");
        }
        return id;
    }
    /** Whether the body's authoritative inventory holds {@code itemId} in any slot. */
    private static boolean bodyHolds(Stage stage, String itemId) throws Exception {
        JsonObject envelope = call(tool("entity.inventory"), args("body", stage.bodyId()),
                ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL), ToolSide.SERVER);
        return okOf(envelope) && holds(result(envelope), itemId);
    }
    /** The body's first slot holding {@code itemId}, read from the authoritative inventory. */
    private static int bodySlotOf(Stage stage, String itemId, ToolCaller reader) throws Exception {
        JsonObject envelope = call(tool("entity.inventory"), args("body", stage.bodyId()), reader, ToolSide.SERVER);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the body's inventory could not be read: " + codeOf(envelope));
        }
        JsonObject view = result(envelope);
        if (view.has("slots") && view.get("slots").isJsonArray()) {
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject slot = entry.getAsJsonObject();
                JsonElement count = slot.get("count");
                JsonElement id = slot.get("itemId");
                if (count != null && count.getAsInt() > 0 && id != null && itemId.equals(id.getAsString())
                        && slot.has("slot")) {
                    return slot.get("slot").getAsInt();
                }
            }
        }
        throw new NotApplicable("the body carries no " + itemId);
    }
    /** The player's first slot holding {@code itemId}, asked of the authoritative inventory. */
    private static int playerSlotOf(String itemId, ToolCaller reader) throws Exception {
        JsonObject envelope = call(tool("inventory.inspect"), new JsonObject(), reader, ToolSide.CLIENT);
        if (!okOf(envelope)) {
            throw new IllegalStateException("the player's inventory could not be read: " + codeOf(envelope));
        }
        JsonObject view = result(envelope);
        if (view.has("slots") && view.get("slots").isJsonArray()) {
            for (JsonElement entry : view.getAsJsonArray("slots")) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject slot = entry.getAsJsonObject();
                JsonElement count = slot.get("count");
                JsonElement id = slot.get("itemId");
                if (count != null && count.getAsInt() > 0 && id != null && itemId.equals(id.getAsString())
                        && slot.has("slot")) {
                    return slot.get("slot").getAsInt();
                }
            }
        }
        throw new NotApplicable("the player carries no " + itemId);
    }

    private static void playerReads(Map<ToolId, Exercise> examples) {
        ToolCaller reader = ToolCaller.player("lab", true);
        examples.put(tool("world.info"), onClient("describes the open session", false,
                (stage, caller, side) -> call(tool("world.info"), new JsonObject(), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty session view")));

        examples.put(tool("inventory.inspect"), onClient("reads the player's occupied slots", false,
                (stage, caller, side) -> call(tool("inventory.inspect"), new JsonObject(), reader, side),
                (stage, envelope) -> require(result(envelope).has("slots"), "no slots array")));

        examples.put(tool("item.inspect"), onClient("reads one slot of the player's inventory", false,
                (stage, caller, side) -> call(tool("item.inspect"), args("slot", occupiedPlayerSlot(reader, side)),
                        reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "no slot answer")));

        examples.put(tool("capability.read"), onClient("lists what the platform offers", false,
                (stage, caller, side) -> call(tool("capability.read"), new JsonObject(), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty listing")));

        examples.put(tool("client.pack.list"), onClient("lists the resource packs this client loaded", false,
                (stage, caller, side) -> call(tool("client.pack.list"), new JsonObject(), reader, side),
                (stage, envelope) -> require(answered(envelope), "no pack list")));

        examples.put(tool("client.audio.set"), onClient("sets one sound channel", false,
                (stage, caller, side) -> call(tool("client.audio.set"), args("channel", "master", "volume", 100),
                        reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "no channel answer")));

        examples.put(tool("client.audio.list"), onClient("lists the sound channels this client has", false,
                (stage, caller, side) -> call(tool("client.audio.list"), new JsonObject(), reader, side),
                (stage, envelope) -> require(answered(envelope), "no channel list")));

        examples.put(tool("server.say"), onClient("speaks one line in the player's chat", false,
                (stage, caller, side) -> call(tool("server.say"), args("text", "tianshu acceptance"), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "the line was not spoken")));
    }

    private static void queries(Map<ToolId, Exercise> examples) {
        ToolCaller reader = ToolCaller.player("lab", true);
        examples.put(tool("recipe.query"), onClient("resolves a real recipe", false,
                (stage, caller, side) -> call(tool("recipe.query"), args("outputItemId", "minecraft:stick"), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty recipe")));

        examples.put(tool("loot.query"), onClient("resolves a real loot table", false,
                (stage, caller, side) -> call(tool("loot.query"), args("blockId", "minecraft:stone"), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty loot table")));

        examples.put(tool("tag.query"), onClient("resolves a real tag", false,
                (stage, caller, side) -> call(tool("tag.query"), args("tagId", "minecraft:logs"), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty tag")));

        examples.put(tool("world.locate"), onClient("locates a biome from the player", false,
                (stage, caller, side) -> call(tool("world.locate"),
                        args("biome", "minecraft:plains", "radius", 256), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty locate answer")));

        examples.put(tool("world.survey"), onClient("surveys the world from the player", false,
                (stage, caller, side) -> call(tool("world.survey"),
                        args("biome", "minecraft:plains", "radius", 256), reader, side),
                (stage, envelope) -> require(result(envelope).size() > 0, "an empty survey answer")));
    }

    private static void movementExamples(Map<ToolId, Exercise> examples) {
        examples.put(tool("entity.sequence"), onServer("runs look then move as one sequence", false,
                (stage, caller, side) -> {
                    JsonArray steps = new JsonArray();
                    WalkCourse course = walkCourse(stage, caller);
                    JsonObject target = course.target();
                    steps.add(step("look", target));
                    steps.add(step("move", target));
                    JsonObject args = args("body", course.bodyId());
                    args.add("steps", steps);
                    return call(tool("entity.sequence"), args, caller, side);
                },
                (stage, envelope) -> {
                    JsonObject report = result(envelope);
                    require(report.get("failedIndex").getAsInt() == -1, "sequence stopped: " + report);
                    require(report.has("steps") && report.get("steps").isJsonArray(), "no step report: " + report);
                    require(report.getAsJsonArray("steps").size() == 2, "only "
                            + report.getAsJsonArray("steps").size() + " of 2 steps ran");
                }));

        examples.put(tool("entity.route"), onServer("plans a route to where the body already stands", false,
                (stage, caller, side) -> {
                    ActorPosition here = bodyPosition(stage.bodyId());
                    JsonObject reply = call(tool("entity.route"),
                            args("body", stage.bodyId(), "action", "plan", "x", here.x(), "y", here.y(), "z", here.z()),
                            caller, side);
                    if (okOf(reply)) {
                        JsonObject route = result(reply).getAsJsonObject("route");
                        require(route.has("nodes") && route.get("dimension").getAsString().equals(stage.dimension()),
                                "the plan came back without nodes in the body's dimension: " + reply);
                    }
                    return reply;
                },
                (stage, envelope) -> {
                    JsonObject route = result(envelope).getAsJsonObject("route");
                    require(route.has("nodes"), "no nodes in the planned route");
                }));

        examples.put(tool("entity.input"), onServer("lets go of everything a body was holding", false,
                (stage, caller, side) -> call(tool("entity.input"),
                        args("body", stage.bodyId(), "release", true), caller, side),
                (stage, envelope) -> require(!result(envelope).get("held").getAsBoolean(),
                        "releasing left the body holding input")));
        examples.put(tool("entity.move"), onServer("walks the body to a neighbouring block", false,
                (stage, caller, side) -> {
                    WalkCourse course = walkCourse(stage, caller);
                    JsonObject target = course.target();
                    target.addProperty("body", course.bodyId());
                    JsonObject reply = call(tool("entity.move"), target, caller, side);
                    // Only a DONE promises an arrival. A REJECTED walk has a reason worth reading, and asserting a
                    // position for it replaced that reason with "the body is not there" - the symptom of whatever
                    // the reason says.
                    if ("DONE".equals(outcome(reply))) {
                        ActorPosition at = bodyPosition(course.bodyId());
                        double dx = at.x() - target.get("x").getAsDouble();
                        double dy = at.y() - target.get("y").getAsDouble();
                        double dz = at.z() - target.get("z").getAsDouble();
                        double radius = MoveOptions.DEFAULT.arriveRadius();
                        require(dx * dx + dy * dy + dz * dz <= radius * radius,
                                "target " + target + ", body at " + at);
                    } else if (okOf(reply)) {
                        require(false, "the walk answered " + outcome(reply) + ": " + reply);
                    }
                    return reply;
                },
                (stage, envelope) -> require("DONE".equals(outcome(envelope)), "walk did not finish")));

   }

    /**
     * Tools whose fixture this session cannot build, each said out loud.
     *
     * <p>An example that throws {@link NotApplicable} is not a hole in the report: it is a named, reasoned line
     * saying what would have to exist for the tool to be called. The alternative  - leaving the tool unmentioned  -      * reads exactly like a tool nobody needed to check.</p>
     */
    private static void toolsWaitingForAFixture(Map<ToolId, Exercise> examples) {
        examples.put(tool("entity.craft"), onServer("crafts one recipe from the body's own ingredients", false,
                (stage, caller, side) -> {
                    Kit kit = stage.kitOrSkip();
                    // The body needs ingredients of its own: put planks in the chest as the player, then take them out
                    // as the body, which is the pair of tools a mod would use for the same job.
                    fillChest(stage, kit, "minecraft:oak_planks", 8, caller);
                    takeFromChest(stage, kit, "minecraft:oak_planks", 4, caller);
                    JsonObject crafted = call(tool("entity.craft"), args("body", stage.bodyId(),
                            "recipeId", "minecraft:stick"), caller, side);
                    return crafted;
                },
                (stage, envelope) -> {
                    // The body's inventory is server state, so this read can insist on seeing the result.
                    require(bodyHolds(stage, "minecraft:stick"),
                            "the body's inventory never showed the sticks: " + shortEnvelope(envelope));
                }));

        examples.put(tool("entity.machine"), onServer("works a furnace with the body's inventory", false,
                (stage, caller, side) -> {
                    Kit kit = stage.kitOrSkip();
                    // The body needs fuel of its own: coal goes player to chest, chest to body, body to furnace.
                    fillChest(stage, kit, "minecraft:coal", 4, caller);
                    takeFromChest(stage, kit, "minecraft:coal", 1, caller);
                    int fuel = bodySlotOf(stage, "minecraft:coal", caller);
                    JsonObject worked = call(tool("entity.machine"), args("body", stage.bodyId(),
                            "x", kit.furnaceX(), "y", kit.furnaceY(), "z", kit.furnaceZ(),
                            "operation", "insert_fuel", "playerSlot", fuel), caller, side);
                    return worked;
                },
                (stage, envelope) -> {
                    JsonObject worked = result(envelope);
                    require(worked.has("operation") && "insert_fuel".equals(worked.get("operation").getAsString()),
                            "the furnace answered for another operation: " + worked);
                }));

        examples.put(tool("entity.transfer"), onServer("moves items between a container and the body", false,
                (stage, caller, side) -> {
                    Kit kit = stage.kitOrSkip();
                    // Into the chest first, so the body has something to take: the pair is one operation seen from two
                    // sides, and the body side is only meaningful on a container that already holds something.
                    int from = playerSlotOf("minecraft:oak_planks", caller);
                    playerCall(tool("container.transfer"), args("x", kit.chestX(), "y", kit.chestY(), "z", kit.chestZ(),
                            "containerSlot", 0, "playerSlot", from, "count", 2, "toPlayer", false), caller, side);
                    JsonObject moved = call(tool("entity.transfer"), args("body", stage.bodyId(),
                            "x", kit.chestX(), "y", kit.chestY(), "z", kit.chestZ(), "containerSlot", 0,
                            "playerSlot", 0, "count", 1, "toPlayer", true), caller, side);
                    return moved;
                },
                (stage, envelope) -> {
                    String carried = Stage.cargoOf(stage.bodyId(),
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                    require(carried != null, "the body still carries nothing after taking from the chest");
                }));

        examples.put(tool("container.transfer"), onClient("moves items between a container and the player", false,
                (stage, caller, side) -> {
                    Kit kit = stage.kitOrSkip();
                    int from = playerSlotOf("minecraft:oak_planks", caller);
                    JsonObject moved = call(tool("container.transfer"),
                            args("x", kit.chestX(), "y", kit.chestY(), "z", kit.chestZ(), "containerSlot", 0,
                                    "playerSlot", from, "count", 4, "toPlayer", false), caller, side);
                    return moved;
                },
                (stage, envelope) -> {
                    JsonObject moved = result(envelope);
                    require(moved.has("moved") || moved.has("count") || moved.has("containerSlot"),
                            "the transfer answered without saying what moved: " + moved);
                }));

        examples.put(tool("block.machine"), onClient("works a furnace as the player", false,
                (stage, caller, side) -> {
                    Kit kit = stage.kitOrSkip();
                    int fuel = playerSlotOf("minecraft:coal", caller);
                    JsonObject worked = call(tool("block.machine"), args("x", kit.furnaceX(), "y", kit.furnaceY(),
                            "z", kit.furnaceZ(), "operation", "insert_fuel", "playerSlot", fuel), caller, side);
                    return worked;
                },
                (stage, envelope) -> {
                    JsonObject worked = result(envelope);
                    require(worked.has("operation") && "insert_fuel".equals(worked.get("operation").getAsString()),
                            "the furnace answered for another operation: " + worked);
                }));

        examples.put(tool("craft.recipe"), onClient("crafts one recipe from the player's inventory", false,
                (stage, caller, side) -> {
                    stage.kitOrSkip();
                    JsonObject crafted = call(tool("craft.recipe"), args("recipeId", "minecraft:stick"),
                            caller, side);
                    if (!okOf(crafted)) return crafted;
                    // The craft runs on the server, and the only inventory the bench can read is the client's copy,
                    // which the game updates on its own schedule: wait for the copy rather than sampling it once.
                    JsonObject view = null;
                    boolean seen = false;
                    for (int attempt = 0; attempt < 6 && !seen; attempt++) {
                        settle();
                        view = result(call(tool("inventory.inspect"), new JsonObject(),
                                ToolCaller.player("lab", true), ToolSide.CLIENT));
                        seen = holds(view, "minecraft:stick");
                    }
                    if (!seen) {
                        throw new AssertionError("the craft answered " + shortEnvelope(crafted)
                                + " but the player's inventory copy never showed it");
                    }
                    return crafted;
                },
                (stage, envelope) -> {
                    JsonObject made = result(envelope);
                    require("minecraft:stick".equals(made.get("itemId").getAsString()),
                            "the craft answered " + made);
                }));
    }

    private static void serverActions(Map<ToolId, Exercise> examples) {
        // Cheat-grade actions: the declaration exists here so an operator session verifies them, and every one of
        // them reports its refusal as a skip in a session without an operator.
        examples.put(tool("server.time"), onServer("sets the level time", true,
                (stage, caller, side) -> callWhileLimited(tool("server.time"), args("time", "night"), operatorCaller(stage), side),
                (stage, envelope) -> {
                    require(answered(envelope), "no answer");
                    // Read back through the body: the authoritative level is the one the action changed, and the
                    // client's copy of a world fact is allowed to be a tick behind.
                    JsonObject world = result(call(tool("entity.world.info"),
                            args("body", stage.bodyId()), ToolCaller.agent(LabModuleRegistration.MOD_ID, true,
                                    ToolAutonomy.FULL), ToolSide.SERVER));
                    long dayTime = world.get("dayTime").getAsLong();
                    require(dayTime % 24_000L >= 12_000L,
                            "the day time is " + dayTime + " after asking for night: " + shortEnvelope(envelope));
                }));
        examples.put(tool("server.weather"), onServer("sets the level weather", true,
                (stage, caller, side) -> callWhileLimited(tool("server.weather"), args("weather", "rain"), operatorCaller(stage), side),
                (stage, envelope) -> {
                    require(answered(envelope), "no answer");
                    JsonObject world = result(call(tool("entity.world.info"), args("body", stage.bodyId()),
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL), ToolSide.SERVER));
                    String weather = world.get("weather").getAsString().toLowerCase(java.util.Locale.ROOT);
                    require(weather.contains("rain") || weather.contains("thunder"),
                            "the weather reads back as " + weather + " after asking for rain: " + shortEnvelope(envelope));
                }));
        examples.put(tool("server.gamemode"), onServer("sets the player's game mode", true,
                (stage, caller, side) -> callWhileLimited(tool("server.gamemode"), args("value", "creative"), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.give"), onServer("gives the player an item", true,
                (stage, caller, side) -> callWhileLimited(tool("server.give"),
                        args("item", "minecraft:stone", "count", 1), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.broadcast"), onServer("broadcasts one line", true,
                (stage, caller, side) -> callWhileLimited(tool("server.broadcast"),
                        args("text", "tianshu acceptance"), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.effect"), onServer("gives the player a status effect", true,
                (stage, caller, side) -> callWhileLimited(tool("server.effect"),
                        args("effect", "minecraft:speed", "seconds", 5, "amplifier", 0), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.xp"), onServer("changes the player's experience by one level", true,
                (stage, caller, side) -> {
                    int before = AcceptanceEnvironment.readGame(game -> game.capturePlayerStatus().experienceLevel());
                    JsonObject reply = callWhileLimited(tool("server.xp"), args("levels", 1), operatorCaller(stage), side);
                    if (okOf(reply)) {
                        for (int attempt = 0; attempt < 10; attempt++) {
                            if (AcceptanceEnvironment.readGame(game -> game.capturePlayerStatus().experienceLevel())
                                    == before + 1) return reply;
                            settle();
                        }
                        throw new AssertionError("XP level never reached " + (before + 1));
                    }
                    return reply;
                },
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.difficulty"), onServer("sets the difficulty", true,
                (stage, caller, side) -> callWhileLimited(tool("server.difficulty"), args("value", "normal"), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.gamerule"), onServer("sets one game rule", true,
                (stage, caller, side) -> callWhileLimited(tool("server.gamerule"),
                        args("rule", "doDaylightCycle", "value", "true"), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.spawn_entity"), onServer("spawns an entity at the player", true,
                (stage, caller, side) -> callWhileLimited(tool("server.spawn_entity"),
                        args("type", "minecraft:pig", "count", 1), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.setblock"), onServer("places one block at a position", true,
                (stage, caller, side) -> callWhileLimited(tool("server.setblock"),
                        args("x", stage.mineX(), "y", stage.mineY(), "z", stage.mineZ(),
                                "block", stage.mineBlockId()), operatorCaller(stage), side),
                (stage, envelope) -> {
                    require(answered(envelope), "no answer");
                    settle();
                    String after = bodyBlockAt(stage.bodyId(), stage.mineX(), stage.mineY(), stage.mineZ(),
                            ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL));
                    require(stage.mineBlockId().equals(after),
                            "the block placed by the server reads back as " + after);

                }));
        examples.put(tool("server.teleport"), onServer("teleports the player to the body's spot", true,
                (stage, caller, side) -> callWhileLimited(tool("server.teleport"),
                        args("x", stage.feetX(), "y", stage.feetY(), "z", stage.feetZ()), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.enchant"), onServer("enchants what the player holds", true,
                (stage, caller, side) -> {
                    JsonObject enchanted = callWhileLimited(tool("server.enchant"),
                            args("enchantment", "minecraft:unbreaking", "level", 1), operatorCaller(stage), side);
                    if (!okOf(enchanted) && "FAILED".equals(codeOf(enchanted))) {
                        throw new NotApplicable("what the player holds cannot take that enchantment");
                    }
                    return enchanted;
                },
                (stage, envelope) -> require(answered(envelope), "no answer")));
        examples.put(tool("server.kill"), onServer("removes one entity by its id", true,
                (stage, caller, side) -> callWhileLimited(tool("server.kill"), args("id", stage.spareBodyId()), operatorCaller(stage), side),
                (stage, envelope) -> require(answered(envelope), "no answer")));
    }

    /**
     * Stabilizes the player's position before using it as the fixture origin.
     *
     * <p>Every coordinate the scene uses is derived from this pose, so a pose read while the client is still settling
     * moves the whole scene: a player reported one or two blocks into the ground pushes the holes and the mine below
     * the world floor, where nothing can be inspected or mined and the failures read as unrelated tools misbehaving.</p>
     */
    private static GamePlayerPose settledPose(GamePlayerPose pose, String playerId) throws Exception {
        ToolCaller operator = ToolCaller.player(playerId, true);
        JsonObject lifted;
        try {
            lifted = call(tool("server.teleport"),
                    args("x", (int) Math.floor(pose.x()), "y", (int) Math.floor(pose.y()) + 2,
                            "z", (int) Math.floor(pose.z())), operator, ToolSide.SERVER);
        } catch (Exception | AssertionError refused) {
            lifted = null;
        }
        if (lifted == null || !okOf(lifted)) {
            // Lifting the player is a convenience, not a requirement: `server.teleport` is a cheat-tier tool and a
            // suite may switch it off. The scene then runs on the pose the client reports, which is what this file
            // did before the lift existed.
            return pose;
        }

        GamePlayerPose previous = null;
        boolean observedTeleport = false;
        for (int attempt = 0; attempt < 20; attempt++) {
            Thread.sleep(150L);
            GamePlayerPose now = AcceptanceEnvironment.readGame(ClientGameContextPort::capturePlayerPose);
            if (now == null || !pose.dimensionId().equals(now.dimensionId())) {
                throw new IllegalStateException("player world changed while preparing the acceptance position");
            }
            observedTeleport |= !samePose(pose, now);
            if (observedTeleport && previous != null && samePose(previous, now)) {
                return now;
            }
            previous = now;
        }
        throw new IllegalStateException("player position did not settle after the acceptance teleport");
    }

    private static boolean samePose(GamePlayerPose first, GamePlayerPose second) {
        return first.dimensionId().equals(second.dimensionId())
                && Math.abs(first.x() - second.x()) < 1.0E-3D
                && Math.abs(first.y() - second.y()) < 1.0E-3D
                && Math.abs(first.z() - second.z()) < 1.0E-3D;
    }

    /**
     * The player identity the cheat-grade actions run as, with operator rights and on the authoritative side.
     *
     * <p>Two things force this shape. The action executes for a player, so the caller has to be that player and not a
     * module id. And a module asking over the wire is deliberately refused operator rights — "an agent does not become
     * an operator by speaking in an operator's session" — while a module calling in-process is the server's own code,
     * which is exactly what these switches exist for.</p>
     */
    private static ToolCaller operatorCaller(Stage stage) {
        return ToolCaller.player(stage.playerId(), true);
    }

    private static void looseTools(Map<ToolId, Exercise> examples) {
        examples.put(tool("container.inspect"), onClient("reads the open container, open or not", false,
                (stage, caller, side) -> call(tool("container.inspect"), new JsonObject(), caller, side),
                (stage, envelope) -> {
                    JsonObject view = result(envelope);
                    require(view.has("open"), "no open flag in " + view);
                }));

        examples.put(tool("craft.available"), onClient("lists what the player could craft", false,
                (stage, caller, side) -> call(tool("craft.available"), args("limit", 8), caller, side),
                (stage, envelope) -> require(answered(envelope), "no craftable list")));

        examples.put(tool("client.pack.set"), onClient("sets one resource pack's state", false,
                (stage, caller, side) -> call(tool("client.pack.set"),
                        args("pack", "vanilla", "enabled", true), caller, side),
                (stage, envelope) -> require(answered(envelope), "no pack answer")));

        examples.put(tool("command.run"), onClient("asks to run a command and is handed a token", true,
                (stage, caller, side) -> callEnabled(tool("command.run"),
                        args("line", "time query daytime"), caller, side),
                (stage, envelope) -> checkApproval(result(envelope))));

        examples.put(tool("entity.command.run"), onServer("has the body ask for a command and is handed a token", true,
                (stage, caller, side) -> {
                    JsonObject asked = callEnabled(tool("entity.command.run"),
                            args("body", stage.bodyId(), "line", "time query daytime"), caller, side);
                    String code = codeOf(asked);
                    if (!answered(asked) && ("NO_PERMISSION".equals(code) || "DISABLED".equals(code)
                            || "UNSUPPORTED_SIDE".equals(code))) {
                        // A body may only ask for commands where the server's NPC ceiling allows cheat-grade
                        // work; below it the tool is refused before it can produce a token.
                        throw new NotApplicable("this server does not let a body ask for commands: " + code);
                    }
                    return asked;
                },
                (stage, envelope) -> checkApproval(result(envelope))));

        examples.put(tool("entity.interact"), onServer("presses whatever is at the target position", false,
                (stage, caller, side) -> {
                    JsonObject pressed = call(tool("entity.interact"),
                            args("body", stage.bodyId(), "x", stage.holeX(), "y", stage.holeY(),
                                    "z", stage.holeZ()), caller, side);
                    return orNotApplicable(pressed, "there is no button, lever or door there");
                },
                (stage, envelope) -> require(answered(envelope), "no interaction answer")));

        examples.put(tool("block.interact"), onClient("presses whatever is at the target position as the player",
                false,
                (stage, caller, side) -> {
                    JsonObject pressed = call(tool("block.interact"),
                            args("x", stage.holeX(), "y", stage.holeY(), "z", stage.holeZ()), caller, side);
                    return orNotApplicable(pressed, "there is no button, lever or door there");
                },
                (stage, envelope) -> require(answered(envelope), "no interaction answer")));

        examples.put(tool("entity.use"), onServer("interacts with the player as an entity", false,
                (stage, caller, side) -> {
                    JsonObject used = call(tool("entity.use"),
                            args("body", stage.bodyId(), "entity", stage.playerId()), caller, side);
                    return orNotApplicable(used, "a player is not something to feed, tame, leash or trade with");
                },
                (stage, envelope) -> require(answered(envelope), "no entity-use answer")));

        examples.put(tool("entity.item.use"), onServer("uses the carried item on a block face", false,
                (stage, caller, side) -> {
                    if (stage.carriedItem() == null) {
                        throw new NotApplicable("the body carries nothing to use");
                    }
                    JsonObject used = call(tool("entity.item.use"),
                            args("body", stage.bodyId(), "x", stage.holeX(), "y", stage.holeY(),
                                    "z", stage.holeZ(), "face", "up"), caller, side);
                    return orNotApplicable(used, "a block has no instant use on its own");
                },
                (stage, envelope) -> require(answered(envelope), "no item-use answer")));

        examples.put(ToolId.of(LabModuleRegistration.MOD_ID, "summon_body"), onServer("brings a body into the world and returns its id", false,
                (stage, caller, side) -> call(ToolId.of(LabModuleRegistration.MOD_ID, "summon_body"),
                        args("dimension", stage.dimension(), "x", stage.feetX() + 2.0D,
                                "y", stage.feetY(), "z", stage.feetZ(), "kind", "marker"), caller, side),
                (stage, envelope) -> {
                    JsonObject summoned = result(envelope);
                    require(summoned.get("bodyId").getAsString().length() > 0, "no body id in " + summoned);
                    stage.fixtures.ownBody(TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow(),
                            summoned.get("bodyId").getAsString());
                }));

        examples.put(ToolId.of(LabModuleRegistration.MOD_ID, "release_body"), onServer("takes its own body out of the world again", false,
                (stage, caller, side) -> {
                    JsonObject summoned = call(ToolId.of(LabModuleRegistration.MOD_ID, "summon_body"),
                            args("dimension", stage.dimension(), "x", stage.feetX() + 2.0D,
                                    "y", stage.feetY(), "z", stage.feetZ(), "kind", "marker"), caller, side);
                    if (!okOf(summoned)) {
                        throw new AssertionError("the spare body could not be created: " + codeOf(summoned));
                    }
                    String spare = result(summoned).get("bodyId").getAsString();
                    stage.fixtures.ownBody(TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow(), spare);
                    return call(ToolId.of(LabModuleRegistration.MOD_ID, "release_body"),
                            args("bodyId", spare), caller, side);
                },
                (stage, envelope) -> require(answered(envelope), "no release answer")));
    }

    /**
     * A refusal that only means "this position has nothing to press" is a missing fixture, not a broken tool.
     *
     * <p>Written once because four examples share the shape: they are called with a real position and a real entity,
     * and the honest answer for a plain dirt block is "nothing here reacts to that".</p>
     */
    private static JsonObject orNotApplicable(JsonObject envelope, String what) {
        if (okOf(envelope)) {
            return envelope;
        }
        String code = codeOf(envelope);
        // Only "the action ran and nothing happened" is a reason to skip. A refusal is a failure: a case that turns
        // every FAILED into a skip stops being able to tell a scene that has nothing to act on from a tool that
        // cannot act, which is the whole thing this bench exists to distinguish.
        if ("NO_EFFECT".equals(code)) {
            throw new NotApplicable(what + ": " + detail(envelope));
        }
        return envelope;
    }

    private static void checkApproval(JsonObject reply) {
        require("PENDING_APPROVAL".equalsIgnoreCase(reply.get("status").getAsString())
                && !reply.get("approvalToken").getAsString().isBlank(), "missing approval request: " + reply);
    }

    private static ActorPosition bodyPosition(String id) throws Exception {
        return AcceptanceEnvironment.readServer(() -> EntityActors.resolve(id).orElseThrow().position());
    }

    /** A pathfinder on two adjacent clear columns, separate from the excavation and its stationary inventory. */
    private record WalkCourse(String bodyId, BlockSpot start, BlockSpot end) {
        JsonObject target() throws Exception {
            ActorPosition at = bodyPosition(bodyId);
            BlockSpot destination = Math.hypot(at.x() - start.x() - 0.5, at.z() - start.z() - 0.5) <= MoveOptions.DEFAULT.arriveRadius() ? end : start;
            // Exact world coordinates: the centre of the block the body should stand in. The tool used to declare its
            // coordinates as ints, which silently turned -1.5 into -1 and walked to a different block than the one the
            // caller measured against.
            return args("x", destination.x() + 0.5, "y", destination.y(), "z", destination.z() + 0.5, "mode", "walk");
        }
    }

    private static WalkCourse walkCourse(Stage stage, ToolCaller caller) throws Exception {
        if (stage.walk != null) {
            return stage.walk;
        }
        // A powered development bench can provide clear footing even above an excavated site.
        if (TianshuTools.isEnabled(tool("server.setblock"))) {
            int y = stage.feetY() + 3;
            int z = stage.feetZ();
            List<BlockSpot> floor = new ArrayList<>();
            for (int x = stage.feetX() - 1; x <= stage.feetX() + 1; x++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int height = -1; height <= 1; height++) {
                        if (!"minecraft:air".equals(bodyBlockAt(stage.bodyId(), x, y + height, z + dz, caller))) {
                            throw new NotApplicable("the walking platform needs clear space above the bench");
                        }
                    }
                    floor.add(new BlockSpot(x, y - 1, z + dz));
                }
            }
            for (BlockSpot support : floor) {
                place(stage, operatorCaller(stage), support, "minecraft:stone");
            }
            stage.walk = spawnWalker(stage, new BlockSpot(stage.feetX() - 1, y, z), new BlockSpot(stage.feetX() + 1, y, z));
            return stage.walk;
        }
        for (int dy : List.of(0, 1, -1, 2, -2)) {
            int y = stage.feetY() + dy;
            for (int zOffset : List.of(2, -2, 1, -1)) {
                int z = stage.feetZ() + zOffset;
                BlockSpot previous = null;
                for (int x = stage.feetX() - 2; x <= stage.feetX() + 2; x++) {
                    String floor = bodyBlockAt(stage.bodyId(), x, y - 1, z, caller);
                    if ("minecraft:air".equals(floor) || "minecraft:water".equals(floor) || "minecraft:lava".equals(floor)
                            || !"minecraft:air".equals(bodyBlockAt(stage.bodyId(), x, y, z, caller))
                            || !"minecraft:air".equals(bodyBlockAt(stage.bodyId(), x, y + 1, z, caller))) {
                        previous = null;
                        continue;
                    }
                    BlockSpot here = new BlockSpot(x, y, z);
                    if (previous != null) {
                        stage.walk = spawnWalker(stage, here, previous);
                        return stage.walk;
                    }
                    previous = here;
                }
            }
        }
        throw new NotApplicable("no adjacent clear columns for a walking carrier near this bench");
    }

    private static JsonObject harvestOak(Stage stage, ToolCaller caller, ToolSide side) throws Exception {
        // Beside the other fixtures and on the bench's own floor: a plot two blocks higher would need a two-block
        // climb, which no walking carrier can make, and that failure would surface later as "the block is out of
        // reach" instead of where it belongs. Every coordinate we modify must start empty.
        int x = stage.feetX(), y = stage.feetY(), z = stage.feetZ() + 4;
        String log = "minecraft:oak_log", sapling = "minecraft:oak_sapling", air = "minecraft:air";
        ToolCaller operator = operatorCaller(stage);
        for (int dx = -2; dx <= 1; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (!air.equals(bodyBlockAt(stage.bodyId(), x + dx, y + dy, z + dz, caller))) {
                        throw new NotApplicable("the oak plot needs clear space above the bench");
                    }
                }
            }
        }
        for (int dx = -2; dx <= 0; dx++) {
            place(stage, operator, new BlockSpot(x + dx, y - 1, z), "minecraft:dirt");
        }
        var walker = stage.fixtures.spawn(TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow(), "custom",
                new ActorPosition(stage.dimension(), x - 1.5, y, z + 0.5));
        String body = walker.id();
        settle();
        // Include the whole search sphere at the eventual approach, plus the walking arrival tolerance.
        var existing = call(tool("entity.scan"), args("body", body, "blocks", log, "radius", 5, "limit", 1), caller, side);
        fixtureAccepted(existing, "checking the oak plot");
        if (!result(existing).getAsJsonArray("blocks").isEmpty()) {
            throw new NotApplicable("the oak plot must be isolated from existing oak logs");
        }
        // The bench stocks the sapling through the body's normal mining and pickup rules.
        BlockSpot root = new BlockSpot(x, y, z);
        place(stage, operator, root, sapling, Set.of(sapling, air));
        fixtureAccepted(callSlow(tool("entity.mine"), args("body", body, "x", x, "y", y, "z", z), caller, side),
                "stocking an oak sapling");
        fixtureAccepted(call(tool("entity.pickup"), args("body", body, "radius", 4), caller, side), "collecting the sapling");
        require(holds(Stage.bodyInventory(body, caller), sapling), "the walker needs one sapling");
        place(stage, operator, root, log, Set.of(log, sapling, air));
        place(stage, operator, new BlockSpot(x, y + 1, z), log, Set.of(log, air));
        for (int[] offset : List.of(new int[]{0, 0}, new int[]{1, 0}, new int[]{-1, 0},
                new int[]{0, 1}, new int[]{0, -1})) {
            place(stage, operator, new BlockSpot(x + offset[0], y + 2, z + offset[1]), "minecraft:oak_leaves",
                    Set.of("minecraft:oak_leaves", air));
        }
        int before = bodyCount(body, log);
        var receipt = callSlow(ToolId.of(LabWorkflow.REPLANT_OAK.namespace(), LabWorkflow.REPLANT_OAK.name()),
                args("body", body, "approachX", x - 0.5, "feetY", y, "approachZ", z + 0.5, "soilY", y - 1),
                caller, side);
        if (okOf(receipt)) {
            require(bodyCount(body, log) == before + 2, "expected two harvested logs in the walker inventory");
            require(sapling.equals(bodyBlockAt(body, x, y, z, caller)), "the original trunk has no sapling");
        }
        return receipt;
    }

    private static WalkCourse spawnWalker(Stage stage, BlockSpot start, BlockSpot end) throws Exception {
        EntityActor walker = stage.fixtures.spawn(TianshuRuntimePorts.find(EntitySpawnPort.class).orElseThrow(),
                "custom", new ActorPosition(stage.dimension(), start.x() + 0.5, start.y(), start.z() + 0.5));
        settle();
        return new WalkCourse(walker.id(), start, end);
    }

    private static JsonObject step(String kind, JsonObject target) {
        JsonObject step = target.deepCopy();
        step.addProperty("kind", kind);
        return step;
    }

    /**
     * Calls a tool that ships switched off, turning it on for this one call and putting it back afterwards.
     *
     * <p>Some tools are off by default because a person has to decide to allow them  - {@code command.run} is the
     * approval-gated one. "A module can call it" therefore means "once its operator turns it on it answers", which is
     * what this does without leaving the session altered.</p>
     */
    private static JsonObject callEnabled(ToolId tool, JsonObject args, ToolCaller caller, ToolSide side)
            throws Exception {
        boolean wasEnabled = TianshuTools.isEnabled(tool);
        try {
            if (!wasEnabled) {
                TianshuTools.setEnabled(tool, true);
            }
            return call(tool, args, caller, side);
        } finally {
            if (!wasEnabled) {
                TianshuTools.clearEnabledOverride(tool);
            }
        }
    }

    /**
     * Runs the examples over the offered catalogue and answers one outcome.
     *
     * <p>Three tallies, kept apart on purpose: a tool that ran and did its job, a tool that could not run here (with
     * the reason), and a tool nobody wrote an example for. Collapsing the last two would turn coverage into a feeling.
     * </p>
     */
    static AcceptanceCase everyToolDoesItsJob() {
        final String id = "ACC-USE-1";
        final String title = "offered tools meet their individual example assertions";
        return AcceptanceCase.of(id, title, () -> {
            try (Fixtures fixtures = new Fixtures()) {
                Stage stage;
                try {
                    stage = Stage.prepare(fixtures);
                } catch (NotApplicable absent) {
                    return AcceptanceOutcome.skip(id, title, absent.getMessage());
                }
                if (stage == null) {
                    return AcceptanceOutcome.skip(id, title, "requires a local server and player in a development world");
                }
                return runExamples(id, title, stage);
            }
        });
    }

    private static AcceptanceOutcome runExamples(String id, String title, Stage stage) throws Exception {
        ToolCaller caller = ToolCaller.agent(LabModuleRegistration.MOD_ID, true, ToolAutonomy.FULL);
        Map<ToolId, Exercise> examples = examples();
        Set<ToolId> offered = new TreeSet<>();
        for (ToolSpec spec : AcceptanceEnvironment.onSide(ToolSide.CLIENT,
                () -> TianshuTools.catalog(caller, ToolSide.CLIENT))) {
            offered.add(spec.id());
        }
        Set<String> missing = new TreeSet<>();
        Map<ToolId, String> notOurs = notPartOfTheSurface();
        List<String> excluded = new ArrayList<>();
        for (ToolId offeredTool : offered) {
            if (examples.containsKey(offeredTool)) {
                continue;
            }
            String reason = notOurs.get(offeredTool);
            if (reason != null) {
                excluded.add(offeredTool + " (" + reason + ")");
            } else {
                missing.add(offeredTool.toString());
            }
        }
        List<String> failed = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        int exercised = 0;
        // In the table's own order, not the catalogue's: the examples build on each other (break a block,
        // collect the drop, put it back), and an alphabetical sweep would test them out of their world.
        for (Map.Entry<ToolId, Exercise> entry : examples.entrySet()) {
            String tool = entry.getKey().toString();
            Exercise exercise = entry.getValue();
            if (!offered.contains(entry.getKey())) {
                skipped.add(tool + " (not offered in this session)");
                continue;
            }
            try {
                JsonObject envelope = exercise.call().apply(stage, caller, exercise.side());
                if (envelope == null) {
                    // A tool that answers nothing at all is its own finding: without this branch the null travels into
                    // detail(...) and surfaces as a bare NullPointerException with no message, which says nothing about
                    // which tool stayed silent or what it was asked.
                    failed.add(tool + " -> answered nothing [scene " + stage.describe() + "]");
                    continue;
                }
                if (!okOf(envelope)) {
                    String code = codeOf(envelope);
                    if (exercise.needsOperator()
                            && ("NO_PERMISSION".equals(code) || "DISABLED".equals(code))) {
                        skipped.add(tool + " (" + code + ": " + detail(envelope) + ")");
                        continue;
                    }
                    failed.add(tool + " -> " + code + " " + detail(envelope));
                    continue;
                }
                exercise.check().accept(stage, envelope);
                exercised++;
            } catch (NotApplicable notHere) {
                skipped.add(tool + " (" + notHere.getMessage() + ")");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            } catch (Exception | AssertionError wrong) {
                // An exception with a null message is common enough (NullPointerException) that printing getMessage()
                // alone loses the one fact worth having: what was thrown.
                failed.add(tool + " -> " + (wrong.getMessage() == null ? wrong.toString() : wrong.getMessage())
                        + " [scene " + stage.describe() + "]");
            }
        }
        if (!failed.isEmpty()) {
            return AcceptanceOutcome.fail(id, title,
                    failed.size() + " tool(s) did not do their job: " + failed
                            + "; exercised=" + exercised + " skipped=" + skipped.size()
                            + " noExample=" + missing.size() + " notPartOfTheSurface=" + excluded.size());
        }
        String tail = (skipped.isEmpty() ? "" : "; skipped here: " + skipped)
                + (excluded.isEmpty() ? "" : "; not part of this surface: " + excluded);
        if (!missing.isEmpty()) {
            return AcceptanceOutcome.fail(id, title,
                    exercised + " examples passed"
                            + tail + "; still without an example: " + missing);
        }
        if (exercised == 0) {
            return AcceptanceOutcome.skip(id, title, "no applicable examples" + tail);
        }
        return AcceptanceOutcome.pass(id, title, exercised + " tool example(s) passed their assertions (command requests check approval only)"
                + tail);
    }

    private static JsonObject call(ToolId tool, JsonObject args, ToolCaller caller, ToolSide side) throws Exception {
        return call(tool, args, caller, side, CALL_TIMEOUT_SECONDS);
    }

    /**
     * The same call, with the budget a break needs rather than the budget a query needs.
     *
     * <p>Breaking is timed work, and the world is allowed to make it slow: a block that needs a tool the body does not
     * have, or a body that is airborne (vanilla divides progress by five), turns a two-second break into half a
     * minute. That is the mine working, not the mine hanging, so it gets its own budget instead of a timeout that
     * would misreport it.</p>
     */
    private static JsonObject callSlow(ToolId tool, JsonObject args, ToolCaller caller, ToolSide side)
            throws Exception {
        return call(tool, args, caller, side, SLOW_CALL_TIMEOUT_SECONDS);
    }

    private static JsonObject call(ToolId tool, JsonObject args, ToolCaller caller, ToolSide side, long timeout)
            throws Exception {
        CompletableFuture<JsonObject> action;
        try {
            action = AcceptanceEnvironment.onSide(side, () -> TianshuTools.callJson(tool, args, caller, side));
        } catch (java.util.concurrent.TimeoutException dispatchTimeout) {
            throw new IllegalStateException("could not dispatch " + tool + " to the " + side + " thread", dispatchTimeout);
        }
        if (action == null) {
            throw new IllegalStateException("tool dispatcher returned no future for " + tool);
        }
        try {
            return action.get(timeout, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException hung) {
            throw new IllegalStateException("nothing came back from " + tool + " on the " + side + " side within "
                    + timeout + "s", hung);
        }
    }

    /**
     * Waits for a fixture future, and names what it was waiting for when the wait runs out.
     *
     * <p>A bare {@link java.util.concurrent.TimeoutException} in a report says nothing about which step hung; the
     * bench is the only thing that knows, so it says so here instead of making the reader guess from the log.</p>
     */
    private static <T> T await(java.util.concurrent.CompletableFuture<T> future, String what) throws Exception {
        try {
            return future.get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException hung) {
            throw new IllegalStateException("nothing came back from " + what + " within "
                    + CALL_TIMEOUT_SECONDS + "s", hung);
        }
    }

    /**
     * Lets the world catch up with an action before the bench reads it back.
     *
     * <p>A body's break completes on the server tick that removes the block, and the read the bench makes next is a
     * separate call  -  two ticks of slack is the difference between measuring the world and measuring the gap between
     * two messages. Nothing here asserts: it only stops the bench from racing itself.</p>
     */
    private static void settle() {
        try {
            Thread.sleep(120L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static ToolId tool(String name) {
        return ToolId.of("minecraft", name);
    }

    /** One argument object; values are strings, integers or booleans by their Java type. */
    private static JsonObject args(Object... pairs) {
        JsonObject args = new JsonObject();
        for (int index = 0; index < pairs.length; index += 2) {
            String name = String.valueOf(pairs[index]);
            Object value = pairs[index + 1];
            if (value instanceof Integer number) {
                args.addProperty(name, number);
            } else if (value instanceof Double number) {
                args.addProperty(name, number);
            } else if (value instanceof Boolean flag) {
                args.addProperty(name, flag);
            } else {
                args.addProperty(name, String.valueOf(value));
            }
        }
        return args;
    }

    private static String blockAt(int x, int y, int z, ToolCaller reader) throws Exception {
        JsonObject envelope = call(tool("block.inspect"), args("x", x, "y", y, "z", z), reader, ToolSide.CLIENT);
        return okOf(envelope) ? blockIdOf(envelope) : "";
    }

    /**
     * What is at a position according to the authoritative side, through the body that will act there.
     *
     * <p>The scene must be read from the same world the actions change. The player-side {@code block.inspect} reads
     * the client's copy, and a fixture that picks its target from one copy while asserting against the other ends up
     * failing on its own split rather than on the tool it names.</p>
     */
    private static String bodyBlockAt(String bodyId, int x, int y, int z, ToolCaller caller) throws Exception {

        JsonObject envelope = call(tool("entity.block.inspect"),
                args("body", bodyId, "x", x, "y", y, "z", z), caller, ToolSide.SERVER);
        if (okOf(envelope)) {
            return blockIdOf(envelope);
        }
        throw new AssertionError("entity.block.inspect at " + x + "," + y + "," + z + " answered "
                + codeOf(envelope) + " " + detail(envelope));
    }

    /**
     * Reads a block while looking for one, where "there is nothing here" and "the tool cannot see here" mean the same.
     *
     * <p>Scene discovery probes outside the world and outside its own reach; a probe that answers "not loaded" is not
     * a broken tool, it is a position the scene should stop considering. Anything else still fails loudly, so a reader
     * that starts refusing for a new reason cannot hide behind this.</p>
     */
    private static String bodyBlockAtOrNothing(String bodyId, int x, int y, int z, ToolCaller caller) throws Exception {
        JsonObject envelope = call(tool("entity.block.inspect"),
                args("body", bodyId, "x", x, "y", y, "z", z), caller, ToolSide.SERVER);
        if (okOf(envelope)) {
            return blockIdOf(envelope);
        }
        String detail = detail(envelope);
        boolean nothingThere = detail.contains("not loaded") || detail.contains("out of reach")
                || detail.contains("outside") || detail.contains("unloaded");
        if (nothingThere) {
            return "";
        }
        throw new AssertionError("entity.block.inspect at " + x + "," + y + "," + z + " answered "
                + codeOf(envelope) + " " + detail);
    }
    private static boolean stacked(Solid candidate, Solid hole) {
        return hole != null && candidate.x() == hole.x() && candidate.z() == hole.z();
    }

    /** True when {@code candidate} is the block {@code hole} rests on, which is what a placement is aimed at. */
    private static boolean under(Solid candidate, Solid hole) {
        return hole != null && candidate.x() == hole.x() && candidate.y() == hole.y() - 1
                && candidate.z() == hole.z();
    }

    /**
     * The solid blocks around the body, nearest first, as far as a body can reach.
     *
     * <p>Read through the body rather than assumed: a bench that guesses "there is ground under the player" turns an
     * unusual spot in the world into a failure of the platform instead of a fact about the spot.</p>
     */
    private static List<Solid> solidNeighbours(String bodyId, ToolCaller caller, int x, int y, int z)
            throws Exception {
        List<Solid> solids = new ArrayList<>();
        for (int[] candidate : CANDIDATES) {
            int bx = x + candidate[0];
            int by = y + candidate[1];
            int bz = z + candidate[2];
            String id = bodyBlockAtOrNothing(bodyId, bx, by, bz, caller);
            if (!id.isEmpty() && !"minecraft:air".equals(id) && !"minecraft:water".equals(id)
                    && !"minecraft:lava".equals(id)) {
                solids.add(new Solid(bx, by, bz, id));
            }
        }
        return solids;
    }

    /** One block that is there, with the id that was read for it. */
    record Solid(int x, int y, int z, String id) {
    }

    /**
     * Offsets searched around a player, nearest and deepest first.
     *
     * <p>Deliberately starts below the feet: a body that digs where the player stands leaves a hole the next run
     * trips over, and a bench that changes the world into something it can no longer measure is measuring itself.
     * The lower ring is also what a body reaches without a step, so the scene does not move the player.</p>
     */
    private static final int[][] CANDIDATES = {
            {0, -1, 0}, {1, -1, 0}, {0, -1, 1}, {-1, -1, 0}, {0, -1, -1},
            {1, -1, 1}, {-1, -1, 1}, {1, -1, -1}, {-1, -1, -1},
            {0, -2, 0}, {1, -2, 0}, {0, -2, 1}, {-1, -2, 0}, {0, -2, -1},
            {1, -2, 1}, {-1, -2, 1}, {1, -2, -1}, {-1, -2, -1},
            {2, -1, 0}, {0, -1, 2}, {-2, -1, 0}, {0, -1, -2},
            {2, -2, 0}, {0, -2, 2}, {-2, -2, 0}, {0, -2, -2},
            {0, -3, 0}, {1, -3, 0}, {0, -3, 1}, {-1, -3, 0}, {0, -3, -1},
            {2, -3, 0}, {0, -3, 2}, {-2, -3, 0}, {0, -3, -2},
            {3, -1, 0}, {0, -1, 3}, {-3, -1, 0}, {0, -1, -3},
            {0, -4, 0}, {1, -4, 0}, {0, -4, 1}, {-1, -4, 0}, {0, -4, -1},
            // Up as well as down: a body that has been digging stands in a pit, and the soil is on its rim.
            {0, 0, 1}, {1, 0, 0}, {0, 0, -1}, {-1, 0, 0}, {1, 0, 1}, {-1, 0, 1}, {1, 0, -1}, {-1, 0, -1},
            {0, 1, 0}, {1, 1, 0}, {0, 1, 1}, {-1, 1, 0}, {0, 1, -1}, {2, 1, 0}, {0, 1, 2}, {-2, 1, 0}, {0, 1, -2}};

    /**
     * The nearest solid block around a point, or {@code null} when the spot has nothing within a body's reach.
     *
     * <p>Shared with the cases that need "a block that exists"  - the old version assumed the block under the player
     * was solid, which stopped being true the first time a body dug there.</p>
     */
    static int[] solidNear(ToolCaller reader, int x, int y, int z) throws Exception {
        for (int[] offset : CANDIDATES) {
            int bx = x + offset[0];
            int by = y + offset[1];
            int bz = z + offset[2];
            String id = blockAt(bx, by, bz, reader);
            if (!id.isEmpty() && !"minecraft:air".equals(id)) {
                return new int[]{bx, by, bz};
            }
        }
        return null;
    }

    private static JsonObject result(JsonObject envelope) {
        JsonElement result = envelope.get("result");
        if (result == null || !result.isJsonObject()) {
            throw new AssertionError("no result object in " + shortEnvelope(envelope));
        }
        return result.getAsJsonObject();
    }

    /**
     * Where a placement answered that it put its first block.
     *
     * <p>Read from the answer rather than assumed: a placement lands on the face it was aimed at, and a tool that
     * names one position while the world shows another is a disagreement a caller has to be able to see.</p>
     */
    private static int[] firstPlaced(JsonObject envelope) {
        JsonObject view = result(envelope);
        if (!view.has("placed") || !view.get("placed").isJsonArray()) {
            throw new AssertionError("no placed list in " + shortEnvelope(envelope));
        }
        for (JsonElement entry : view.getAsJsonArray("placed")) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject placed = entry.getAsJsonObject();
            if (placed.has("x") && placed.has("y") && placed.has("z")) {
                return new int[]{placed.get("x").getAsInt(), placed.get("y").getAsInt(),
                        placed.get("z").getAsInt()};
            }
        }
        throw new AssertionError("nothing was placed: " + shortEnvelope(envelope));
    }

    /** Whether the answer carried anything at all  - an object with fields, or a list with rows. */
    private static boolean answered(JsonObject envelope) {
        JsonElement result = envelope.get("result");
        if (result == null || result.isJsonNull()) {
            return false;
        }
        if (result.isJsonObject()) {
            return result.getAsJsonObject().size() > 0;
        }
        if (result.isJsonArray()) {
            return result.getAsJsonArray().size() > 0;
        }
        return result.isJsonPrimitive();
    }

    private static String blockIdOf(JsonObject envelope) {
        JsonObject result = result(envelope);
        JsonElement id = result.get("blockId");
        return id == null || !id.isJsonPrimitive() ? "" : id.getAsString();
    }

    /** The {@code outcome} a body action reports, lower-cased, or an empty string when it carries none. */
    private static String outcome(JsonObject envelope) {
        JsonElement result = envelope.get("result");
        if (result != null && result.isJsonObject()) {
            JsonElement outcome = result.getAsJsonObject().get("outcome");
            if (outcome != null && outcome.isJsonPrimitive()) {
                return outcome.getAsString().toUpperCase(java.util.Locale.ROOT);
            }
        }
        return "";
    }

    private static boolean okOf(JsonObject envelope) {
        JsonElement ok = envelope == null ? null : envelope.get("ok");
        return ok != null && ok.isJsonPrimitive() && ok.getAsBoolean();
    }

    private static String codeOf(JsonObject envelope) {
        JsonElement code = envelope == null ? null : envelope.get("code");
        return code == null || !code.isJsonPrimitive() ? "" : code.getAsString();
    }

    private static String detail(JsonObject envelope) {
        if (envelope == null) {
            return "<no answer>";
        }
        JsonElement message = envelope.get("message");
        if (message == null || !message.isJsonPrimitive()) {
            message = envelope.get("detail");
        }
        return message == null || !message.isJsonPrimitive() ? "" : message.getAsString();
    }

    private static String shortEnvelope(JsonObject envelope) {
        String text = String.valueOf(envelope);
        return text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
