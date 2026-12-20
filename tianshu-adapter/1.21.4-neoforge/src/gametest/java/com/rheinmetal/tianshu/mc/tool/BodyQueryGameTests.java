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
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

@GameTestHolder("tianshu_ferry")
@PrefixGameTestTemplate(false)
public final class BodyQueryGameTests {

    private static final String MODULE_ID = "tianshu_ferry";

    @GameTest(template = "movement", timeoutTicks = 200)
    public void gazeReturnsTheFirstPickableEntity(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        var zombie = helper.spawn(EntityType.ZOMBIE, 1, 3, 4);

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(8.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for gaze"))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit(), "the zombie should intersect the body view ray");
                        helper.assertTrue(gaze.capturedAtMillis() > 0L,
                                "gaze results should record when the view ray was sampled");
                        helper.assertTrue(gaze.target().kind() == GazeTargetKind.ENTITY,
                                "expected an entity target, got " + gaze.target());
                        helper.assertTrue(gaze.target().targetId().equals(zombie.getStringUUID()),
                                "expected the zombie UUID, got " + gaze.target());
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "movement", timeoutTicks = 200)
    public void gazePicksAnEntityContainingTheEye(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        var zombie = helper.spawn(EntityType.ZOMBIE, 1, 3, 1);
        Vec3 eye = body.registry().state(body.id()).orElseThrow().entity().getEyePosition();
        zombie.setPos(eye.x, eye.y - 0.5D, eye.z);
        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(8.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for gaze"))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit() && gaze.target().kind() == GazeTargetKind.ENTITY
                                        && zombie.getStringUUID().equals(gaze.target().targetId()),
                                "expected the zombie containing the eye, got " + gaze.target());
                        helper.assertTrue(gaze.target().distance() == 0.0D, "distance from inside the target");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "movement", timeoutTicks = 200)
    public void gazeLetsABlockOccludeAnEntityBehindIt(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        helper.spawn(EntityType.ZOMBIE, 1, 3, 8);
        helper.setBlock(new BlockPos(1, 4, 5), Blocks.STONE);

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(12.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for gaze"))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(gaze.hit(), "the stone block should be visible");
                        helper.assertTrue(gaze.target().kind() == GazeTargetKind.BLOCK,
                                "the block must occlude the zombie, got " + gaze.target());
                        helper.assertTrue(gaze.target().targetId().equals("minecraft:stone"),
                                "expected minecraft:stone, got " + gaze.target());
                        var block = gaze.target().blockCoordinates();
                        BlockPos expected = helper.absolutePos(new BlockPos(1, 4, 5));
                        helper.assertTrue(block != null && block.x() == expected.getX()
                                        && block.y() == expected.getY() && block.z() == expected.getZ(),
                                "block hits should provide exact block coordinates");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "movement", timeoutTicks = 200)
    public void gazeReportsAMissInsideLoadedSpace(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<GazeResult> result = body.query().gaze(body.actor(), new GazeRequest(2.0D));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for gaze"))
                .thenExecute(() -> {
                    try {
                        GazeResult gaze = result.join();
                        helper.assertTrue(!gaze.hit(), "an empty loaded ray should be a miss");
                        helper.assertTrue(gaze.capturedAtMillis() > 0L,
                                "miss results should still record when the view ray was sampled");
                        helper.assertTrue(gaze.target() == null, "a miss must not carry a target");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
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
                .thenWaitUntil(() -> helper.assertTrue(first.isDone(), "waiting for the first scan page"))
                .thenExecute(() -> {
                    try {
                        ScanResult page = first.join();
                        helper.assertTrue(page.blocks().size() == 1,
                                "the requested page size should be respected");
                        helper.assertTrue(page.blocks().getFirst().x() == nearest.getX(), "nearest block X");
                        helper.assertTrue(page.blocks().getFirst().y() == nearest.getY(), "nearest block Y");
                        helper.assertTrue(page.blocks().getFirst().z() == nearest.getZ(), "nearest block Z");
                        helper.assertTrue(!page.nextPageToken().isBlank(),
                                "remaining hits should produce a page token");
                        helper.assertTrue(page.blockCoverage().status() == ScanCoverageStatus.COMPLETE,
                                "a fully inspected scan should report complete coverage");
                        helper.assertTrue(page.entityCoverage().status() == ScanCoverageStatus.NOT_REQUESTED,
                                "an unrequested result kind should be marked not requested");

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
                .thenWaitUntil(() -> helper.assertTrue(nextPage.get().isDone() && freshScan.get().isDone(),
                        "waiting for the next page and the fresh scan"))
                .thenExecute(() -> {
                    try {
                        ScanResult next = nextPage.get().join();
                        helper.assertTrue(!next.blocks().isEmpty(), "the captured page should survive world changes");
                        helper.assertTrue(next.blocks().getFirst().x() == second.getX(), "second-page block X");
                        helper.assertTrue(next.blocks().getFirst().y() == second.getY(), "second-page block Y");
                        helper.assertTrue(next.blocks().getFirst().z() == second.getZ(), "second-page block Z");
                        ScanResult fresh = freshScan.get().join();
                        helper.assertTrue(fresh.blockCoverage().status() == ScanCoverageStatus.COMPLETE
                                        && fresh.blocks().isEmpty(),
                                "a new scan must see the removed blocks even while the old snapshot is paged");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
    public void scanIncludesDiagonalBlocksInsideTheEuclideanRadius(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        BlockPos diagonal = helper.absolutePos(new BlockPos(2, 3, 2));
        helper.getLevel().setBlockAndUpdate(diagonal, Blocks.DIAMOND_BLOCK.defaultBlockState());

        ScanRequest request = new ScanRequest(2, 8, 4096, "minecraft:diamond_block", "");
        CompletableFuture<ScanResult> result = body.query().scan(body.actor(), request);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for diagonal block scan"))
                .thenExecute(() -> {
                    try {
                        ScanResult scan = result.join();
                        helper.assertTrue(scan.blocks().size() == 1,
                                "the diagonal block should be inside the Euclidean scan radius");
                        helper.assertTrue(scan.blocks().getFirst().x() == diagonal.getX(), "diagonal block X");
                        helper.assertTrue(scan.blocks().getFirst().y() == diagonal.getY(), "diagonal block Y");
                        helper.assertTrue(scan.blocks().getFirst().z() == diagonal.getZ(), "diagonal block Z");
                        helper.assertTrue(scan.blockCoverage().status() == ScanCoverageStatus.COMPLETE,
                                "a fully inspected diagonal scan should report complete coverage");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
    public void blockScanBudgetBoundsPositionsAndReportsPartialCoverage(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(2, 8, 1, "minecraft:diamond_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for bounded block scan"))
                .thenExecute(() -> {
                    try {
                        var coverage = result.join().blockCoverage();
                        helper.assertTrue(coverage.candidatesExamined() == 1,
                                "only one in-radius block position may be examined");
                        helper.assertTrue(coverage.candidateBudgetReached(),
                                "the block candidate budget should stop the scan");
                        helper.assertTrue(coverage.status() == ScanCoverageStatus.PARTIAL,
                                "a budget-limited block scan should report partial coverage");
                        helper.assertTrue(!coverage.mayOmitCloserResults() || coverage.unloadedAreaSkipped(),
                                "nearest-first block budget exhaustion alone must not claim closer results were omitted");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
    public void partialBlockScanSpendsItsBudgetNearTheBodyFirst(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        BlockPos nearest = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos farther = helper.absolutePos(new BlockPos(-1, 2, 1));
        helper.getLevel().setBlockAndUpdate(nearest, Blocks.DIAMOND_BLOCK.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(farther, Blocks.DIAMOND_BLOCK.defaultBlockState());

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(2, 8, 27, "minecraft:diamond_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for nearest-first block scan"))
                .thenExecute(() -> {
                    try {
                        ScanResult scan = result.join();
                        helper.assertTrue(scan.blockCoverage().status() == ScanCoverageStatus.PARTIAL,
                                "the bounded scan should disclose incomplete coverage");
                        helper.assertTrue(!scan.blocks().isEmpty(), "the nearest matching block should be found");
                        var hit = scan.blocks().getFirst();
                        helper.assertTrue(hit.x() == nearest.getX() && hit.y() == nearest.getY()
                                        && hit.z() == nearest.getZ(),
                                "a partial scan should spend its budget around the body before farther positions");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
    public void entityScanBudgetBoundsCandidatesAndReportsPartialCoverage(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));
        helper.spawn(EntityType.COW, 3, 2, 1);
        helper.spawn(EntityType.COW, 4, 2, 1);
        helper.spawn(EntityType.CREEPER, 5, 2, 1);
        helper.spawn(EntityType.CREEPER, 6, 2, 1);

        ScanRequest request = new ScanRequest(8, 8, 1, "", "minecraft:creeper");
        CompletableFuture<ScanResult> result = body.query().scan(body.actor(), request);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for entity scan"))
                .thenExecute(() -> {
                    try {
                        var coverage = result.join().entityCoverage();
                        helper.assertTrue(coverage.candidatesExamined() == 1,
                                "only one matching in-range entity candidate may be collected");
                        helper.assertTrue(coverage.candidateBudgetReached(), "the matching-entity budget should stop the scan");
                        helper.assertTrue(coverage.status() == ScanCoverageStatus.PARTIAL,
                                "a budget-limited scan should report partial coverage");
                        helper.assertTrue(coverage.mayOmitCloserResults(),
                                "entity budget exhaustion can omit a closer matching entity");
                    } finally {
                        body.release();
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plaza", timeoutTicks = 200)
    public void invalidScanFilterIsRejected(GameTestHelper helper) {
        TestBody body = bodyAt(helper, new BlockPos(1, 2, 1));

        CompletableFuture<ScanResult> result = body.query().scan(body.actor(),
                new ScanRequest(8, 8, 4096, "minecraft:tianshu_missing_block", ""));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(result.isDone(), "waiting for filter validation"))
                .thenExecute(() -> {
                    try {
                        result.join();
                        helper.fail("an unknown block id must not look like a complete empty scan");
                    } catch (CompletionException failure) {
                        Throwable cause = failure.getCause();
                        helper.assertTrue(cause instanceof ToolException toolFailure
                                        && toolFailure.code() == ToolError.INVALID_ARGS,
                                "expected INVALID_ARGS for an unknown filter, got " + cause);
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
        entity.setYHeadRot(0.0F);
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
