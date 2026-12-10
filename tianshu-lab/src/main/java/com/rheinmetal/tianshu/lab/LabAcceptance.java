package com.rheinmetal.tianshu.lab;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceContext;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceEnvironment;
import com.rheinmetal.tianshu.lab.acceptance.PresenceAcceptanceCase;
import com.rheinmetal.tianshu.client.host.game.GameScreenKind;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceOutcome;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceReport;
import com.rheinmetal.tianshu.lab.acceptance.AcceptanceRunner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The bench's acceptance run: executes the suite, keeps the last report for the settings page, publishes one
 * diagnostics event, and drops the machine-readable result next to the run.
 *
 * <p>Blocking. The caller starts it on a worker thread, for the same reason the capability self-check does: a case
 * waits on provider futures, and none of that belongs on the game thread.</p>
 *
 * <p>The JSON file is best effort. A run whose report cannot be written is still a run — its table stays on screen
 * and in the diagnostics log — but the line saying where it went tells the truth about whether it did.</p>
 */
public final class LabAcceptance {

    private static final System.Logger LOGGER = System.getLogger("tianshu.lab");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final String REPORT_DIRECTORY = "tianshu-lab";

    private final DiagnosticSink diagnostics;
    private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String report = "";

    public LabAcceptance(DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics == null ? DiagnosticSink.NOOP : diagnostics;
    }

    public String report() {
        return report;
    }

    /** Suite currently shown in the console; {@code all}, {@code weaving}, {@code weaving-full}
     * or {@code echo}. */
    public String selectedSuite() {
        return AcceptanceContext.suite();
    }

    /** Called by the console selector; {@code null} or {@code all} restores the full bench. */
    public void setSuite(String value) {
        AcceptanceContext.select(value);
    }

    /**
     * Blocking; run it off the UI thread.
     *
     * <p>Single-flight on purpose. Two presses used to start two runs, and the cases that switch a tool off or
     * register a probe would then fight each other — a second press would look like the bench "working", when what it
     * had done was corrupt the first run. A second press now does nothing.</p>
     *
     * <p>The page gets a line the moment the button is pressed and one after each case, because the suite takes about
     * six seconds: the budget case waits out its full five-second deadline, and that wait is the point of the case.</p>
     */
    public void run() {
        if ("reply-demo".equalsIgnoreCase(System.getProperty("tianshu.lab.acceptance", ""))) {
            PresenceAcceptanceCase.setReplyDemoEnabled(true);
            return;
        }
        if ("reply-bubbles".equalsIgnoreCase(System.getProperty("tianshu.lab.acceptance", ""))) {
            runReplies();
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            AcceptanceRunner runner = filteredRunner();
            report = "running… (0/" + runner.size() + ") suite=" + AcceptanceContext.suite();
            java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
            AcceptanceReport result = runner.runAll(outcome -> report =
                    "running… (" + done.incrementAndGet() + "/" + runner.size() + ") "
                            + outcome.id() + " " + outcome.status().name());
            Path written = write(result);
            report = result.table() + (written == null
                    ? "-- report not written: see the log\n"
                    : "-- report: " + written.toAbsolutePath() + "\n");
            publish(result, written);
            if (AcceptanceContext.exitWhenDone()) {
                LOGGER.log(System.Logger.Level.INFO, "acceptance exit with " + result.accepted());
                System.exit(result.accepted() ? 0 : 1);
            }
        } finally {
            running.set(false);
        }
    }

    /** A standalone run uses the same registered case and waits for an unobstructed game HUD. */
    public void runReplies() {
        if (!running.compareAndSet(false, true)) return;
        var test = PresenceAcceptanceCase.REPLY;
        try {
            report = test.label("reply_wait");
            var session = AcceptanceEnvironment.host();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(90);
            while (session != null && session == AcceptanceEnvironment.host() && System.nanoTime() < deadline) {
                boolean ready = Boolean.TRUE.equals(AcceptanceEnvironment.readGame(game ->
                        !game.playerId().isBlank() && game.captureInteraction().screenKind() == GameScreenKind.NONE));
                if (ready) {
                    var outcome = AcceptanceRunner.standard().runOne(test.id());
                    finishReplies(outcome);
                    return;
                }
                Thread.sleep(200);
            }
            finishReplies(test.skip("reply_wait"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            finishReplies(test.skip("reply_interrupted"));
        } catch (RuntimeException failure) {
            finishReplies(AcceptanceOutcome.fail(test.id(), test.title(), failure.toString()));
        } finally {
            running.set(false);
        }
    }

    private void finishReplies(AcceptanceOutcome outcome) {
        report = outcome.id() + " " + outcome.status() + " " + outcome.detail();
        LOGGER.log(System.Logger.Level.INFO, report);
        Path path = Path.of(REPORT_DIRECTORY, "reply-bubbles-" + System.currentTimeMillis() + ".json");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(outcome), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not write " + path, failure);
        }
    }

    private void publish(AcceptanceReport result, Path written) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("cases", Integer.toString(result.outcomes().size()));
        attributes.put("pass", Long.toString(result.count(AcceptanceOutcome.Status.PASS)));
        attributes.put("fail", Long.toString(result.count(AcceptanceOutcome.Status.FAIL)));
        attributes.put("skip", Long.toString(result.count(AcceptanceOutcome.Status.SKIP)));
        attributes.put("selfCheckHeld", Boolean.toString(result.selfCheckHeld()));
        attributes.put("accepted", Boolean.toString(result.accepted()));
        attributes.put("uncovered", Integer.toString(AcceptanceReport.uncovered().size()));
        attributes.put("report", written == null ? "" : written.getFileName().toString());
        try {
            diagnostics.publish(DiagnosticEvent.now(LabModule.MODULE_ID, "acceptance.run",
                    result.accepted() ? DiagnosticSeverity.INFO : DiagnosticSeverity.WARN,
                    DiagnosticPrivacy.PUBLIC, attributes));
        } catch (RuntimeException ignored) {
            // Diagnostics is observability; a broken sink must not hide the UI result.
        }
        LOGGER.log(System.Logger.Level.INFO, "acceptance run:\n{0}", report);
    }

    /**
     * The suite, optionally narrowed to the ids named by {@code tianshu.lab.acceptance.cases}.
     *
     * <p>Targeted re-runs are how a case that needs its own configuration — a rejected key, no vector
     * model, a second process after a restart — is checked without replaying the whole bench. The
     * unfiltered run stays the default, so a normal press still covers everything.</p>
     */
    private static AcceptanceRunner filteredRunner() {
        AcceptanceRunner standard = AcceptanceRunner.standard();
        String only = System.getProperty("tianshu.lab.acceptance.cases", "");
        String suite = AcceptanceContext.suite();
        java.util.Set<String> ids = new java.util.HashSet<>();
        java.util.Set<String> prefixes = new java.util.HashSet<>();
        if (only != null && !only.isBlank()) {
            for (String token : only.split(",")) {
                String id = token.trim();
                if (id.isEmpty()) {
                    continue;
                }
                if (id.endsWith("*")) {
                    prefixes.add(id.substring(0, id.length() - 1));
                } else {
                    ids.add(id);
                }
            }
        }
        boolean unfiltered = ids.isEmpty() && prefixes.isEmpty();
        java.util.List<com.rheinmetal.tianshu.lab.acceptance.AcceptanceCase> selected =
                new java.util.ArrayList<>(standard.cases().stream()
                        .filter(one -> unfiltered || ids.contains(one.id())
                                || prefixes.stream().anyMatch(one.id()::startsWith))
                        .filter(one -> AcceptanceContext.includes(suite, one.id()))
                        .toList());
        // A weaving pass always keeps the self-check, even when the caller narrowed the rows:
        // without it the report can never say the runner would have noticed a failure.
        if ((AcceptanceContext.weavingSuite() || AcceptanceContext.echoSuite())
                && selected.stream().noneMatch(one -> AcceptanceReport.SELF_CHECK_ID.equals(one.id()))) {
            standard.cases().stream()
                    .filter(one -> AcceptanceReport.SELF_CHECK_ID.equals(one.id()))
                    .findFirst()
                    .ifPresent(selected::add);
        }
        return new AcceptanceRunner(selected);
    }

    /**
     * Writes the JSON beside the run under a version/loader/suite label, plus a stable
     * {@code acceptance-latest.json} for a harness that does not want to scan timestamps.
     */
    private static Path write(AcceptanceReport result) {
        Path file = Path.of(REPORT_DIRECTORY, "acceptance-" + AcceptanceContext.label() + "-"
                + System.currentTimeMillis() + ".json");
        try {
            Files.createDirectories(file.getParent());
            String json = GSON.toJson(result.toJson());
            Files.writeString(file, json, StandardCharsets.UTF_8);
            Files.writeString(Path.of(REPORT_DIRECTORY, "acceptance-latest.json"), json, StandardCharsets.UTF_8);
            return file;
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "acceptance report not written", failure);
            return null;
        }
    }
}