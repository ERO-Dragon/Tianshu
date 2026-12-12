package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.api.assembly.InstalledMods;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs acceptance cases one after another and never lets one of them take the run down with it.
 *
 * <p>Isolation is the whole contract: a case that throws, or that returns nothing, becomes a failed outcome with the
 * throwable's description. A suite that stops at the first exception tells you one thing; this tells you all of them,
 * which is what a person wants when they sit down to work through a list.</p>
 *
 * <p>Cases run on the caller's thread. {@link com.rheinmetal.tianshu.lab.LabAcceptance} calls this from a
 * worker thread because a case may wait on a future; nothing here touches the game thread.</p>
 */
public final class AcceptanceRunner {
    /** No single case may hold the suite: a world-driving case that never returns used to silence the whole run. */
    private static final long CASE_TIMEOUT_MILLIS = 300_000L;
    private static final System.Logger PROGRESS = System.getLogger("tianshu-acceptance");


    private final List<AcceptanceCase> cases;

    public AcceptanceRunner(List<AcceptanceCase> cases) {
        this.cases = List.copyOf(cases);
    }

    /** The bench's own suite. */
    public static AcceptanceRunner standard() {
        return new AcceptanceRunner(LabAcceptanceCases.all(
                TianshuRuntimePorts.find(InstalledMods.class).orElseGet(InstalledMods::none)));
    }

    public List<AcceptanceCase> cases() {
        return cases;
    }

    public AcceptanceReport runAll() {
        return runAll(null);
    }

    /**
     * Runs the suite, telling {@code progress} about each case as it finishes.
     *
     * <p>The callback exists because two cases are slow by nature — the budget case deliberately waits out five
     * seconds — and a bench that shows nothing for six seconds reads as a dead button. A person who presses twice then
     * gets two runs, which is worse than slow: the probes would collide.</p>
     */
    public AcceptanceReport runAll(java.util.function.Consumer<AcceptanceOutcome> progress) {
        List<AcceptanceOutcome> outcomes = new ArrayList<>(cases.size());
        try {
            BenchBodies.sweep();
        } catch (Exception failure) {
            outcomes.add(AcceptanceOutcome.fail("bench.cleanup", "clean up bodies from previous runs", describe(failure)));
            return new AcceptanceReport(Instant.now().toString(), List.copyOf(outcomes), false);
        }
        boolean selfCheckSeen = false;
        boolean selfCheckHeld = false;
        for (AcceptanceCase acceptanceCase : cases) {
            AcceptanceOutcome outcome = runSafely(acceptanceCase);
            if (AcceptanceReport.SELF_CHECK_ID.equals(acceptanceCase.id())) {
                selfCheckSeen = true;
                selfCheckHeld = outcome.status() == AcceptanceOutcome.Status.FAIL;
            }
            outcomes.add(outcome);
            if (progress != null) {
                try {
                    progress.accept(outcome);
                } catch (RuntimeException ignored) {
                    // A progress listener must never break the run it is watching.
                }
            }
        }
        return new AcceptanceReport(Instant.now().toString(), List.copyOf(outcomes), selfCheckSeen && selfCheckHeld);
    }

    public int size() {
        return cases.size();
    }

    /** Re-runs one case by id; an unknown id is a failed outcome rather than an exception. */
    public AcceptanceOutcome runOne(String id) {
        for (AcceptanceCase acceptanceCase : cases) {
            if (acceptanceCase.id().equals(id)) {
                return runSafely(acceptanceCase);
            }
        }
        return AcceptanceOutcome.fail(id, "unknown acceptance case", "no case with this id is registered");
    }

    /**
     * Runs one case under a deadline and logs its start.
     *
     * <p>A bench case drives a real world: it can wait on a body that never arrives or a tool call that never
     * returns. The runner used to call the next case only after this one returned, so one blocked case stopped the
     * whole run and no report was ever written. Each case runs on its own daemon thread now, and a case that overruns
     * is recorded as a failure instead of taking the suite down with it.</p>
     */
    private static AcceptanceOutcome runSafely(AcceptanceCase acceptanceCase) {
        PROGRESS.log(System.Logger.Level.INFO, "acceptance case start: " + acceptanceCase.id());
        java.util.concurrent.atomic.AtomicReference<AcceptanceOutcome> outcomeRef = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> outcomeRef.set(runDirect(acceptanceCase)), "tianshu-acceptance-" + acceptanceCase.id());
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(CASE_TIMEOUT_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return AcceptanceOutcome.fail(acceptanceCase.id(), acceptanceCase.title(), "the runner was interrupted");
        }
        AcceptanceOutcome outcome = outcomeRef.get();
        if (outcome == null) {
            return AcceptanceOutcome.fail(acceptanceCase.id(), acceptanceCase.title(),
                    "the case did not finish within " + (CASE_TIMEOUT_MILLIS / 1000) + "s; treated as a failure");
        }
        return outcome;
    }

    private static AcceptanceOutcome runDirect(AcceptanceCase acceptanceCase) {
        try {
            AcceptanceOutcome outcome = acceptanceCase.run();
            if (outcome == null) {
                return AcceptanceOutcome.fail(acceptanceCase.id(), acceptanceCase.title(),
                        "the case returned no outcome; silence is not a pass");
            }
            return outcome;
        } catch (Throwable failure) {
            return AcceptanceOutcome.fail(acceptanceCase.id(), acceptanceCase.title(), describe(failure));
        }
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
