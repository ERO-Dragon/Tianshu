package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockPlaceSourceTest {

    private static final BlockPos TARGET = new BlockPos(4, 70, -3);

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void classifiesUnchangedPlacementAsNoEffect() {
        var state = Blocks.AIR.defaultBlockState();

        var placement = BlockPlaceSource.placement(TARGET, state, state, InteractionResult.PASS);

        assertFalse(placement.result().placed());
        assertEquals(ActionOutcome.NO_EFFECT, placement.actionOutcome());
    }

    @Test
    void classifiesRefusedPlacementAsFailed() {
        var state = Blocks.AIR.defaultBlockState();

        var placement = BlockPlaceSource.placement(TARGET, state, state, InteractionResult.FAIL);

        assertFalse(placement.result().placed());
        assertEquals(ActionOutcome.FAILED, placement.actionOutcome());
    }

    @Test
    void classifiesAChangedBlockAsDone() {
        var placement = BlockPlaceSource.placement(TARGET, Blocks.AIR.defaultBlockState(),
                Blocks.STONE.defaultBlockState(), InteractionResult.SUCCESS);

        assertTrue(placement.result().placed());
        assertEquals(ActionOutcome.DONE, placement.actionOutcome());
    }

    @Test
    void classifiesAnUnavailablePostActionTargetAsFailed() {
        var placement = BlockPlaceSource.placement(TARGET, Blocks.AIR.defaultBlockState(), null,
                InteractionResult.SUCCESS);

        assertFalse(placement.result().placed());
        assertEquals(ActionOutcome.FAILED, placement.actionOutcome());
    }
}
