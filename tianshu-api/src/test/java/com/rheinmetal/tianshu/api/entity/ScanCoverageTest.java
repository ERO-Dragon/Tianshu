package com.rheinmetal.tianshu.api.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanCoverageTest {

    @Test
    void distinguishesUnrequestedCoverageFromUnknownCoverage() {
        ScanCoverage unrequested = ScanCoverage.notRequested();
        ScanCoverage unknown = ScanCoverage.unknown();

        assertEquals(ScanCoverageStatus.NOT_REQUESTED, unrequested.status());
        assertFalse(unrequested.mayOmitCloserResults());
        assertEquals(ScanCoverageStatus.UNKNOWN, unknown.status());
        assertTrue(unknown.mayOmitCloserResults());
    }

    @Test
    void legacyPartialCoverageIsConservativeAboutNearestResults() {
        ScanCoverage coverage = new ScanCoverage(ScanCoverageStatus.PARTIAL, 10, 10,
                true, false, false);

        assertTrue(coverage.mayOmitCloserResults());
    }
}
