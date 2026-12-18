package com.rheinmetal.tianshu.api.entity;

/**
 * Coverage, bounded-work details, and nearest-hit reliability for one kind of scan result.
 *
 * <p>{@code mayOmitCloserResults} is independent of the ordering of returned hits. Unknown coverage is conservative
 * and always reports that closer matches may have been omitted. A result kind that was not requested reports
 * {@link ScanCoverageStatus#NOT_REQUESTED} and does not claim that a scan omitted matches.</p>
 */
public record ScanCoverage(
        ScanCoverageStatus status,
        int candidatesExamined,
        int candidateBudget,
        boolean candidateBudgetReached,
        boolean resultLimitReached,
        boolean unloadedAreaSkipped,
        boolean mayOmitCloserResults
) {

    private static final ScanCoverage UNKNOWN = new ScanCoverage(ScanCoverageStatus.UNKNOWN, 0, 0,
            false, false, false, true);
    private static final ScanCoverage NOT_REQUESTED = new ScanCoverage(ScanCoverageStatus.NOT_REQUESTED, 0, 0,
            false, false, false, false);

    /** Keeps providers using the previous coverage shape source and binary compatible. */
    public ScanCoverage(ScanCoverageStatus status, int candidatesExamined, int candidateBudget,
                        boolean candidateBudgetReached, boolean resultLimitReached, boolean unloadedAreaSkipped) {
        this(status, candidatesExamined, candidateBudget, candidateBudgetReached, resultLimitReached,
                unloadedAreaSkipped, status == null || status != ScanCoverageStatus.COMPLETE
                        || candidateBudgetReached || resultLimitReached || unloadedAreaSkipped);
    }

    public ScanCoverage {
        status = status == null ? ScanCoverageStatus.UNKNOWN : status;
        candidatesExamined = Math.max(0, candidatesExamined);
        candidateBudget = Math.max(0, candidateBudget);
        if (status == ScanCoverageStatus.UNKNOWN) {
            mayOmitCloserResults = true;
        } else if (status == ScanCoverageStatus.NOT_REQUESTED) {
            mayOmitCloserResults = false;
        }
    }

    public static ScanCoverage unknown() {
        return UNKNOWN;
    }

    /** Coverage for a result kind that was not requested by the caller. */
    public static ScanCoverage notRequested() {
        return NOT_REQUESTED;
    }
}
