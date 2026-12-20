package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.GazeRequest;
import com.rheinmetal.tianshu.api.entity.GazeResult;
import com.rheinmetal.tianshu.api.entity.GazeTargetKind;
import com.rheinmetal.tianshu.api.entity.ScanCoverageStatus;
import com.rheinmetal.tianshu.api.entity.ScanRequest;
import com.rheinmetal.tianshu.api.entity.ScanResult;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

public final class BodyQueryGameTests {

    private static final String MODULE_ID = "tianshu_ferry";

    public void gazeReturnsTheFirstPickableEntity(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        var zombie = helper.spawn(EntityType.ZOMBIE, 1, 3, 4);

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(8.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for gaze"))))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit(), Component.literal(String.valueOf("the zombie should intersect the body view ray")));
                        helper.assertTrue(gaze.capturedAtMillis() > 0L, Component.literal(String.valueOf("gaze results should record when the view ray was sampled")));
                        helper.assertTrue(gaze.target().kind() == GazeTargetKind.ENTITY, Component.literal(String.valueOf("expected an entity target, got " + gaze.target())));
                        helper.assertTrue(gaze.target().targetId().equals(zombie.getStringUUID()), Component.literal(String.valueOf("expected the zombie UUID, got " + gaze.target())));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void gazePicksAnEntityContainingTheEye(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        var zombie = helper.spawn(EntityType.ZOMBIE, 1, 3, 1);
        Vec3 eye = body.registry().state(body.id()).orElseThrow().entity().getEyePosition();
        zombie.setPos(eye.x, eye.y - 0.5D, eye.z);
        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(8.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal("waiting for gaze")))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit() && gaze.target().kind() == GazeTargetKind.ENTITY
                                        && zombie.getStringUUID().equals(gaze.target().targetId()),
                                Component.literal("expected the zombie containing the eye, got " + gaze.target()));
                        helper.assertValueEqual(gaze.target().distance(), 0.0D,
                                Component.literal("distance from inside the target"));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void gazeLetsABlockOccludeAnEntityBehindIt(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        helper.spawn(EntityType.ZOMBIE, 1, 3, 8);
        helper.setBlock(new BlockPos(1, 4, 5), Blocks.STONE);

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(12.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for gaze"))))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit(), Component.literal(String.valueOf("the stone block should be visible")));
                        helper.assertTrue(gaze.target().kind() == GazeTargetKind.BLOCK, Component.literal(String.valueOf("the block must occlude the zombie, got " + gaze.target())));
                        helper.assertTrue(gaze.target().targetId().equals("minecraft:stone"), Component.literal(String.valueOf("expected minecraft:stone, got " + gaze.target())));
                        var block = gaze.target().blockCoordinates();
                        BlockPos expected = helper.absolutePos(new BlockPos(1, 4, 5));
                        helper.assertTrue(block != null && block.x() == expected.getX()
                                        && block.y() == expected.getY() && block.z() == expected.getZ(), Component.literal(String.valueOf("block hits should provide exact block coordinates")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void gazeReportsAMissInsideLoadedSpace(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(2.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for gaze"))))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(!gaze.hit(), Component.literal(String.valueOf("an empty loaded ray should be a miss")));
                        helper.assertTrue(gaze.capturedAtMillis() > 0L, Component.literal(String.valueOf("miss results should still record when the view ray was sampled")));
                        helper.assertTrue(gaze.target() == null, Component.literal(String.valueOf("a miss must not carry a target")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void scanPagesAreNearestFirstAndReadTheCapturedSnapshot(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        BlockPos nearest = helper.absolutePos(new BlockPos(1, 4, 3));
        BlockPos second = helper.absolutePos(new BlockPos(1, 4, 4));
        BlockPos farthest = helper.absolutePos(new BlockPos(1, 4, 6));
        helper.getLevel().setBlockAndUpdate(nearest, Blocks.DIAMOND_BLOCK.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(second, Blocks.DIAMOND_BLOCK.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(farthest, Blocks.DIAMOND_BLOCK.defaultBlockState());

        ScanRequest firstRequest = new ScanRequest(8, 1, 4096, "minecraft:diamond_block", "");
        CompletableFuture<ScanResult> first = body.query().scan(body.actor(), firstRequest);
        AtomicReference<CompletableFuture<ScanResult>> nextPage = new AtomicReference<>();
        AtomicReference<CompletableFuture<ScanResult>> freshScan = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(first.isDone(), Component.literal(String.valueOf("waiting for the first scan page"))))
                .thenExecute(() -> {
                    try {
                        ScanResult page = first.join();
                        helper.assertTrue(page.blocks().size() == 1, Component.literal(String.valueOf("the requested page size should be respected")));
                        helper.assertTrue(page.blocks().getFirst().x() == nearest.getX(), Component.literal(String.valueOf("nearest block X")));
                        helper.assertTrue(page.blocks().getFirst().y() == nearest.getY(), Component.literal(String.valueOf("nearest block Y")));
                        helper.assertTrue(page.blocks().getFirst().z() == nearest.getZ(), Component.literal(String.valueOf("nearest block Z")));
                        helper.assertTrue(!page.nextPageToken().isBlank(), Component.literal(String.valueOf("remaining hits should produce a page token")));
                        helper.assertTrue(page.blockCoverage().status() == ScanCoverageStatus.COMPLETE, Component.literal(String.valueOf("a fully inspected scan should report complete coverage")));
                        helper.assertTrue(page.entityCoverage().status() == ScanCoverageStatus.NOT_REQUESTED, Component.literal(String.valueOf("an unrequested result kind should be marked not requested")));

                        helper.getLevel().setBlockAndUpdate(nearest, Blocks.AIR.defaultBlockState());
                        helper.getLevel().setBlockAndUpdate(second, Blocks.AIR.defaultBlockState());
                        helper.getLevel().setBlockAndUpdate(farthest, Blocks.AIR.defaultBlockState());
                        nextPage.set(body.query().scan(body.actor(), new ScanRequest(8, 1, 4096,
                                "minecraft:diamond_block", "", page.nextPageToken())));
                        freshScan.set(body.query().scan(body.actor(), firstRequest));
                    } catch (RuntimeException | Error failure) {
                        body.release();
                        throw failure;
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(nextPage.get().isDone() && freshScan.get().isDone(), Component.literal(String.valueOf("waiting for the next page and the fresh scan"))))
                .thenExecute(() -> {
                    try {
                        ScanResult next = nextPage.get().join();
                        helper.assertTrue(!next.blocks().isEmpty(), Component.literal(String.valueOf("the captured page should survive world changes")));
                        helper.assertTrue(next.blocks().getFirst().x() == second.getX(), Component.literal(String.valueOf("second-page block X")));
                        helper.assertTrue(next.blocks().getFirst().y() == second.getY(), Component.literal(String.valueOf("second-page block Y")));
                        helper.assertTrue(next.blocks().getFirst().z() == second.getZ(), Component.literal(String.valueOf("second-page block Z")));
                        ScanResult fresh = freshScan.get().join();
                        helper.assertTrue(fresh.blockCoverage().status() == ScanCoverageStatus.COMPLETE
                                        && fresh.blocks().isEmpty(), Component.literal(String.valueOf("a new scan must see the removed blocks even while the old snapshot is paged")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void scanIncludesDiagonalBlocksInsideTheEuclideanRadius(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        BlockPos diagonal = helper.absolutePos(new BlockPos(2, 3, 2));
        helper.getLevel().setBlockAndUpdate(diagonal, Blocks.DIAMOND_BLOCK.defaultBlockState());

        ScanRequest request = new ScanRequest(2, 8, 4096, "minecraft:diamond_block", "");
        CompletableFuture<ScanResult> result = body.query().scan(body.actor(), request);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for diagonal block scan"))))
                .thenExecute(() -> {
                    try {
                        ScanResult scan = result.join();
                        helper.assertTrue(scan.blocks().size() == 1, Component.literal(String.valueOf("the diagonal block should be inside the Euclidean scan radius")));
                        helper.assertTrue(scan.blocks().getFirst().x() == diagonal.getX(), Component.literal(String.valueOf("diagonal block X")));
                        helper.assertTrue(scan.blocks().getFirst().y() == diagonal.getY(), Component.literal(String.valueOf("diagonal block Y")));
                        helper.assertTrue(scan.blocks().getFirst().z() == diagonal.getZ(), Component.literal(String.valueOf("diagonal block Z")));
                        helper.assertTrue(scan.blockCoverage().status() == ScanCoverageStatus.COMPLETE, Component.literal(String.valueOf("a fully inspected diagonal scan should report complete coverage")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void blockScanBudgetBoundsPositionsAndReportsPartialCoverage(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(2, 8, 1, "minecraft:diamond_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for bounded block scan"))))
                .thenExecute(() -> {
                    try {
                        var coverage = result.join().blockCoverage();
                        helper.assertTrue(coverage.candidatesExamined() == 1, Component.literal(String.valueOf("only one in-radius block position may be examined")));
                        helper.assertTrue(coverage.candidateBudgetReached(), Component.literal(String.valueOf("the block candidate budget should stop the scan")));
                        helper.assertTrue(coverage.status() == ScanCoverageStatus.PARTIAL, Component.literal(String.valueOf("a budget-limited block scan should report partial coverage")));
                        helper.assertTrue(!coverage.mayOmitCloserResults() || coverage.unloadedAreaSkipped(), Component.literal(String.valueOf("nearest-first block budget exhaustion alone must not claim closer results were omitted")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void partialBlockScanSpendsItsBudgetNearTheBodyFirst(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        BlockPos nearest = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos farther = helper.absolutePos(new BlockPos(-1, 2, 1));
        helper.getLevel().setBlockAndUpdate(nearest, Blocks.DIAMOND_BLOCK.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(farther, Blocks.DIAMOND_BLOCK.defaultBlockState());

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(2, 8, 27, "minecraft:diamond_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for nearest-first block scan"))))
                .thenExecute(() -> {
                    try {
                        ScanResult scan = result.join();
                        helper.assertTrue(scan.blockCoverage().status() == ScanCoverageStatus.PARTIAL, Component.literal(String.valueOf("the bounded scan should disclose incomplete coverage")));
                        helper.assertTrue(!scan.blocks().isEmpty(), Component.literal(String.valueOf("the nearest matching block should be found")));
                        var hit = scan.blocks().getFirst();
                        helper.assertTrue(hit.x() == nearest.getX() && hit.y() == nearest.getY()
                                        && hit.z() == nearest.getZ(), Component.literal(String.valueOf("a partial scan should spend its budget around the body before farther positions")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void entityScanBudgetBoundsCandidatesAndReportsPartialCoverage(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        helper.spawn(EntityType.COW, 3, 2, 1);
        helper.spawn(EntityType.COW, 4, 2, 1);
        helper.spawn(EntityType.CREEPER, 5, 2, 1);
        helper.spawn(EntityType.CREEPER, 6, 2, 1);

        ScanRequest request = new ScanRequest(8, 8, 1, "", "minecraft:creeper");
        CompletableFuture<ScanResult> result = body.query().scan(body.actor(), request);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for entity scan"))))
                .thenExecute(() -> {
                    try {
                        var coverage = result.join().entityCoverage();
                        helper.assertTrue(coverage.candidatesExamined() == 1, Component.literal(String.valueOf("only one matching in-range entity candidate may be collected")));
                        helper.assertTrue(coverage.candidateBudgetReached(), Component.literal(String.valueOf("the matching-entity budget should stop the scan")));
                        helper.assertTrue(coverage.status() == ScanCoverageStatus.PARTIAL, Component.literal(String.valueOf("a budget-limited scan should report partial coverage")));
                        helper.assertTrue(coverage.mayOmitCloserResults(), Component.literal(String.valueOf("entity budget exhaustion can omit a closer matching entity")));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    public void invalidScanFilterIsRejected(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(8, 8, 4096, "minecraft:tianshu_missing_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), Component.literal(String.valueOf("waiting for filter validation"))))
                .thenExecute(() -> {
                    try {
                        result.join();
                        helper.fail(Component.literal(String.valueOf("an unknown block id must not look like a complete empty scan")));
                    } catch (CompletionException failure) {
                        Throwable cause = failure.getCause();
                        helper.assertTrue(cause instanceof ToolException toolFailure
                                        && toolFailure.code() == ToolError.INVALID_ARGS, Component.literal(String.valueOf("expected INVALID_ARGS for an unknown filter, got " + cause)));
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    private static TestBody bodyAt(GameTestHelper helper, BlockPos position) {
        var level = helper.getLevel();
        BodyRegistry bodies = BodyRuntime.require();
        Vec3 spawn = Vec3.atCenterOf(helper.absolutePos(position));
        ActorPosition location = new ActorPosition(level.dimension().location().toString(), spawn.x, spawn.y, spawn.z);
        var created = bodies.spawn(MODULE_ID, "custom", location).join();
        var entity = bodies.state(created.id()).orElseThrow().entity();
        if (entity == null) {
            bodies.release(MODULE_ID, created.id()).join();
            throw new IllegalStateException("the spawned body has no live carrier");
        }
        entity.setYRot(0.0F);
        entity.setXRot(0.0F);
        ActorRef actor = ActorRef.body(created.id(), ToolCaller.mod(MODULE_ID));
        return new TestBody(bodies, created.id(), actor, new BodyQuerySource(level.getServer(), bodies));
    }

    private record TestBody(BodyRegistry registry, String id, ActorRef actor, BodyQuerySource query) {
        private void release() {
            registry.release(MODULE_ID, id).join();
        }
    }
}
