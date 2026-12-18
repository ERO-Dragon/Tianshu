package com.rheinmetal.tianshu.api.entity;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanResultTest {

    @Test
    void legacyResultsExposeWhetherTheOriginIsAvailable() {
        ScanResult legacy = new ScanResult(List.of(), List.of());
        ScanResult captured = new ScanResult(List.of(), List.of(), ScanCoverage.notRequested(),
                ScanCoverage.notRequested(), "", new ActorPosition("minecraft:overworld", 1.0D, 2.0D, 3.0D),
                1_730_000_000_000L);

        assertFalse(legacy.hasOrigin());
        assertTrue(captured.hasOrigin());
    }
}
