package com.rheinmetal.tianshu.lab.acceptance;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcceptanceRunnerTest {

    private static AcceptanceCase passing(String id) {
        return AcceptanceCase.of(id, "passes", () -> AcceptanceOutcome.pass(id, "passes", "held"));
    }

    private static AcceptanceCase failing(String id) {
        return AcceptanceCase.of(id, "fails", () -> AcceptanceOutcome.fail(id, "fails", "did not hold"));
    }

    private static AcceptanceCase selfCheck(boolean broken) {
        return AcceptanceCase.of(AcceptanceReport.SELF_CHECK_ID, "self check",
                () -> broken
                        ? AcceptanceOutcome.fail(AcceptanceReport.SELF_CHECK_ID, "self check", "broke as designed")
                        : AcceptanceOutcome.pass(AcceptanceReport.SELF_CHECK_ID, "self check", "unexpectedly held"));
    }

    @Test
    void aThrowingCaseIsRecordedAndTheRestStillRun() {
        AcceptanceRunner runner = new AcceptanceRunner(List.of(
                AcceptanceCase.of("A-1", "throws", () -> {
                    throw new IllegalStateException("handler exploded");
                }),
                passing("A-2")));

        AcceptanceReport report = runner.runAll();

        assertEquals(2, report.outcomes().size(), "a throw must not abort the run");
        assertEquals(AcceptanceOutcome.Status.FAIL, report.outcomes().get(0).status());
        assertTrue(report.outcomes().get(0).detail().contains("handler exploded"),
                "the failure detail must carry the throwable's message");
        assertEquals(AcceptanceOutcome.Status.PASS, report.outcomes().get(1).status());
    }

    @Test
    void aCaseThatReturnsNoOutcomeFails() {
        AcceptanceRunner runner = new AcceptanceRunner(List.of(AcceptanceCase.of("A-1", "silent", () -> null)));

        AcceptanceReport report = runner.runAll();

        assertEquals(AcceptanceOutcome.Status.FAIL, report.outcomes().get(0).status(),
                "silence is not a pass");
    }

    @Test
    void aRunIsVoidWhenTheDeliberateFailurePasses() {
        AcceptanceReport healthy = new AcceptanceRunner(List.of(passing("A-1"), selfCheck(true))).runAll();
        assertTrue(healthy.accepted(), "self-check broke as designed, nothing else failed");

        AcceptanceReport blind = new AcceptanceRunner(List.of(passing("A-1"), selfCheck(false))).runAll();
        assertFalse(blind.selfCheckHeld(), "the bench failed to detect its own broken case");
        assertFalse(blind.accepted(), "a green self-check voids every other green line");
    }

    @Test
    void aRunWithoutTheSelfCheckIsNeverAccepted() {
        AcceptanceReport report = new AcceptanceRunner(List.of(passing("A-1"))).runAll();

        assertFalse(report.accepted(), "a suite with no known-bad case cannot claim to detect failures");
    }

    @Test
    void skippingNarrowsTheRunWithoutFailingIt() {
        AcceptanceCase skipped = AcceptanceCase.of("A-2", "needs a server",
                () -> AcceptanceOutcome.skip("A-2", "needs a server", "no server channel"));

        AcceptanceReport report = new AcceptanceRunner(List.of(passing("A-1"), skipped, selfCheck(true))).runAll();

        assertEquals(1, report.count(AcceptanceOutcome.Status.SKIP));
        assertTrue(report.accepted(), "a skip is a gap, not a failure");
        assertTrue(report.table().contains("needs a server"), "the skip reason must be visible in the report");
    }

    @Test
    void anUnknownCaseIdIsAFailureRatherThanAnException() {
        AcceptanceOutcome outcome = new AcceptanceRunner(List.of(passing("A-1"))).runOne("NOPE-9");

        assertEquals(AcceptanceOutcome.Status.FAIL, outcome.status());
    }

    @Test
    void theReportPublishesWhatItCannotCover() {
        String json = new AcceptanceRunner(List.of(selfCheck(true))).runAll().toJson().toString();

        assertFalse(AcceptanceReport.uncovered().isEmpty(), "an empty gap list would mean the bench claims coverage");
        assertTrue(json.contains("uncovered"));
        assertTrue(AcceptanceReport.uncovered().stream()
                        .anyMatch(area -> area.area().contains("speech")),
                "speech is judged by ear and is deferred to the module's own acceptance");
    }

    @Test
    void missingOptionalModulesOnlyOfferTheirInstallationChecks() {
        var runner = new AcceptanceRunner(LabAcceptanceCases.all(id -> false));
        assertEquals(AcceptanceOutcome.Status.SKIP, runner.runOne("W-ENV-01").status());
        assertEquals(AcceptanceOutcome.Status.SKIP, runner.runOne("E-ENV-01").status());
        assertFalse(runner.cases().stream().anyMatch(c -> c.id().equals("W-SES-01") || c.id().equals("E-SVC-01")));
    }

    @Test
    void theStandardSuiteStillContainsItsSelfCheck() {
        assertTrue(AcceptanceRunner.standard().cases().stream()
                .anyMatch(one -> AcceptanceReport.SELF_CHECK_ID.equals(one.id())));
    }

    /**
     * The matrix document names these ids, so losing one has to break a build rather than quietly shrink the suite.
     */
    @Test
    void theStandardSuiteKeepsEveryCaseTheMatrixNames() {
        List<String> expected = List.of(
                "ACC-EXP-1", "ACC-EXP-2", "ACC-EXP-3", "ACC-EXP-4",
                "ACC-ARG-1", "ACC-ARG-2", "ACC-ARG-3", "ACC-CAT-1",
                "ACC-AGT-1", "ACC-AGT-2", "ACC-AGT-3",
                "ACC-CAP-1", "ACC-CAP-2", "ACC-CAP-3", "ACC-CAP-4", "ACC-DIAG-1", "ACC-DIAG-2", "ACC-SET-1",
                "ACC-CAT-2", "ACC-CAT-3", "ACC-AGT-4", "ACC-EXP-5", "ACC-EXP-6", "ACC-EXP-7",
                "ACC-EXP-8", "ACC-EXP-9", "ACC-DIAG-3", "ACC-CAP-5",
                "ACC-CAT-4", "ACC-EXP-10", "ACC-DIAG-4", "ACC-BDY-1", "ACC-BDY-2", "ACC-BDY-3", "ACC-BDY-4", "ACC-BDY-7",
                "ACC-ENT-1", "ACC-ENT-2", "ACC-ENT-3", "ACC-ENT-5", "ACC-ENT-6", "ACC-HUM-1", "ACC-PRT-1",
                "ACC-RPT-1", "ACC-RPT-2", "ACC-RPT-3",
                "ACC-PER-1", "ACC-PER-2", "ACC-TREE-1", "ACC-FLOW-1", "ACC-FLOW-2", "ACC-FLOW-3",
                "ACC-HOST-1", "ACC-PRO-1", "ACC-PRO-2", "ACC-PRO-3",
                "ACC-ACT-1", "ACC-ACT-2", "ACC-ACT-3", "ACC-ACT-4", "ACC-ALL-1", "ACC-ACT-5", "ACC-BDY-8", "ACC-XEN-1", "ACC-XEN-2", "ACC-XEN-4", "ACC-QRY-1", "ACC-INS-1", "ACC-INS-2", "ACC-INS-3", "ACC-LOC-1", "ACC-ENT-4", "ACC-CNR-1", "ACC-GIV-1", "ACC-PLC-1", "ACC-MINE-1", "ACC-MDL-1", "ACC-MDL-2", "ACC-GAME-1", "ACC-GAME-2", "ACC-USE-1",
                // Named by the intake module's acceptance document, not by the platform matrix: these drive repair and
                // arbitration through Intake's injected turn and stay in the bench because that is where the bench's
                // participants and report live.
                "ACC-IR-1", "ACC-IR-2", "ACC-IR-3", "ACC-IR-4", "ACC-IR-5",
                "ACC-DLG-1", "ACC-DLG-2", "ACC-DLG-3", "ACC-DLG-4", "ACC-DLG-5", "ACC-DLG-6",
                "ACC-PRS-1", "ACC-PRS-2", "ACC-PRS-3", "ACC-PRS-4", "ACC-PRS-5", "ACC-PRS-6",
                // Named by weaving's in-game acceptance plan.
                "W-ENV-01", "W-ENV-02", "W-ENV-03", "W-SES-01", "W-SES-02", "W-SES-03", "W-SES-04", "W-SES-05",
                "W-REQ-01", "W-REQ-02", "W-REQ-03", "W-REQ-04", "W-REQ-05", "W-REQ-06",
                "W-REQ-07", "W-REQ-08", "W-REQ-09", "W-REQ-10", "W-REQ-11", "W-REQ-12", "W-REQ-13",
                "W-MATRIX-08", "W-GEN-05", "W-SVC-09", "W-CON-05", "W-USG-01", "W-CACHE-02",
                "W-CON-04", "W-CON-06", "W-CNT-06", "W-GEN-03", "W-GEN-07", "W-GEN-10", "W-GEN-11", "W-GEN-12", "W-ERR-02", "W-ERR-03",
                "W-CNT-01", "W-CNT-02", "W-CNT-03", "W-CNT-04", "W-CNT-05", "W-FMT-01", "W-FMT-02", "W-FMT-03",
                "W-RAG-01", "W-RAG-02", "W-RAG-03", "W-RAG-04", "W-RAG-05", "W-RAG-06", "W-RAG-07",
                "W-RAG-08", "W-RAG-09", "W-RAG-10", "W-RAG-11", "W-RAG-12", "W-RAG-13", "W-RAG-14",
                "W-RAG-15", "W-RAG-16",
                "W-PRI-01", "W-PRI-02", "W-PRI-03", "W-PRI-04", "W-PRI-05", "W-PRI-06",
                "W-SVC-01", "W-SVC-02", "W-SVC-04", "W-SVC-05", "W-SVC-06", "W-SVC-07",
                "W-SVC-08",
                "W-LIFE-01", "W-LIFE-02", "W-LIFE-03", "W-LIFE-04", "W-LIFE-05", "W-LIFE-06",
                "W-LIFE-07", "W-LIFE-08",
                // Named by echo's in-game acceptance plan.
                "E-ENV-01", "E-ENV-02", "E-SVC-01", "E-SVC-02",
                "E-REQ-01", "E-REQ-02", "E-CTL-01", "E-CTL-02",
                AcceptanceReport.SELF_CHECK_ID);
        List<String> actual = LabAcceptanceCases.all(id -> true).stream().map(AcceptanceCase::id).toList();

        assertEquals(actual.size(), actual.stream().distinct().count(), "every case id must be unique");
        assertEquals(expected.size(), actual.size(), "the matrix must name every case");
        assertTrue(actual.containsAll(expected), "missing cases: "
                + expected.stream().filter(id -> !actual.contains(id)).toList());
        assertTrue(LabAcceptanceCases.all(id -> true).stream().allMatch(one -> !one.title().isBlank()),
                "every case needs a title the report can show");
    }

    /**
     * The report claims coverage by naming cases; a claim that names a case which does not exist is worse than no
     * claim at all, because it reads as evidence.
     */
    @Test
    void everyCoverageClaimNamesARealCase() {
        List<String> actual = LabAcceptanceCases.all(id -> true).stream().map(AcceptanceCase::id).toList();
        List<String> phantom = AcceptanceReport.coveredAreas().stream()
                .flatMap(area -> area.cases().stream())
                .filter(id -> !actual.contains(id))
                .toList();

        assertFalse(AcceptanceReport.coveredAreas().isEmpty(), "a bench that covers nothing should say so");
        assertTrue(phantom.isEmpty(), "coverage claims without a case: " + phantom);
    }

    /** Each case should be claimed by exactly one area, or the coverage count inflates itself. */
    @Test
    void everyCaseIsClaimedExactlyOnce() {
        List<String> claimed = AcceptanceReport.coveredAreas().stream()
                .flatMap(area -> area.cases().stream())
                .toList();
        List<String> caseIds = LabAcceptanceCases.all(id -> true).stream()
                .map(AcceptanceCase::id)
                .filter(id -> !AcceptanceReport.SELF_CHECK_ID.equals(id))
                .toList();

        assertEquals(caseIds.size(), claimed.size(), "claim count should match the number of real cases");
        assertEquals(caseIds.size(), claimed.stream().distinct().count(), "a case is claimed twice");
    }

    @Test
    void theWeavingSuiteKeepsThePlatformRowsAndTheSelfCheckOnly() {
        assertTrue(AcceptanceContext.includes("weaving", "W-ENV-01"));
        assertTrue(AcceptanceContext.includes("weaving", "W-SVC-01"));
        assertTrue(AcceptanceContext.includes("weaving", "W-LIFE-07"));
        assertTrue(AcceptanceContext.includes("weaving", "W-REQ-01"));
        assertTrue(AcceptanceContext.includes("weaving", AcceptanceReport.SELF_CHECK_ID),
                "the self-check must stay so a weaving run can still prove the runner detects failures");
        assertFalse(AcceptanceContext.includes("weaving", "W-RAG-08"),
                "ranking is pure Java and belongs to the baseline full pass");
        assertFalse(AcceptanceContext.includes("weaving", "W-CACHE-02"),
                "cache accounting is pure Java and belongs to the baseline full pass");
        assertFalse(AcceptanceContext.includes("weaving", "ACC-USE-1"),
                "platform rows belong to the full bench, not to a weaving pass");
    }

    @Test
    void aConsoleSelectionOverridesTheLauncherSuite() {
        try {
            AcceptanceContext.select("weaving");
            assertEquals("weaving", AcceptanceContext.suite());
            assertTrue(AcceptanceContext.includes(AcceptanceContext.suite(), "W-ENV-01"));
            assertFalse(AcceptanceContext.includes(AcceptanceContext.suite(), "W-RAG-08"));

            AcceptanceContext.select("weaving-full");
            assertTrue(AcceptanceContext.includes(AcceptanceContext.suite(), "W-RAG-08"));

            AcceptanceContext.select("echo");
            assertEquals("echo", AcceptanceContext.suite());
            assertTrue(AcceptanceContext.echoSuite());
            assertTrue(AcceptanceContext.includes(AcceptanceContext.suite(), "E-ENV-01"));
            assertFalse(AcceptanceContext.includes(AcceptanceContext.suite(), "W-ENV-01"));

            AcceptanceContext.select("all");
            assertEquals("all", AcceptanceContext.suite(), "resetting the selector returns to the full bench");
        } finally {
            AcceptanceContext.select(null);
        }
    }

    @Test
    void theEchoSuiteKeepsItsPlatformRowsAndTheSelfCheckOnly() {
        assertTrue(AcceptanceContext.includes("echo", "E-ENV-01"));
        assertTrue(AcceptanceContext.includes("echo", "E-SVC-02"));
        assertTrue(AcceptanceContext.includes("echo", "E-REQ-02"));
        assertTrue(AcceptanceContext.includes("echo", AcceptanceReport.SELF_CHECK_ID),
                "the self-check must stay so an echo run can still prove the runner detects failures");
        assertFalse(AcceptanceContext.includes("echo", "W-ENV-01"),
                "weaving rows belong to a weaving pass, not to an echo pass");
        assertFalse(AcceptanceContext.includes("echo", "ACC-USE-1"),
                "platform rows belong to the full bench, not to an echo pass");
    }

    @Test
    void theFullWeavingSuiteKeepsEveryWeavingRow() {
        assertTrue(AcceptanceContext.includes("weaving-full", "W-RAG-08"));
        assertTrue(AcceptanceContext.includes("weaving-full", "W-CACHE-02"));
        assertTrue(AcceptanceContext.includes("weaving-full", AcceptanceReport.SELF_CHECK_ID));
        assertFalse(AcceptanceContext.includes("weaving-full", "ACC-USE-1"));
        assertTrue(AcceptanceContext.includes("all", "ACC-USE-1"));
        assertTrue(AcceptanceContext.includes("", "W-REQ-01"), "an unset suite means the full bench");
    }

    /** The plan document names these rows, so losing one quietly would shrink the suite without anyone noticing. */
    @Test
    void everyEchoCaseHasTheIdThePlanNames() {
        List<AcceptanceCase> cases = EchoAcceptanceCases.all();
        assertEquals(List.of("E-ENV-01", "E-ENV-02", "E-SVC-01", "E-SVC-02",
                "E-REQ-01", "E-REQ-02", "E-CTL-01", "E-CTL-02"),
                cases.stream().map(AcceptanceCase::id).toList());
        assertTrue(cases.stream().allMatch(one -> !one.title().isBlank()),
                "every case needs a title the report can show");
    }

    /** Without the module every row skips and explains itself; a silent pass would read as evidence. */
    @Test
    void anUnboundEchoSuiteSkipsAndSaysWhy() throws Exception {
        EchoAcceptanceCases.bind(null);
        for (AcceptanceCase one : EchoAcceptanceCases.all()) {
            AcceptanceOutcome outcome = one.run();
            assertEquals(AcceptanceOutcome.Status.SKIP, outcome.status(),
                    one.id() + " must skip without the module, not pass quietly");
            assertFalse(outcome.detail().isBlank(), one.id() + " must say why it skipped");
        }
    }

    /** The import row hands echo real bytes, so the fixture has to be a wav and not just "some array". */
    @Test
    void theImportedVoiceSampleIsAWavOfTheExpectedShape() {
        byte[] wav = EchoAcceptanceCases.sampleWav();
        assertEquals("RIFF", new String(wav, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(wav, 8, 4, java.nio.charset.StandardCharsets.US_ASCII));
        java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, header.getShort(20), "mono");
        assertEquals(24_000, header.getInt(24), "24 kHz");
        assertEquals(16, header.getShort(34), "16-bit samples");
        assertEquals(wav.length - 44, header.getInt(40), "the data chunk length matches the file");
    }
}
