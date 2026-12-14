package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.lab.bridge.weaving.LabWeavingProbe;
import com.rheinmetal.tianshu.protocol.ITianshuPayload;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;
import com.rheinmetal.tianshu.weaving.LlmModelService;
import com.rheinmetal.tianshu.weaving.LlmModuleService;
import com.rheinmetal.tianshu.weaving.catalog.LlmModelCatalogKeySource;
import com.rheinmetal.tianshu.weaving.contract.LLMCacheManagePayload;
import com.rheinmetal.tianshu.weaving.contract.LLMCacheManageResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPrimitiveQueryPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPrimitiveResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptStreamChunkPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMRuntimeSnapshotPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMSessionResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;
import com.rheinmetal.tianshu.weaving.model.LlmModelInfo;
import com.rheinmetal.tianshu.weaving.protocol.LlmCapabilities;
import com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeSnapshot;
import com.rheinmetal.tianshu.weaving.runtime.LlmRuntimeState;
import com.rheinmetal.tianshu.weaving.service.LLMService;
import com.rheinmetal.tianshu.weaving.service.LlmChatMessage;
import com.rheinmetal.tianshu.weaving.service.LlmPrompt;
import com.rheinmetal.tianshu.weaving.usage.LlmUsageCounter;
import com.rheinmetal.tianshu.weaving.usage.LlmUsageSnapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Weaving's rows of the in-game acceptance plan, driven only through the public protocol and the
 * service table.
 *
 * <p>Requests and responses travel through the registered weaving capabilities. Services are fetched from the host's
 * registry by their public types. Branches that cannot be produced from inside a running client
 * (rejected credential, silent endpoint, process restart, frame latency) report SKIP with the reason
 * and name the deterministic fixture that covers them.</p>
 */
public final class WeavingAcceptanceCases {

    private static final String NOT_READY =
            "the cloud lane is not ready (LLM.REQUEST would refuse): configure the acceptance endpoint, model and key first";
    private static final String PROVIDER_FIXTURE =
            "needs a controlled or rejected endpoint; the deterministic black-box fixtures cover this branch";
    private static final long CALL_TIMEOUT = 30_000L;
    private static final long PROMPT_TIMEOUT = 120_000L;

    /** The two-run restart check writes and reads the same fixed uid, so run 2 finds run 1's entry. */
    private static final String LAB_RESTART_UID = "labacc.restart";
    private static final String LAB_RESTART_MARK = "织言跨进程验收标记：重启后仍可检索";

    private static final Map<String, String> TITLES = titles();
    private static final List<ModuleStatus> STATUSES = new CopyOnWriteArrayList<>();
    private static final AtomicBoolean STATUS_WATCH = new AtomicBoolean();

    private static volatile LabWeavingProbe probe;

    private WeavingAcceptanceCases() {
    }

    /** Binds the probe for a run; {@code null} leaves every case skipping. */
    public static void bind(LabWeavingProbe value) {
        probe = value;
    }

    public static boolean bound() {
        return probe != null;
    }

    public static List<AcceptanceCase> all() {
        List<AcceptanceCase> cases = new ArrayList<>();
        cases.add(c("W-ENV-01", WeavingAcceptanceCases::environmentDeliveries));
        cases.add(c("W-ENV-02", WeavingAcceptanceCases::responseContract));
        cases.add(c("W-ENV-03", WeavingAcceptanceCases::statusNotices));
        cases.add(c("W-SES-01", WeavingAcceptanceCases::managedConversation));
        cases.add(c("W-SES-02", WeavingAcceptanceCases::toolContinuation));
        cases.add(c("W-SES-03", WeavingAcceptanceCases::restartSession));
        cases.add(c("W-SES-04", WeavingAcceptanceCases::rejectMixedModes));
        cases.add(c("W-SES-05", WeavingAcceptanceCases::archiveGrowth));
        cases.add(c("W-REQ-01", WeavingAcceptanceCases::blockingSuccess));
        cases.add(c("W-REQ-02", WeavingAcceptanceCases::streamingSuccess));
        cases.add(c("W-REQ-03", WeavingAcceptanceCases::thinkingSeparate));
        cases.add(c("W-REQ-04", WeavingAcceptanceCases::sampling));
        cases.add(c("W-REQ-05", WeavingAcceptanceCases::reasoningTiers));
        cases.add(c("W-REQ-06", WeavingAcceptanceCases::truncation));
        cases.add(c("W-REQ-07", WeavingAcceptanceCases::toolTransport));
        cases.add(c("W-REQ-09", WeavingAcceptanceCases::authFailure));
        cases.add(c("W-REQ-10", WeavingAcceptanceCases::cancelBlocking));
        cases.add(c("W-REQ-11", WeavingAcceptanceCases::cancelStreaming));
        cases.add(c("W-REQ-12", WeavingAcceptanceCases::requestTimeout));
        cases.add(c("W-REQ-13", WeavingAcceptanceCases::concurrentCorrelation));
        cases.add(c("W-MATRIX-08", WeavingAcceptanceCases::protocolMatrix));
        cases.add(c("W-GEN-05", WeavingAcceptanceCases::geminiToolReplay));
        cases.add(fixtureCase("W-GEN-03", p -> "responses".equals(System.getProperty("tianshu.lab.acceptance.phase"))
                ? pass("W-GEN-03", WeavingSessionAcceptance.replayResponses(p)) : skip("W-GEN-03", "Requires Responses")));
        cases.add(fixtureCase("W-SVC-09", p -> pass("W-SVC-09", WeavingSessionAcceptance.service(p))));
        cases.add(fixtureCase("W-CON-05", p -> pass("W-CON-05", WeavingSessionAcceptance.measurements(p))));
        cases.add(fixtureCase("W-CON-04", p -> pass("W-CON-04", WeavingSessionAcceptance.byteLimits(p))));
        cases.add(fixtureCase("W-CON-06", p -> "recovery".equals(System.getenv("TIANSHU_LAB_SESSION_PHASE"))
                ? pass("W-CON-06", WeavingSessionAcceptance.recovery(p))
                : skip("W-CON-06", "Requires capacity=1 and idle=1 minute")));
        cases.add(fixtureCase("W-CNT-06", p -> {
            String phase = System.getenv("TIANSHU_LAB_MEDIA_PHASE");
            if (!List.of("write", "check").contains(phase == null ? "" : phase)) return skip("W-CNT-06", "Requires media write/check launches");
            return pass("W-CNT-06", WeavingSessionAcceptance.mediaRestart(p, phase.equals("check")));
        }));
        for (String id : WeavingContentAcceptance.CASES.keySet()) {
            cases.add(fixtureCase(id, p -> pass(id, WeavingContentAcceptance.verify(id, p, System.getProperty("tianshu.lab.acceptance.phase")))));
        }
        for (String id : WeavingProtocolAcceptance.CASES.keySet()) {
            if (id.equals("W-ERR-02") && "invalid-model".equals(System.getProperty("tianshu.lab.acceptance.phase"))) {
                cases.add(c(id, p -> {
                    if (!p.awaitModuleState(LlmRuntimeState.FAILED, CALL_TIMEOUT)) return fail(id, "Expected startup failure");
                    var state = p.status(CALL_TIMEOUT);
                    return !state.ready() && "tianshu.runtime.module.weaving.remote_incomplete".equals(state.failureMessage())
                            ? pass(id, "Invalid Gemini model: not ready; remote configuration failure")
                            : fail(id, "Unexpected startup status " + state.failureMessage());
                }));
            } else cases.add(fixtureCase(id, p -> pass(id, WeavingProtocolAcceptance.verify(id, p))));
        }
        cases.add(c("W-USG-01", WeavingAcceptanceCases::usagePrimitive));
        cases.add(c("W-CACHE-02", WeavingAcceptanceCases::perModeCache));
        cases.add(c("W-RAG-01", WeavingAcceptanceCases::registerLibrary));
        cases.add(c("W-RAG-02", WeavingAcceptanceCases::upsertEntry));
        cases.add(c("W-RAG-03", WeavingAcceptanceCases::patchEntry));
        cases.add(c("W-RAG-04", WeavingAcceptanceCases::deleteEntry));
        cases.add(c("W-RAG-05", WeavingAcceptanceCases::clearUid));
        cases.add(c("W-RAG-06", WeavingAcceptanceCases::unregisterLibrary));
        cases.add(c("W-RAG-07", WeavingAcceptanceCases::queryUid));
        cases.add(c("W-RAG-08", WeavingAcceptanceCases::searchUid));
        cases.add(c("W-RAG-09", WeavingAcceptanceCases::searchModid));
        cases.add(c("W-RAG-10", WeavingAcceptanceCases::searchTags));
        cases.add(c("W-RAG-11", WeavingAcceptanceCases::searchInlineContents));
        cases.add(c("W-RAG-12", WeavingAcceptanceCases::vectorAndLexical));
        cases.add(c("W-RAG-13", WeavingAcceptanceCases::inputBounds));
        cases.add(c("W-RAG-14", WeavingAcceptanceCases::diskAndRestart));
        cases.add(c("W-RAG-15", WeavingAcceptanceCases::parallelReadWrite));
        cases.add(c("W-RAG-16", WeavingAcceptanceCases::crossLibraryVectorReuse));
        cases.add(c("W-PRI-01", WeavingAcceptanceCases::tokenCount));
        cases.add(c("W-PRI-02", WeavingAcceptanceCases::embedSingle));
        cases.add(c("W-PRI-03", WeavingAcceptanceCases::embedBatchAndSwitches));
        cases.add(c("W-PRI-04", WeavingAcceptanceCases::embedUnavailable));
        cases.add(c("W-PRI-05", WeavingAcceptanceCases::statusQuery));
        cases.add(c("W-PRI-06", WeavingAcceptanceCases::unknownQueryType));
        cases.add(c("W-SVC-01", WeavingAcceptanceCases::moduleServiceControl));
        cases.add(c("W-SVC-02", WeavingAcceptanceCases::usageLedger));
        cases.add(c("W-SVC-04", WeavingAcceptanceCases::modelCatalog));
        cases.add(c("W-SVC-05", WeavingAcceptanceCases::modelAvailability));
        cases.add(c("W-SVC-06", WeavingAcceptanceCases::downloadControl));
        cases.add(c("W-SVC-07", WeavingAcceptanceCases::serviceChat));
        cases.add(c("W-SVC-08", WeavingAcceptanceCases::servicePrimitives));
        // Late on purpose: these switch the lane off and back on.
        cases.add(c("W-REQ-08", WeavingAcceptanceCases::emptyAndNotReady));
        cases.add(c("W-LIFE-01", WeavingAcceptanceCases::installationAndDiscovery));
        cases.add(c("W-LIFE-02", WeavingAcceptanceCases::restartCycles));
        cases.add(c("W-LIFE-03", WeavingAcceptanceCases::failureRecovery));
        cases.add(c("W-LIFE-04", WeavingAcceptanceCases::credentialMasking));
        cases.add(c("W-LIFE-05", WeavingAcceptanceCases::threadCleanup));
        cases.add(c("W-LIFE-06", WeavingAcceptanceCases::mainThreadResponsiveness));
        cases.add(c("W-LIFE-07", WeavingAcceptanceCases::memory));
        cases.add(c("W-LIFE-08", WeavingAcceptanceCases::loaderParity));
        return List.copyOf(cases);
    }

    // ---------------------------------------------------------------- case plumbing

    @FunctionalInterface
    private interface Body {
        AcceptanceOutcome run(LabWeavingProbe probe) throws Exception;
    }

    private static AcceptanceCase c(String id, Body body) {
        return AcceptanceCase.of(id, TITLES.getOrDefault(id, id), () -> {
            LabWeavingProbe boundProbe = probe;
            if (boundProbe == null) {
                return skip(id, "weaving is not installed on this side, so the probe has nothing to drive");
            }
            if (!boundProbe.capabilitiesInstalled()) {
                return fail(id, "module.weaving is bound but its public capability set is incomplete or ambiguous");
            }
            return body.run(boundProbe);
        });
    }

    private static AcceptanceCase fixtureCase(String id, Body body) {
        return c(id, p -> {
            if (!usesProtocolFixture()) return skip(id, "Requires the protocol acceptance fixture");
            return awaitCloud(p, CALL_TIMEOUT) ? body.run(p) : skip(id, NOT_READY);
        });
    }

    private static AcceptanceOutcome pass(String id, String detail) {
        return AcceptanceOutcome.pass(id, TITLES.getOrDefault(id, id), detail);
    }

    private static AcceptanceOutcome fail(String id, String detail) {
        return AcceptanceOutcome.fail(id, TITLES.getOrDefault(id, id), detail);
    }

    private static AcceptanceOutcome skip(String id, String reason) {
        return AcceptanceOutcome.skip(id, TITLES.getOrDefault(id, id), reason);
    }

    // ---------------------------------------------------------------- shared helpers

    private static LLMPromptRequestPayload prompt(String requestId, String text, boolean stream,
                                                  int maxTokens, boolean thinking, Integer tier,
                                                  LLMPromptRequestPayload.SamplingPayload sampling) {
        return new LLMPromptRequestPayload(
                requestId,
                List.of(LLMPromptRequestPayload.MessageItemPayload.user(text)),
                List.of(),
                null,
                stream,
                thinking,
                maxTokens,
                tier,
                sampling == null ? LLMPromptRequestPayload.SamplingPayload.empty() : sampling);
    }

    private static LLMPromptRequestPayload simplePrompt(String requestId, boolean stream) {
        // Reasoning models spend completion tokens before any visible text; a 64-token cap left
        // deepseek-flash's answer empty and made the blocking/streaming rows fail on their own budget.
        return prompt(requestId, "用一句中文回答：你正在接受验收。", stream, 512, false, null, null);
    }

    private static LLMPromptResultPayload promptResult(LabWeavingProbe p, LLMPromptRequestPayload payload)
            throws InterruptedException {
        return p.advancedPrompt(payload, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
    }

    private static LLMCacheManageResultPayload cache(LabWeavingProbe p, LLMCacheManagePayload payload)
            throws InterruptedException {
        return p.cache(payload, CALL_TIMEOUT).first(LLMCacheManageResultPayload.class);
    }

    private static LLMPrimitiveResultPayload primitive(LabWeavingProbe p, LLMPrimitiveQueryPayload payload)
            throws InterruptedException {
        return p.primitive(payload, CALL_TIMEOUT).first(LLMPrimitiveResultPayload.class);
    }

    private static LLMRuntimeSnapshotPayload runtimeStatus(LabWeavingProbe p) throws InterruptedException {
        return p.status(10_000L);
    }

    private static boolean cloudReady(LabWeavingProbe p) {
        try {
            return runtimeStatus(p).ready();
        } catch (Exception notReady) {
            return false;
        }
    }

    /**
     * Waits for the lane before a case that is run on its own.
     *
     * <p>A full suite reaches the W- rows minutes after the world loads; a targeted run
     * ({@code tianshuLabCases}) can arrive seconds after it, while the lane is still STARTING.
     * Sending then reports {@code LLM_SERVICE_NOT_READY}, which is not what the row is about.</p>
     */
    private static boolean awaitCloud(LabWeavingProbe p, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (cloudReady(p)) {
                return true;
            }
            // Only a lane that is still coming up is worth waiting for. One that is disabled, stopped, failed or not
            // registered at all never becomes ready, and sitting out the full timeout for each of those rows turned
            // one pass into twelve minutes of sleeping on a machine that has no endpoint configured.
            if (!starting(p)) {
                return false;
            }
            Thread.sleep(500L);
        }
        return cloudReady(p);
    }

    /** Whether the lane is on its way up, read from the already-cached snapshot rather than another round trip. */
    private static boolean starting(LabWeavingProbe p) {
        try {
            return p.moduleSnapshot().state() == LlmRuntimeState.STARTING;
        } catch (Exception unavailable) {
            return false;
        }
    }

    private static boolean embeddingAvailable(LabWeavingProbe p) {
        try {
            return runtimeStatus(p).embeddingAvailable();
        } catch (Exception unavailable) {
            return false;
        }
    }

    /**
     * Waits for the vector lane, which loads on a delayed queue after world entry.
     *
     * <p>Reading STATUS once straight after the world comes up would report "unavailable" for the few
     * seconds a 600 MB GGUF needs, and the positive RAG/EMBED rows would then skip on a machine that has
     * the model. Waiting is the honest reading of "is there a vector lane".</p>
     */
    private static boolean awaitEmbedding(LabWeavingProbe p, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (embeddingAvailable(p)) {
                return true;
            }
            // Same rule as the cloud lane: a vector lane that has not started loading will not appear while this
            // waits either, so only a lane that is still coming up is worth the clock.
            if (!starting(p)) {
                return false;
            }
            Thread.sleep(1_000L);
        }
        return embeddingAvailable(p);
    }

    private static String newUid(String label) {
        return "lab.acc." + label + "." + System.nanoTime();
    }

    private static void cleanup(LabWeavingProbe p, String uid) {
        try {
            cache(p, LLMCacheManagePayload.clearUid(uid));
            cache(p, LLMCacheManagePayload.unregisterLibrary(uid));
        } catch (Exception ignored) {
            // Best effort; the next run uses a fresh uid.
        }
    }

    /**
     * Writes one entry, supplying a vector when the caller did not.
     *
     * <p>A content-only write is only valid while a vector lane is up: without one the module refuses it
     * with {@code EMBEDDING_NOT_READY}, which is its documented behaviour. The acceptance plan's RAG rows
     * still have to run in both installations, so the probe asks its own embedding primitive for a vector
     * and falls back to a pre-vector write — the supported degraded path — when there is none.</p>
     */
    private static LLMCacheManageResultPayload upsert(LabWeavingProbe p, String uid, String entryId,
                                                      String content, float[] vector) {
        float[] effective = vector != null && vector.length > 0 ? vector : null;
        if (effective == null) {
            effective = embeddingAvailable(p) ? embedding(p, content) : null;
        }
        if (effective == null || effective.length == 0) {
            effective = new float[]{1.0F, 0.0F, 0.0F, 0.0F};
        }
        try {
            return cache(p, LLMCacheManagePayload.upsertEntry(uid, entryId, content, effective));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static float[] embedding(LabWeavingProbe p, String text) {
        try {
            LLMPrimitiveResultPayload result = primitive(p, LLMPrimitiveQueryPayload.embed(
                    "lab.embed." + System.nanoTime(), List.of(text), true, true));
            if (result != null && result.embedResults().size() == 1) {
                float[] vector = result.embedResults().get(0).vector();
                return vector.length == 0 ? null : vector;
            }
        } catch (Exception ignored) {
            // Reported by the case that needed it.
        }
        return null;
    }

    private static int hitCount(LLMCacheManageResultPayload result) {
        int count = 0;
        for (LLMCacheManageResultPayload.HitGroupPayload group : result.hits()) {
            count += group.entries().size();
        }
        return count;
    }

    private static boolean hitsContain(LLMCacheManageResultPayload result, String fragment) {
        for (LLMCacheManageResultPayload.HitGroupPayload group : result.hits()) {
            for (LLMCacheManageResultPayload.HitEntryPayload entry : group.entries()) {
                if (entry.content().contains(fragment)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<String> hitUids(LLMCacheManageResultPayload result) {
        List<String> uids = new ArrayList<>();
        for (LLMCacheManageResultPayload.HitGroupPayload group : result.hits()) {
            uids.add(group.uid());
        }
        return uids;
    }

    private static int countThreads(String fragment) {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && thread.getName().contains(fragment)) {
                count++;
            }
        }
        return count;
    }

    private static void watchStatusOnce(LabWeavingProbe p) {
        if (STATUS_WATCH.compareAndSet(false, true)) {
            p.watchModuleStatus(STATUSES);
        }
    }

    private static boolean scoresDescending(LLMCacheManageResultPayload result) {
        for (LLMCacheManageResultPayload.HitGroupPayload group : result.hits()) {
            double previous = Double.MAX_VALUE;
            for (LLMCacheManageResultPayload.HitEntryPayload entry : group.entries()) {
                if (entry.score() > previous + 1e-9) {
                    return false;
                }
                previous = entry.score();
            }
        }
        return true;
    }

    private static Map<String, String> titles() {
        Map<String, String> titles = new LinkedHashMap<>();
        titles.put("W-ENV-01", "the capabilities accept their declared packet types, and the centre rejects a bad payload");
        titles.put("W-ENV-02", "each capability answers with its own response type, correlated to the request");
        titles.put("W-ENV-03", "weaving publishes its lifecycle notices on MODULE.STATUS");
        titles.put("W-SES-01", "managed conversation resumes with committed history and prompt usage");
        titles.put("W-SES-02", "both request modes can continue a tool call");
        titles.put("W-SES-03", "a second process can resume a saved session");
        titles.put("W-SES-04", "each generation capability validates its own input");
        titles.put("W-SES-05", "a committed turn appends to the journal and appears in usage");
        titles.put("W-REQ-01", "a blocking prompt completes with the same requestId, text and readable usage");
        titles.put("W-REQ-02", "a streaming prompt returns index-ordered chunks, a terminal frame and a terminal result");
        titles.put("W-REQ-03", "thinking content travels on its own channel and never enters the visible text");
        titles.put("W-REQ-04", "legal sampling values are accepted and out-of-range values are dropped before sending");
        titles.put("W-REQ-05", "the reasoning ladder reported by STATUS accepts its own tiers");
        titles.put("W-REQ-06", "a provider length stop is reported as COMPLETED with truncated=true");
        titles.put("W-REQ-07", "a tool catalogue is transported and the answer stays usable");
        titles.put("W-REQ-08", "an empty message list and a stopped lane are refused with their own codes");
        titles.put("W-REQ-09", "a rejected credential is reported without leaking it");
        titles.put("W-REQ-10", "cancelling a blocking request ends it as CANCELLED");
        titles.put("W-REQ-11", "cancelling a streaming request ends frame and result as CANCELLED");
        titles.put("W-REQ-12", "an unanswered provider becomes a timeout failure");
        titles.put("W-REQ-13", "concurrent requests keep their own text, usage and terminal state");
        titles.put("W-MATRIX-08", "the active protocol carries base/advanced, blocking/streaming and capture on/off");
        titles.put("W-GEN-05", "Gemini replays parallel tool results with provider and local ids");
        titles.put("W-GEN-03", "Responses replays parallel calls, outputs and encrypted reasoning");
        titles.put("W-SVC-09", "the Java service surface retains sessions, callbacks and measurements");
        titles.put("W-CON-05", "context usage distinguishes measured, zero and unknown input");
        titles.put("W-CON-04", "byte limits admit exact records and roll back oversized turns");
        titles.put("W-CON-06", "isolated sessions recover from contention, expiration and storage errors");
        titles.put("W-CNT-06", "media survives process restart and session continuation");
        titles.putAll(WeavingContentAcceptance.CASES);
        titles.putAll(WeavingProtocolAcceptance.CASES);
        titles.put("W-USG-01", "the USAGE primitive reports the source counter and moves with a request");
        titles.put("W-CACHE-02", "base and advanced modes both reuse the provider prompt cache");
        titles.put("W-RAG-01", "a library registers, updates and is discoverable by uid, modid and tags");
        titles.put("W-RAG-02", "an entry upserts with and without a vector, following embedding availability");
        titles.put("W-RAG-03", "PATCH updates only the named fields and keeps the others");
        titles.put("W-RAG-04", "DELETE removes the hit and repeating it stays a success without the entry");
        titles.put("W-RAG-05", "CLEAR_UID empties one library and leaves the others alone");
        titles.put("W-RAG-06", "UNREGISTER_LIBRARY removes the library from shared discovery");
        titles.put("W-RAG-07", "QUERY_UID distinguishes an empty uid from an unregistered one");
        titles.put("W-RAG-08", "SEARCH_UID orders by score, honours topK and answers an empty query with nothing");
        titles.put("W-RAG-09", "SEARCH_MODID finds shared libraries and never a private one");
        titles.put("W-RAG-10", "SEARCH_TAGS respects tag intersection, visibility and privacy");
        titles.put("W-RAG-11", "SEARCH_INLINE_CONTENTS answers without registering or persisting anything");
        titles.put("W-RAG-12", "vector search and its lexical fallback both answer, and a bad vector does not poison the store");
        titles.put("W-RAG-13", "out-of-range input gets a controlled failure and leaves no partial write");
        titles.put("W-RAG-14", "an entry survives a restart and a damaged file does not take the library with it");
        titles.put("W-RAG-15", "parallel reads and writes on separate uids all finish without cross-talk");
        titles.put("W-RAG-16", "a shared search over two libraries generates the query vector once");
        titles.put("W-PRI-01", "TOKEN_COUNT answers for text, messages, both and neither");
        titles.put("W-PRI-02", "EMBED answers one text with the vector length it declares");
        titles.put("W-PRI-03", "EMBED batch keeps order and the two field switches stay independent");
        titles.put("W-PRI-04", "EMBED without a vector model reports LLM_EMBEDDING_UNAVAILABLE");
        titles.put("W-PRI-05", "STATUS reports readiness, budget, embedding and the reasoning ladder");
        titles.put("W-PRI-06", "an unknown query type is a business failure, not a stuck envelope");
        titles.put("W-SVC-01", "LlmModuleService loads, unloads and reports its snapshot");
        titles.put("W-SVC-02", "the usage ledger counts a served request per sourceId");
        titles.put("W-SVC-04", "a model-list request answers exactly once, even when it fails");
        titles.put("W-SVC-05", "the embedding model is resolvable, installable and refreshable asynchronously");
        titles.put("W-SVC-06", "download state is idle and stop() is safe when nothing is downloading");
        titles.put("W-SVC-07", "LLMService chats and streams through the registry instance");
        titles.put("W-SVC-08", "LLMService answers the primitive responses the protocol answers");
        titles.put("W-LIFE-01", "the weaving capabilities and services are present, and the runtime service withdraws on stop");
        titles.put("W-LIFE-02", "repeated stop and start keeps the lane answering");
        titles.put("W-LIFE-03", "a stopped endpoint fails the request and a restored one succeeds again");
        titles.put("W-LIFE-04", "no credential appears in status, snapshot or service text");
        titles.put("W-LIFE-05", "weaving's own worker threads are gone after the lane stops");
        titles.put("W-LIFE-06", "requests and refreshes do not block the game thread");
        titles.put("W-LIFE-07", "memory is recorded before, during and after a request");
        titles.put("W-LIFE-08", "each loader is checked separately and no result is inherited");
        return titles;
    }

    // ---------------------------------------------------------------- W-ENV

    private static AcceptanceOutcome managedConversation(LabWeavingProbe p) throws Exception {
        String id = "W-SES-01";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String session = p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null),
                CALL_TIMEOUT).sessionId();
        try {
            var first = prompt(newUid("session.first"), "ping", false, 512, true, null, null).inSession(session);
            var reply = p.sessionPrompt(first, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
            if (reply == null || !reply.isCompleted()) {
                return fail(id, "First turn failed: " + (reply == null ? "timeout" : reply.errorCode()));
            }
            p.session(new LLMSessionPayload(LLMSessionPayload.Action.CLOSE, session, null), CALL_TIMEOUT);
            var saved = p.session(new LLMSessionPayload(LLMSessionPayload.Action.READ, session, null), CALL_TIMEOUT);
            var peerRead = p.sessionAs(OTHER_SESSION_OWNER, new LLMSessionPayload(LLMSessionPayload.Action.READ, session, null), CALL_TIMEOUT);
            if (!"LLM_SESSION_NOT_FOUND".equals(peerRead.errorCode())) return fail(id, "Peer could read the session");
            var restored = p.session(new LLMSessionPayload(LLMSessionPayload.Action.RESUME, session, null), CALL_TIMEOUT);
            if (!saved.messages().equals(List.of(first.messages().get(0), reply.assistantMessage()))
                    || !restored.messages().equals(saved.messages())) {
                return fail(id, "Closed or resumed history differs from the first turn");
            }
            var second = simplePrompt(newUid("session.second"), true).inSession(session);
            var call = p.sessionPrompt(second, PROMPT_TIMEOUT);
            var result = call.first(LLMPromptResultPayload.class);
            if (result == null || !result.isCompleted() || call.terminalChunk() == null || !call.allAnswerTheRequest()) {
                return fail(id, "Resumed turn did not finish its stream");
            }
            var status = p.session(new LLMSessionPayload(LLMSessionPayload.Action.STATUS, session, null), CALL_TIMEOUT);
            var usage = status.contextUsage();
            if (usage == null || usage.messageCount() != 4 || usage.estimatedPromptTokens() <= 0) {
                return fail(id, "Missing context usage after two turns");
            }
            var measured = usage.lastRequest();
            if (result.usage().promptTokensReported() != (measured != null)
                    || (measured != null && measured.promptTokens() != result.usage().promptTokens())) {
                return fail(id, "Session measurement differs from provider usage");
            }
            return pass(id, "Two turns, restored history, stream completion and session usage verified");
        } finally {
            session(p, LLMSessionPayload.Action.DELETE, session);
        }
    }

    private static final String OTHER_SESSION_OWNER = "module.lab.peer";

    private static LLMSessionResultPayload session(LabWeavingProbe p, LLMSessionPayload.Action action, String id)
            throws InterruptedException {
        return p.session(new LLMSessionPayload(action, id, null), CALL_TIMEOUT);
    }

    private static AcceptanceOutcome rejectMixedModes(LabWeavingProbe p) throws Exception {
        String id = "W-SES-04";
        if (!cloudReady(p)) return skip(id, NOT_READY);
        var base = simplePrompt(id, false);
        var tools = List.of(LLMToolSpecPayload.noArguments("lab_probe_tool", ""));
        var badTools = new LLMPromptRequestPayload(id, base.messages(), tools, null, false, false, 8, null, null, id);
        var noId = p.sessionPrompt(base, CALL_TIMEOUT).first(LLMPromptResultPayload.class);
        var redefine = p.sessionPrompt(badTools, CALL_TIMEOUT).first(LLMPromptResultPayload.class);
        var mixed = p.advancedPrompt(base.inSession(id), CALL_TIMEOUT).first(LLMPromptResultPayload.class);
        return noId != null && redefine != null && mixed != null && "LLM_SESSION_ID_REQUIRED".equals(noId.errorCode())
                && "LLM_SESSION_TOOLS_ON_CREATE".equals(redefine.errorCode()) && "LLM_ADVANCED_SESSION_ID".equals(mixed.errorCode())
                ? pass(id, "All three malformed requests received the expected terminal errors")
                : fail(id, "Wrong or missing terminal error");
    }

    private static AcceptanceOutcome archiveGrowth(LabWeavingProbe p) throws Exception {
        String id = "W-SES-05";
        if (!cloudReady(p)) return skip(id, NOT_READY);
        var tools = List.of(LLMToolSpecPayload.noArguments("lab_probe_tool", ""));
        String key = p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null, tools), CALL_TIMEOUT).sessionId();
        try {
            var item = session(p, LLMSessionPayload.Action.LIST, null).sessions().stream()
                    .filter(e -> key.equals(e.sessionId())).findFirst().orElseThrow();
            var peerList = p.sessionAs(OTHER_SESSION_OWNER, new LLMSessionPayload(LLMSessionPayload.Action.LIST, null, null), CALL_TIMEOUT);
            var peerDelete = p.sessionAs(OTHER_SESSION_OWNER, new LLMSessionPayload(LLMSessionPayload.Action.DELETE, key, null), CALL_TIMEOUT);
            if (peerList.errorCode() != null || peerList.sessions().stream().anyMatch(e -> key.equals(e.sessionId()))
                    || !"LLM_SESSION_NOT_FOUND".equals(peerDelete.errorCode())) {
                return fail(id, "Archive isolation failed");
            }
            var base = p.archiveFolder().resolve(item.creationDate() + "_" + key + ".json");
            var journal = base.resolveSibling(item.creationDate() + "_" + key + ".jsonl");
            var initial = java.nio.file.Files.readString(base);
            var request = prompt(id, "ping", false, 64, false, null, null).inSession(key);
            var first = p.sessionPrompt(request, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
            if (first == null || !first.isCompleted()) return fail(id, "First turn failed");
            var prefix = java.nio.file.Files.readAllLines(journal);
            var next = prompt(newUid(id), "continue", false, 64, false, null, null).inSession(key);
            var second = p.sessionPrompt(next, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
            if (second == null || !second.isCompleted()) return fail(id, "Second turn failed");
            session(p, LLMSessionPayload.Action.CLOSE, key);
            var status = session(p, LLMSessionPayload.Action.STATUS, key);
            var lines = java.nio.file.Files.readAllLines(journal);
            var usage = status.contextUsage();
            return status.messages().isEmpty() && usage != null && usage.messageCount() == 4
                    && (usage.contextWindowTokens() > 0
                        ? java.util.Objects.equals(usage.remainingPromptTokens(), Math.max(0, usage.promptBudgetTokens() - usage.estimatedPromptTokens()))
                        : usage.remainingPromptTokens() == null)
                    && prefix.size() == 1 && lines.size() == 2 && lines.get(0).equals(prefix.get(0))
                    && java.nio.file.Files.readString(base).equals(initial)
                    ? pass(id, "The initial snapshot and first journal record survived the second append")
                    : fail(id, "Archive or status differs from the committed turns");
        } finally {
            session(p, LLMSessionPayload.Action.DELETE, key);
        }
    }

    private static AcceptanceOutcome restartSession(LabWeavingProbe p) throws Exception {
        String id = "W-SES-03";
        String phase = System.getProperty("tianshu.lab.acceptance.phase", "");
        if (!"write".equals(phase) && !"check".equals(phase)) return skip(id, "Requires write and check in separate launches");
        if (!cloudReady(p)) return skip(id, NOT_READY);
        var marker = java.nio.file.Path.of("tianshu-lab", "weaving-session-restart.txt");
        if ("write".equals(phase)) {
            if (java.nio.file.Files.exists(marker)) {
                return fail(id, "A write phase is already pending; run the check phase first");
            }
            var tools = List.of(LLMToolSpecPayload.noArguments("lab_probe_tool", ""));
            String key = p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, id, tools), CALL_TIMEOUT).sessionId();
            var request = prompt(id, "ping", false, 64, false, null, null).inSession(key);
            var first = p.sessionPrompt(request, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
            if (first == null || !first.isCompleted()) {
                session(p, LLMSessionPayload.Action.DELETE, key);
                return fail(id, "Initial turn failed");
            }
            java.nio.file.Files.createDirectories(marker.getParent());
            java.nio.file.Files.writeString(marker, key + "\n" + ProcessHandle.current().pid());
            return pass(id, "Write phase completed; check phase requires a new game process");
        }
        var saved = java.nio.file.Files.readAllLines(marker);
        if (saved.size() != 2 || Long.toString(ProcessHandle.current().pid()).equals(saved.get(1))) {
            return fail(id, "Check phase requires a new process and the write-phase record");
        }
        String key = saved.get(0);
        var read = session(p, LLMSessionPayload.Action.READ, key);
        var peer = p.sessionAs(OTHER_SESSION_OWNER, new LLMSessionPayload(LLMSessionPayload.Action.RESUME, key, null), CALL_TIMEOUT);
        if (!"LLM_SESSION_NOT_FOUND".equals(peer.errorCode())) return fail(id, "Peer could resume the session");
        var restored = session(p, LLMSessionPayload.Action.RESUME, key);
        if (!restored.messages().equals(read.messages()) || restored.messages().size() != 3 || !id.equals(restored.messages().get(0).content())) return fail(id, "History mismatch");
        var reply = p.sessionPrompt(prompt(id, "continue", false, 64, false, null, null).inSession(key), PROMPT_TIMEOUT)
                .first(LLMPromptResultPayload.class);
        if (reply == null || !reply.isCompleted()) return fail(id, "Resumed turn failed");
        session(p, LLMSessionPayload.Action.DELETE, key);
        java.nio.file.Files.delete(marker);
        return pass(id, "A different game process restored and continued the write-phase session");
    }

    private static AcceptanceOutcome toolContinuation(LabWeavingProbe p) throws Exception {
        String id = "W-SES-02";
        if (!cloudReady(p)) return skip(id, NOT_READY);
        var tools = List.of(LLMToolSpecPayload.noArguments("lab_probe_tool", ""));
        for (boolean managed : List.of(true, false)) {
            String key = managed ? p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null, tools), CALL_TIMEOUT).sessionId() : null;
            try {
                var user = LLMPromptRequestPayload.MessageItemPayload.user("lab_probe_tool");
                var request = new LLMPromptRequestPayload(id, List.of(user), managed ? List.of() : tools,
                        "required", true, !managed, 256, null, null, key);
                var call = managed ? p.sessionPrompt(request, PROMPT_TIMEOUT) : p.advancedPrompt(request, PROMPT_TIMEOUT);
                var first = call.first(LLMPromptResultPayload.class);
                if (first == null || !first.isCompleted()) return fail(id, "Tool request failed");
                if (first.toolCalls().isEmpty()) return skip(id, "Endpoint produced no tool call; use a controlled tool-capable endpoint");
                if (managed && (!first.thinkingContent().isEmpty() || call.orderedChunks().stream().anyMatch(c -> !c.thinkingContent().isEmpty()))) {
                    return fail(id, "Unexpected thinking content");
                }
                var history = new ArrayList<LLMPromptRequestPayload.MessageItemPayload>();
                if (!managed) {
                    history.add(user);
                    history.add(first.assistantMessage());
                }
                for (var tool : first.toolCalls()) {
                    if (!"lab_probe_tool".equals(tool.name()) || tool.id().isBlank()) return fail(id, "Invalid tool call");
                    history.add(LLMPromptRequestPayload.MessageItemPayload.toolResult(tool.id(), "ok"));
                }
                var next = new LLMPromptRequestPayload(newUid(id), history, managed ? List.of() : tools,
                        "none", false, true, 256, null, null, key);
                var done = (managed ? p.sessionPrompt(next, PROMPT_TIMEOUT) : p.advancedPrompt(next, PROMPT_TIMEOUT))
                        .first(LLMPromptResultPayload.class);
                if (done == null || !done.isCompleted() || !done.toolCalls().isEmpty()) return fail(id, "Tool continuation failed");
            } finally {
                if (managed) session(p, LLMSessionPayload.Action.DELETE, key);
            }
        }
        return pass(id, "Both modes completed the tool continuation");
    }

    private static AcceptanceOutcome environmentDeliveries(LabWeavingProbe p) throws Exception {
        String id = "W-ENV-01";
        String uid = newUid("env");
        List<String> notes = new ArrayList<>();
        int delivered = 0;
        for (boolean command : new boolean[]{false, true}) {
            delivered += deliver(p, LlmCapabilities.LLM_REQUEST, "LLM_PROMPT_REQUEST",
                    LLMPromptRequestPayload.EMPTY, "LLM_PROMPT_RESULT", LLMPromptResultPayload.class, command, notes);
            delivered += deliver(p, LlmCapabilities.LLM_REQUEST_ADVANCED, "LLM_PROMPT_REQUEST",
                    prompt("lab.env." + System.nanoTime(), "ping", false, 8, false, null, null),
                    "LLM_PROMPT_RESULT", LLMPromptResultPayload.class, command, notes);
            delivered += deliver(p, LlmCapabilities.LLM_CACHE_MANAGE, "LLM_CACHE_MANAGE",
                    LLMCacheManagePayload.queryUid(uid),
                    "LLM_CACHE_MANAGE_RESULT", LLMCacheManageResultPayload.class, command, notes);
            delivered += deliver(p, LlmCapabilities.LLM_PRIMITIVE_QUERY, "LLM_PRIMITIVE_QUERY",
                    LLMPrimitiveQueryPayload.tokenCount("lab.env.tokens." + System.nanoTime(), "hello", List.of()),
                    "LLM_PRIMITIVE_RESULT", LLMPrimitiveResultPayload.class, command, notes);
        }
        delivered += deliver(p, LlmCapabilities.LLM_SESSION, "LLM_SESSION",
                new LLMSessionPayload(LLMSessionPayload.Action.READ, null, null),
                "LLM_SESSION_RESULT", LLMSessionResultPayload.class, false, notes);
        LabWeavingProbe.Pending wrong = p.prepare(LlmCapabilities.LLM_REQUEST, "LLM_CACHE_MANAGE",
                LLMCacheManagePayload.queryUid(uid));
        wrong.expect("LLM_CACHE_MANAGE_RESULT", LLMCacheManageResultPayload.class);
        wrong.submit();
        boolean rejected;
        try {
            rejected = !wrong.awaitPayload(LLMCacheManageResultPayload.class, 2_000L);
        } finally {
            wrong.close();
        }
        boolean readyForRecovery = cloudReady(p);
        LLMPromptResultPayload recovered = null;
        if (readyForRecovery) {
            recovered = promptResult(p, prompt("lab.env.recover." + System.nanoTime(),
                    "回答一个字：好", false, 8, false, null, null));
        }
        boolean recoveredOk = !readyForRecovery || recovered != null && recovered.isCompleted();
        if (delivered == 9 && rejected && recoveredOk) {
            return pass(id, "9/9 deliveries answered from module.weaving with matching parent ids; a mismatched "
                    + "payload type was refused by the centre and the lane recovered"
                    + (recovered == null ? " (recovery skipped: lane not ready)" : ""));
        }
        return fail(id, "delivered=" + delivered + "/9 rejectedBadPayload=" + rejected
                + " recoveryOk=" + recoveredOk + " notes=" + notes);
    }

    private static int deliver(LabWeavingProbe p, String capability, String payloadType, ITianshuPayload payload,
                               String responseType, Class<? extends ITianshuPayload> responseClass,
                               boolean command, List<String> notes) throws InterruptedException {
        LabWeavingProbe.Pending pending = p.prepare(capability, payloadType, payload, command);
        pending.expect(responseType, responseClass);
        pending.submit();
        try {
            boolean arrived = pending.awaitPayload(responseClass, CALL_TIMEOUT);
            LabWeavingProbe.Call call = pending.snapshot();
            if (!arrived) {
                notes.add((command ? "COMMAND " : "REQUEST ") + capability + ": no response");
                return 0;
            }
            if (!call.allAnswerTheRequest() || !call.allFromWeaving()) {
                notes.add((command ? "COMMAND " : "REQUEST ") + capability + ": source/parent mismatch");
                return 0;
            }
            return 1;
        } finally {
            pending.close();
        }
    }

    private static AcceptanceOutcome responseContract(LabWeavingProbe p) throws Exception {
        String id = "W-ENV-02";
        String uid = newUid("contract");
        LLMPromptRequestPayload blocking = prompt("lab.env02.a." + System.nanoTime(), "回答一个字：好",
                false, 16, false, null, null);
        LLMPromptRequestPayload streaming = prompt("lab.env02.b." + System.nanoTime(), "数到三",
                true, 32, false, null, null);
        LabWeavingProbe.Pending a = p.advancedPromptAsync(blocking);
        LabWeavingProbe.Pending b = p.advancedPromptAsync(streaming);
        try {
            boolean aDone = a.awaitPayload(LLMPromptResultPayload.class, PROMPT_TIMEOUT);
            boolean bDone = b.awaitPayload(LLMPromptResultPayload.class, PROMPT_TIMEOUT);
            if (!aDone || !bDone) {
                return fail(id, "concurrent blocking/streaming did not both terminate: " + aDone + "/" + bDone);
            }
            if (!b.await(envelope -> envelope.payload() instanceof LLMPromptStreamChunkPayload chunk
                    && chunk.finished(), 15_000L)) {
                return fail(id, "the streaming request produced no terminal frame");
            }
            LabWeavingProbe.Call aCall = a.snapshot();
            LabWeavingProbe.Call bCall = b.snapshot();
            LLMPromptResultPayload aResult = aCall.first(LLMPromptResultPayload.class);
            LLMPromptResultPayload bResult = bCall.first(LLMPromptResultPayload.class);
            LLMPromptStreamChunkPayload end = bCall.terminalChunk();
            LLMCacheManageResultPayload cacheResult = cache(p, LLMCacheManagePayload.queryUid(uid));
            LLMPrimitiveResultPayload primitiveResult = primitive(p,
                    LLMPrimitiveQueryPayload.status("lab.env02.status." + System.nanoTime()));
            boolean ok = aResult != null && bResult != null && end != null
                    && aCall.allAnswerTheRequest() && bCall.allAnswerTheRequest()
                    && aCall.allFromWeaving() && bCall.allFromWeaving()
                    && cacheResult != null && primitiveResult != null
                    && blocking.requestId().equals(aResult.requestId())
                    && streaming.requestId().equals(bResult.requestId());
            if (ok) {
                return pass(id, "blocking -> LLM_PROMPT_RESULT, streaming -> " + bCall.orderedChunks().size()
                        + " chunk(s) + terminal frame + result, cache -> LLM_CACHE_MANAGE_RESULT, primitive -> "
                        + "LLM_PRIMITIVE_RESULT; all correlated to their request envelope and requestId");
            }
            return fail(id, "blocking=" + (aResult != null) + " streaming=" + (bResult != null)
                    + " endFrame=" + (end != null) + " cache=" + (cacheResult != null)
                    + " primitive=" + (primitiveResult != null));
        } finally {
            a.close();
            b.close();
        }
    }

    private static AcceptanceOutcome statusNotices(LabWeavingProbe p) throws Exception {
        String id = "W-ENV-03";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        Optional<LlmModuleService> service = p.moduleService();
        if (service.isEmpty()) {
            return skip(id, "LlmModuleService is not in the registry, so the lane cannot be cycled from here");
        }
        watchStatusOnce(p);
        STATUSES.clear();
        LlmModuleService module = service.get();
        module.unload();
        boolean stopped = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
        module.load();
        boolean running = p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        Thread.sleep(500L);
        List<String> types = new ArrayList<>();
        boolean readyNotice = false;
        for (ModuleStatus status : STATUSES) {
            types.add(status.statusType());
            if ("runtime.ready".equals(status.statusType()) || status.messageKey().contains("ready")) {
                readyNotice = true;
            }
        }
        String presence = com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts
                .find(com.rheinmetal.tianshu.api.assembly.InstalledMods.class)
                .orElseGet(com.rheinmetal.tianshu.api.assembly.InstalledMods::none)
                .isLoaded("tianshu_presence") ? "presence installed" : "presence absent";
        if (stopped && running && !STATUSES.isEmpty() && readyNotice) {
            return pass(id, "stop/start observed " + STATUSES.size() + " notice(s) " + types + "; " + presence);
        }
        return fail(id, "stopped=" + stopped + " running=" + running + " notices=" + types + "; " + presence);
    }

    // ---------------------------------------------------------------- W-REQ

    /**
     * The active protocol must carry every entry/stream/capture combination with the same contract.
     *
     * <p>Protocol choice is endpoint configuration, not a request field: one run exercises eight
     * combinations against whichever protocol the launch was configured with. Responses and Gemini
     * are re-run with their own configuration, so the row is protocol-agnostic on purpose.</p>
     */
    private static AcceptanceOutcome protocolMatrix(LabWeavingProbe p) throws Exception {
        String id = "W-MATRIX-08";
        if (!awaitCloud(p, 30_000L)) {
            return skip(id, NOT_READY);
        }
        List<String> problems = new ArrayList<>();
        List<String> checked = new ArrayList<>();
        boolean controlled = usesProtocolFixture();
        for (boolean managed : new boolean[]{true, false}) {
            for (boolean stream : new boolean[]{false, true}) {
                for (boolean capture : new boolean[]{false, true}) {
                    String label = (managed ? "base" : "advanced") + "/" + (stream ? "stream" : "block")
                            + "/capture=" + capture;
                    String sessionId = null;
                    LabWeavingProbe.Call call;
                    var payload = prompt(newUid("lab.matrix"), "请用一句话回答：验收矩阵。", stream, 256, capture, null, null);
                    if (managed) {
                        var created = p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null),
                                CALL_TIMEOUT);
                        sessionId = created.sessionId();
                        if (sessionId == null || sessionId.isBlank()) {
                            problems.add(label + " -> CREATE returned no session");
                            continue;
                        }
                    }
                    try {
                        call = managed ? p.sessionPrompt(payload.inSession(sessionId), PROMPT_TIMEOUT)
                                : p.advancedPrompt(payload, PROMPT_TIMEOUT);
                        var result = call.first(LLMPromptResultPayload.class);
                        if (result == null || !result.isCompleted() || result.text().isBlank()) {
                            problems.add(label + " -> " + (result == null ? "no result"
                                    : result.status() + " " + result.errorCode()));
                            continue;
                        }
                        if (!call.allAnswerTheRequest() || !call.allFromWeaving()
                                || !payload.requestId().equals(result.requestId()) || call.payloads(LLMPromptResultPayload.class).size() != 1) {
                            problems.add(label + " -> response correlation mismatch");
                            continue;
                        }
                        if (controlled && (!"matrix-text".equals(result.text()) || !(capture ? "matrix-thought" : "").equals(result.thinkingContent())
                                || result.usage().promptTokens() != 10 || result.usage().outputTokens() != 3)) {
                            problems.add(label + " -> fixture text, thought or token count mismatch");
                            continue;
                        }
                        if (!capture && !result.thinkingContent().isEmpty()) {
                            problems.add(label + " -> thinking present while capture is off");
                            continue;
                        }
                        if (stream) {
                            var end = call.terminalChunk();
                            long finished = call.orderedChunks().stream()
                                    .filter(LLMPromptStreamChunkPayload::finished).count();
                            var chunks = call.orderedChunks();
                            var text = new StringBuilder();
                            var thought = new StringBuilder();
                            for (var chunk : chunks) {
                                text.append(chunk.text());
                                thought.append(chunk.thinkingContent());
                            }
                            if (end == null || finished != 1 || !end.equals(chunks.getLast()) || !end.text().isEmpty()
                                    || !end.thinkingContent().isEmpty()
                                    || !result.status().equals(end.finishType())
                                    || !end.usage().equals(result.usage()) || !result.text().contentEquals(text)
                                    || !result.thinkingContent().contentEquals(thought)
                                    || chunks.stream().anyMatch(chunk -> !payload.requestId().equals(chunk.requestId()))) {
                                problems.add(label + " -> stream frame mismatch");
                                continue;
                            }
                        } else if (!call.orderedChunks().isEmpty()) {
                            problems.add(label + " -> blocking request produced a terminal frame");
                            continue;
                        }
                        checked.add(label + " " + payload.requestId());
                    } finally {
                        if (sessionId != null) {
                            session(p, LLMSessionPayload.Action.DELETE, sessionId);
                        }
                    }
                }
            }
        }
        if (!problems.isEmpty()) {
            return fail(id, problems.size() + " combo(s) failed: " + String.join("; ", problems));
        }
        return pass(id, String.join(", ", checked));
    }

    private static AcceptanceOutcome geminiToolReplay(LabWeavingProbe p) throws Exception {
        String id = "W-GEN-05";
        if (!"gemini".equals(System.getProperty("tianshu.lab.acceptance.phase"))) {
            return skip(id, "Select phase=gemini with the parallel-tool acceptance fixture");
        }
        if (!awaitCloud(p, CALL_TIMEOUT)) return skip(id, NOT_READY);
        var user = LLMPromptRequestPayload.MessageItemPayload.user(id);
        var tools = List.of(LLMToolSpecPayload.noArguments("first", ""), LLMToolSpecPayload.noArguments("second", ""));
        for (boolean stream : List.of(false, true)) {
            var opening = new LLMPromptRequestPayload(newUid(id), List.of(user), tools, "required",
                    stream, true, 256, null, null);
            var first = promptResult(p, opening);
            if (first == null || !first.isCompleted() || first.toolCalls().size() != 2) return fail(id, "Expected two calls");
            var a = first.toolCalls().get(0);
            var b = first.toolCalls().get(1);
            if (!a.name().equals("first") || !b.name().equals("second") || a.id().isBlank()
                    || b.id().isBlank() || a.id().equals(b.id())) return fail(id, "Invalid call identities");
            var assistant = first.assistantMessage();
            var unknown = LLMPromptRequestPayload.MessageItemPayload.toolResult("unknown", "unmatched");
            var invalid = new LLMPromptRequestPayload(newUid(id), List.of(user, assistant, unknown), tools,
                    null, stream, true, 256, null, null);
            var refused = p.advancedPrompt(invalid, PROMPT_TIMEOUT);
            var error = refused.first(LLMPromptResultPayload.class);
            if (error == null || !"LLM_UNKNOWN_TOOL_CALL".equals(error.errorCode())
                    || (stream && (refused.terminalChunk() == null || !"FAILED".equals(refused.terminalChunk().finishType())))) {
                return fail(id, "Expected a local unknown-call rejection");
            }
            var history = List.of(user, assistant, LLMPromptRequestPayload.MessageItemPayload.toolResult(b.id(), "B"),
                    LLMPromptRequestPayload.MessageItemPayload.toolResult(a.id(), "A"));
            var next = new LLMPromptRequestPayload(newUid(id), history, tools, "none", stream, false, 256, null, null);
            var done = promptResult(p, next);
            if (done == null || !done.isCompleted() || !"tool-replay-ok".equals(done.text())) {
                return fail(id, "Gateway did not confirm both function responses");
            }
        }
        return pass(id, "Blocking and streaming each rejected an unmatched id and replayed both valid results in reverse order");
    }

    private static AcceptanceOutcome usagePrimitive(LabWeavingProbe p) throws Exception {
        String id = "W-USG-01";
        if (!awaitCloud(p, 30_000L)) {
            return skip(id, NOT_READY);
        }
        if (usesProtocolFixture()) return measuredCacheUsage(p, id);
        var before = primitive(p, LLMPrimitiveQueryPayload.usage(newUid("lab.usage.before")));
        if (before == null || before.usage() == null) {
            return fail(id, "no usage counter before the request");
        }
        var result = promptResult(p, simplePrompt(newUid("lab.usage.request"), false));
        if (result == null || !result.isCompleted()) {
            return fail(id, "generation failed: " + (result == null ? "timeout" : result.errorCode()));
        }
        var after = primitive(p, LLMPrimitiveQueryPayload.usage(newUid("lab.usage.after")));
        if (after == null || after.usage() == null) {
            return fail(id, "no usage counter after the request");
        }
        long requests = after.usage().requests() - before.usage().requests();
        long input = after.usage().inputTokens() - before.usage().inputTokens();
        long output = after.usage().outputTokens() - before.usage().outputTokens();
        if (requests != 1 || input <= 0 || output < 0) {
            return fail(id, "delta requests=" + requests + " input=" + input + " output=" + output);
        }
        return pass(id, "USAGE moved by one request: input+" + input + " output+" + output
                + ", reportedCacheRequests=" + after.usage().cacheReportedRequests());
    }

    private static boolean usesProtocolFixture() {
        return List.of("chat", "responses", "gemini").contains(System.getProperty("tianshu.lab.acceptance.phase", ""));
    }

    private static LlmUsageCounter readUsage(LabWeavingProbe p, String owner) throws InterruptedException {
        return p.primitiveAs(owner, LLMPrimitiveQueryPayload.usage(newUid("usage")), CALL_TIMEOUT)
                .first(LLMPrimitiveResultPayload.class).usage();
    }

    private static AcceptanceOutcome measuredCacheUsage(LabWeavingProbe p, String id) throws Exception {
        String a = "module.lab.usage.a";
        String b = "module.lab.usage.b";
        var service = p.moduleService().orElseThrow();
        var baseline = service.usageSnapshot();
        var zero = LlmUsageCounter.zero();
        if (!zero.equals(readUsage(p, a)) || !zero.equals(readUsage(p, b))) return fail(id, "Requires fresh source counters");
        for (var marker : List.of("reported", "unreported", "peer")) {
            var payload = prompt(newUid(id), id + "/" + marker, false, 256, false, null, null);
            var result = p.advancedPromptAs(marker.equals("peer") ? b : a, payload, PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
            if (result == null || !result.isCompleted()) return fail(id, marker + " request failed");
            if (marker.equals("unreported") && !zero.equals(readUsage(p, b))) return fail(id, "Unexpected attribution to B");
        }
        var expectedA = new LlmUsageCounter(2, 18, 4, 6, 5, 1);
        var expectedB = new LlmUsageCounter(1, 8, 0, 0, 2, 0);
        var actualA = readUsage(p, a);
        var actualB = readUsage(p, b);
        var all = service.usageSnapshot();
        var delta = expectedA.combine(expectedB);
        if (!expectedA.equals(actualA) || !expectedB.equals(actualB) || actualA.hitRatio() != 0.4 || actualB.hitRatio() != -1
                || !actualA.equals(all.module(a)) || !actualB.equals(all.module(b))
                || !baseline.total().combine(delta).equals(all.total()) || !baseline.today().combine(delta).equals(all.today())) {
            return fail(id, "USAGE A=" + actualA + ", B=" + actualB + ", total=" + all.total() + ", today=" + all.today());
        }
        return pass(id, "A=" + actualA + ", hitRatio=" + actualA.hitRatio() + "; B=" + actualB + ", ratio unknown; total and today agree");
    }

    /**
     * Both public entry points must leave a stable prefix that the provider can cache.
     *
     * <p>Each mode sends the same prompt twice: the first fills the provider's prefix cache, the
     * second should report cached input tokens. The two texts differ so base hits are not credited
     * to the advanced pair. A provider that reports no cache split makes the row unmeasurable and
     * the row says so instead of claiming 0%.</p>
     */
    private static AcceptanceOutcome perModeCache(LabWeavingProbe p) throws Exception {
        String id = "W-CACHE-02";
        if (!awaitCloud(p, 30_000L)) {
            return skip(id, NOT_READY);
        }
        String baseText = "基础模式缓存前缀标记。".repeat(120) + " 请回答 ok";
        String advancedText = "高级模式缓存前缀标记。".repeat(120) + " 请回答 ok";
        var before = primitive(p, LLMPrimitiveQueryPayload.usage(newUid("lab.cache.before")));
        if (before == null || before.usage() == null) {
            return fail(id, "no usage counter before the requests");
        }
        boolean baseCompleted = true;
        for (int attempt = 0; attempt < 2; attempt++) {
            String sessionId = p.session(new LLMSessionPayload(LLMSessionPayload.Action.CREATE, null, null),
                    CALL_TIMEOUT).sessionId();
            try {
                var reply = p.sessionPrompt(prompt(newUid("lab.cache.base"), baseText, false, 256, false, null, null)
                        .inSession(sessionId), PROMPT_TIMEOUT).first(LLMPromptResultPayload.class);
                baseCompleted &= reply != null && reply.isCompleted();
            } finally {
                session(p, LLMSessionPayload.Action.DELETE, sessionId);
            }
        }
        var midway = primitive(p, LLMPrimitiveQueryPayload.usage(newUid("lab.cache.mid")));
        boolean advancedCompleted = true;
        for (int attempt = 0; attempt < 2; attempt++) {
            var reply = promptResult(p, prompt(newUid("lab.cache.advanced"), advancedText, false, 256, false, null, null));
            advancedCompleted &= reply != null && reply.isCompleted();
        }
        var after = primitive(p, LLMPrimitiveQueryPayload.usage(newUid("lab.cache.after")));
        if (midway == null || midway.usage() == null || after == null || after.usage() == null) {
            return fail(id, "no usage counter after the requests");
        }
        long baseHit = midway.usage().cacheHitInputTokens() - before.usage().cacheHitInputTokens();
        long baseMiss = midway.usage().cacheMissInputTokens() - before.usage().cacheMissInputTokens();
        long advancedHit = after.usage().cacheHitInputTokens() - midway.usage().cacheHitInputTokens();
        long advancedMiss = after.usage().cacheMissInputTokens() - midway.usage().cacheMissInputTokens();
        long reported = after.usage().cacheReportedRequests() - before.usage().cacheReportedRequests();
        if (!baseCompleted || !advancedCompleted) {
            return fail(id, "a request did not complete: base=" + baseCompleted + " advanced=" + advancedCompleted);
        }
        if (reported <= 0) {
            return skip(id, "the provider reported no cache split, so the hit rate cannot be measured");
        }
        if (baseHit <= 0 || advancedHit <= 0) {
            return fail(id, "base hit=" + baseHit + " miss=" + baseMiss
                    + "; advanced hit=" + advancedHit + " miss=" + advancedMiss + " (reported=" + reported + ")");
        }
        return pass(id, "base hit=" + baseHit + " miss=" + baseMiss
                + "; advanced hit=" + advancedHit + " miss=" + advancedMiss + " (reported=" + reported + ")");
    }

    private static AcceptanceOutcome blockingSuccess(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-01";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String requestId = "lab.req01." + System.nanoTime();
        LabWeavingProbe.Call call = p.advancedPrompt(simplePrompt(requestId, false), PROMPT_TIMEOUT);
        LLMPromptResultPayload result = call.first(LLMPromptResultPayload.class);
        if (result == null) {
            return fail(id, "no LLM_PROMPT_RESULT arrived; terminal was " + call.terminalType());
        }
        boolean ok = requestId.equals(result.requestId())
                && "COMPLETED".equals(result.status())
                && !result.text().isBlank()
                && result.usage() != null;
        if (ok) {
            return pass(id, "COMPLETED, text=" + result.text().length() + " chars, usage prompt="
                    + result.usage().promptTokens() + " output=" + result.usage().outputTokens()
                    + " total=" + result.usage().totalTokens());
        }
        return fail(id, "requestId=" + result.requestId() + " status=" + result.status()
                + " textLength=" + result.text().length() + " error=" + result.errorCode());
    }

    private static AcceptanceOutcome streamingSuccess(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-02";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String requestId = "lab.req02." + System.nanoTime();
        LabWeavingProbe.Call call = p.advancedPrompt(simplePrompt(requestId, true), PROMPT_TIMEOUT);
        LLMPromptResultPayload result = call.first(LLMPromptResultPayload.class);
        List<LLMPromptStreamChunkPayload> chunks = call.orderedChunks();
        LLMPromptStreamChunkPayload end = call.terminalChunk();
        if (result == null || end == null) {
            return fail(id, "result=" + (result != null) + " terminalChunk=" + (end != null)
                    + " chunks=" + chunks.size());
        }
        StringBuilder joined = new StringBuilder();
        boolean monotonic = true;
        int previous = -1;
        for (LLMPromptStreamChunkPayload chunk : chunks) {
            if (chunk.index() <= previous) {
                monotonic = false;
            }
            previous = chunk.index();
            joined.append(chunk.text());
        }
        boolean textMatches = joined.toString().trim().equals(result.text().trim());
        boolean ok = "COMPLETED".equals(result.status()) && "COMPLETED".equals(end.finishType())
                && !chunks.isEmpty() && monotonic && textMatches;
        if (ok) {
            return pass(id, chunks.size() + " chunk(s) with monotonic index, terminal frame COMPLETED, joined "
                    + "text matches the result (" + result.text().length() + " chars)");
        }
        return fail(id, "status=" + result.status() + " finishType=" + end.finishType()
                + " chunks=" + chunks.size() + " monotonic=" + monotonic
                + " joined=" + joined.length() + " result=" + result.text().length()
                + " textMatches=" + textMatches);
    }

    private static AcceptanceOutcome thinkingSeparate(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-03";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LLMPromptResultPayload withThinking = promptResult(p, prompt("lab.req03.on." + System.nanoTime(),
                "思考一下再回答：2+2 等于几？", false, 512, true, null, null));
        if (withThinking == null) {
            return fail(id, "no result for the capture-on request");
        }
        LLMPromptResultPayload without = promptResult(p, prompt("lab.req03.off." + System.nanoTime(),
                "回答：3+3 等于几？", false, 256, false, null, null));
        boolean isolated = withThinking.thinkingContent().isEmpty()
                || !withThinking.text().contains(withThinking.thinkingContent());
        boolean offClean = without != null && without.thinkingContent().isEmpty()
                && !without.text().isBlank();
        if (!isolated || !offClean) {
            return fail(id, "isolation=" + isolated + " captureOff=" + (without != null)
                    + " offThinkingEmpty=" + (without != null && without.thinkingContent().isEmpty()));
        }
        if (withThinking.thinkingContent().isBlank()) {
            return skip(id, "N/A: the model produced no independent reasoning; the isolation contract is "
                    + "covered by the deterministic fixture. Capture-off still returned text with no thinking");
        }
        return pass(id, "thinking stayed in its own field (" + withThinking.thinkingContent().length()
                + " chars); capture-off returned text with no thinking");
    }

    private static AcceptanceOutcome sampling(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-04";
        LLMPromptRequestPayload.SamplingPayload legal = new LLMPromptRequestPayload.SamplingPayload(
                0.7F, 0.9F, 0.1F, -0.1F);
        LLMPromptRequestPayload.SamplingPayload dirty = new LLMPromptRequestPayload.SamplingPayload(
                3.0F, -0.5F, 9.0F, -9.0F);
        boolean dropped = dirty.temperature() == null && dirty.topP() == null
                && dirty.frequencyPenalty() == null && dirty.presencePenalty() == null;
        boolean kept = legal.temperature() != null && legal.topP() != null;
        if (!dropped || !kept) {
            return fail(id, "sampling normalization is wrong: kept=" + kept + " dropped=" + dropped);
        }
        if (!cloudReady(p)) {
            return skip(id, NOT_READY + "; the out-of-range drop was still verified at the contract");
        }
        LLMPromptResultPayload result = promptResult(p, prompt("lab.req04." + System.nanoTime(),
                "回答一个字：好", false, 8, false, null, legal));
        if (result != null && "COMPLETED".equals(result.status())) {
            return pass(id, "legal values accepted (temperature=0.7 topP=0.9); out-of-range values dropped at "
                    + "the contract (3.0/-0.5/9.0/-9.0 -> null)");
        }
        return fail(id, "the legal-sampling request did not complete: "
                + (result == null ? "no result" : result.status()));
    }

    private static AcceptanceOutcome reasoningTiers(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-05";
        LLMRuntimeSnapshotPayload snapshot = runtimeStatus(p);
        int count = snapshot.reasoningTierCount();
        if (count == 0) {
            return pass(id, "reasoningTierCount=0: the selected model reports no ladder, so no reasoning "
                    + "field is sent (no-control branch)");
        }
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        int last = count - 1;
        String base = "lab.req05." + System.nanoTime();
        LLMPromptResultPayload defaultTier = promptResult(p, prompt(base + ".def",
                "回答一个字：好", false, 8, false, null, null));
        LLMPromptResultPayload zero = promptResult(p, prompt(base + ".zero",
                "回答一个字：好", false, 8, false, 0, null));
        LLMPromptResultPayload top = promptResult(p, prompt(base + ".top",
                "回答一个字：好", false, 8, false, last, null));
        boolean ok = defaultTier != null && zero != null && top != null
                && "COMPLETED".equals(defaultTier.status())
                && "COMPLETED".equals(zero.status())
                && "COMPLETED".equals(top.status());
        String detail = "count=" + count + " default=" + snapshot.reasoningDefaultTier()
                + " noThinkingSlot=" + snapshot.reasoningIncludesNoThinking()
                + " levels=" + snapshot.reasoningLevels();
        return ok ? pass(id, detail + "; tier 0 and the top tier both completed") : fail(id, detail);
    }

    private static AcceptanceOutcome truncation(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-06";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LLMPromptResultPayload result = promptResult(p, prompt("lab.req06." + System.nanoTime(),
                "请依次写出从 1 到 200 的所有整数，用中文逗号分隔，不要省略。", false, 24, false, null, null));
        if (result == null) {
            return fail(id, "no result for the length-capped request");
        }
        if (result.truncated()) {
            return pass(id, "COMPLETED with truncated=true, kept " + result.text().length() + " chars");
        }
        if ("COMPLETED".equals(result.status())) {
            return skip(id, "the endpoint stopped for another reason (not a length cap); the truncated branch "
                    + "is covered by the deterministic fixture");
        }
        return fail(id, "unexpected terminal status " + result.status());
    }

    private static AcceptanceOutcome toolTransport(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-07";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        List<LLMToolSpecPayload> tools = List.of(LLMToolSpecPayload.noArguments(
                "lab_probe_tool", "Acceptance probe tool; it does nothing"));
        LLMPromptRequestPayload payload = new LLMPromptRequestPayload(
                "lab.req07." + System.nanoTime(),
                List.of(LLMPromptRequestPayload.MessageItemPayload.user("不要调用工具，直接回答：收到")),
                tools,
                "auto",
                false,
                false,
                128,
                null,
                LLMPromptRequestPayload.SamplingPayload.empty());
        LabWeavingProbe.Call call = p.advancedPrompt(payload, PROMPT_TIMEOUT);
        LLMPromptResultPayload result = call.first(LLMPromptResultPayload.class);
        if (result == null) {
            return fail(id, "no result; terminal " + call.terminalType());
        }
        String calls = result.toolCalls().isEmpty() ? "none" : result.toolCalls().size() + " call(s)";
        if ("COMPLETED".equals(result.status())) {
            return pass(id, "the catalogue was transported and the request completed; the model asked for "
                    + calls + ". Frame assembly and replay are covered by the deterministic fixture");
        }
        return fail(id, "status=" + result.status() + " error=" + result.errorCode());
    }

    private static AcceptanceOutcome authFailure(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-09";
        if (!awaitCloud(p, 120_000L)) {
            return skip(id, NOT_READY);
        }
        LabWeavingProbe.Call call = p.advancedPrompt(prompt("lab.req09." + System.nanoTime(),
                "回答一个字：好", false, 64, false, null, null), PROMPT_TIMEOUT);
        LLMPromptResultPayload result = call.first(LLMPromptResultPayload.class);
        if (result == null) {
            return fail(id, "no result; terminal " + call.terminalType());
        }
        if ("COMPLETED".equals(result.status())) {
            return skip(id, "the configured credential was accepted, so there is no rejection to observe; "
                    + "run again with a deliberately wrong key (tianshuLabCases=W-REQ-09)");
        }
        String detail = (result.errorCode() == null ? "" : result.errorCode()) + " "
                + (result.errorMessage() == null ? "" : result.errorMessage());
        String lower = detail.toLowerCase(java.util.Locale.ROOT);
        boolean rejected = detail.contains("401") || lower.contains("unauthorized")
                || lower.contains("invalid api key") || lower.contains("invalid_api_key");
        if (!rejected) {
            return fail(id, "the failure does not name the rejection: " + detail.trim());
        }
        boolean leaked = detail.contains("sk-") || lower.contains("authorization: bearer");
        if (leaked) {
            return fail(id, "the failure text carries the credential: " + detail.trim());
        }
        return pass(id, "rejected as " + result.errorCode() + " without echoing the credential");
    }

    private static AcceptanceOutcome cancelBlocking(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-10";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LabWeavingProbe.Pending pending = p.advancedPromptAsync(prompt("lab.req10." + System.nanoTime(),
                "请写一篇 500 字的中文文章，主题是春天。", false, 400, false, null, null));
        try {
            pending.await(envelope -> true, 2_000L);
            Thread.sleep(400L);
            long started = System.nanoTime();
            p.cancel(pending.request(), "LAB_CANCEL", "cancelled by the acceptance probe");
            boolean arrived = pending.awaitPayload(LLMPromptResultPayload.class, 20_000L);
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            LLMPromptResultPayload result = pending.snapshot().first(LLMPromptResultPayload.class);
            if (arrived && result != null && "CANCELLED".equals(result.status())) {
                return pass(id, "terminal CANCELLED after " + elapsedMs + " ms; kept "
                        + result.text().length() + " chars of the prefix");
            }
            return fail(id, "arrived=" + arrived + " status="
                    + (result == null ? "none" : result.status()) + " after " + elapsedMs + " ms");
        } finally {
            pending.close();
        }
    }

    private static AcceptanceOutcome cancelStreaming(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-11";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LabWeavingProbe.Pending pending = p.advancedPromptAsync(prompt("lab.req11." + System.nanoTime(),
                "请写一篇 500 字的中文文章，主题是秋天。", true, 400, false, null, null));
        try {
            pending.await(envelope -> envelope.payload() instanceof LLMPromptStreamChunkPayload chunk
                    && !chunk.text().isBlank(), 15_000L);
            p.cancel(pending.request(), "LAB_CANCEL", "cancelled by the acceptance probe while streaming");
            boolean ended = pending.await(envelope -> envelope.payload() instanceof LLMPromptStreamChunkPayload chunk
                    && chunk.finished(), 20_000L);
            boolean terminated = pending.awaitPayload(LLMPromptResultPayload.class, 20_000L);
            LLMPromptStreamChunkPayload end = pending.snapshot().terminalChunk();
            LLMPromptResultPayload result = pending.snapshot().first(LLMPromptResultPayload.class);
            boolean ok = ended && terminated && end != null && result != null
                    && "CANCELLED".equals(end.finishType())
                    && "CANCELLED".equals(result.status());
            if (ok) {
                return pass(id, "terminal frame CANCELLED and terminal result CANCELLED; the stream stopped "
                        + "producing chunks");
            }
            return fail(id, "ended=" + ended + " terminated=" + terminated
                    + " finish=" + (end == null ? "none" : end.finishType())
                    + " status=" + (result == null ? "none" : result.status()));
        } finally {
            pending.close();
        }
    }

    private static AcceptanceOutcome requestTimeout(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-12";
        if (!"silent".equals(LabAcceptanceFixture.mode())
                && !"sequence".equals(LabAcceptanceFixture.mode())) {
            return skip(id, "needs an endpoint that accepts and then goes silent; run with "
                    + "-PtianshuLabFixture=silent and legacyBaseUrl=" + LabAcceptanceFixture.BASE_URL);
        }
        if (!awaitCloud(p, 120_000L)) {
            return skip(id, NOT_READY);
        }
        // The module's own deadline is the thing under test; give the wait more than that.
        LabWeavingProbe.Call silent = p.advancedPrompt(prompt("lab.req12.a." + System.nanoTime(),
                "回答：好", true, 32, false, null, null), 240_000L);
        LLMPromptResultPayload first = silent.first(LLMPromptResultPayload.class);
        if (first == null) {
            return fail(id, "no result for the silent request; terminal " + silent.terminalType());
        }
        if ("COMPLETED".equals(first.status())) {
            return fail(id, "the silent endpoint answered; the timeout branch was not produced");
        }
        LLMPromptResultPayload second = promptResult(p, prompt("lab.req12.b." + System.nanoTime(),
                "回答：好", true, 32, false, null, null));
        boolean recovered = second != null && "COMPLETED".equals(second.status());
        return recovered
                ? pass(id, "the silent stream ended as " + first.errorCode()
                        + " and the next request completed")
                : fail(id, "the lane did not recover after the timeout: "
                        + (second == null ? "no result" : second.status() + "/" + second.errorCode()));
    }

    private static AcceptanceOutcome concurrentCorrelation(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-13";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String base = "lab.req13." + System.nanoTime();
        LabWeavingProbe.Pending first = p.advancedPromptAsync(prompt(base + ".a", "回答：甲", false, 256, false, null, null));
        LabWeavingProbe.Pending second = p.advancedPromptAsync(prompt(base + ".b", "回答：乙", true, 256, false, null, null));
        LabWeavingProbe.Pending third = p.advancedPromptAsync(prompt(base + ".c", "回答：丙", false, 256, false, null, null));
        LabWeavingProbe.Pending fourth = p.advancedPromptAsync(prompt(base + ".d", "回答：丁", true, 256, false, null, null));
        try {
            List<LabWeavingProbe.Pending> all = List.of(first, second, third, fourth);
            List<String> problems = new ArrayList<>();
            for (int index = 0; index < all.size(); index++) {
                LabWeavingProbe.Pending pending = all.get(index);
                boolean terminal = pending.awaitPayload(LLMPromptResultPayload.class, PROMPT_TIMEOUT);
                LLMPromptResultPayload result = pending.snapshot().first(LLMPromptResultPayload.class);
                String expected = base + "." + (char) ('a' + index);
                if (!terminal || result == null) {
                    problems.add(expected + ": no terminal result");
                } else if (!expected.equals(result.requestId())) {
                    problems.add(expected + ": got requestId " + result.requestId());
                } else if (!"COMPLETED".equals(result.status()) || result.text().isBlank()) {
                    problems.add(expected + ": " + result.status());
                }
                if ((index == 1 || index == 3)
                        && !pending.await(envelope -> envelope.payload() instanceof LLMPromptStreamChunkPayload chunk
                        && chunk.finished(), 10_000L)) {
                    problems.add(expected + ": no terminal frame");
                }
            }
            return problems.isEmpty()
                    ? pass(id, "4 mixed requests each completed with its own requestId, text and terminal state")
                    : fail(id, String.join("; ", problems));
        } finally {
            first.close();
            second.close();
            third.close();
            fourth.close();
        }
    }

    // ---------------------------------------------------------------- W-RAG

    private static AcceptanceOutcome registerLibrary(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-01";
        String uid = newUid("lib");
        try {
            LLMCacheManageResultPayload registered = cache(p, LLMCacheManagePayload.registerLibrary(
                    uid, "labacc", "SHARED", List.of("alpha", "beta")));
            if (registered == null || !registered.success() || registered.libraries().size() != 1) {
                return fail(id, "register did not answer one library: "
                        + (registered == null ? "no result" : registered.errorMessage()));
            }
            LLMCacheManageResultPayload.LibraryPayload library = registered.libraries().get(0);
            boolean fieldsOk = uid.equals(library.uid()) && "labacc".equals(library.modid())
                    && "SHARED".equals(library.visibility()) && library.tags().contains("alpha");
            LLMCacheManageResultPayload queried = cache(p, LLMCacheManagePayload.queryUid(uid));
            boolean discovered = queried != null && queried.libraries().size() == 1;
            LLMCacheManageResultPayload updated = cache(p, LLMCacheManagePayload.registerLibrary(
                    uid, "labacc", "SHARED", List.of("alpha", "gamma")));
            LLMCacheManageResultPayload after = cache(p, LLMCacheManagePayload.queryUid(uid));
            boolean updatedOnce = updated != null && updated.success()
                    && after != null && after.libraries().size() == 1
                    && after.libraries().get(0).tags().contains("gamma");
            if (fieldsOk && discovered && updatedOnce) {
                return pass(id, "uid/modid/visibility/tags read back; re-register updated the metadata without "
                        + "a duplicate row");
            }
            return fail(id, "fields=" + fieldsOk + " discovered=" + discovered + " updatedOnce=" + updatedOnce);
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome upsertEntry(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-02";
        String uid = newUid("upsert");
        String entryId = "entry-" + System.nanoTime();
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("upsert")));
            float[] vector = awaitEmbedding(p, 90_000L) ? embedding(p, "验收用的向量内容") : null;
            if (vector == null) {
                LLMCacheManageResultPayload contentOnly = cache(p, LLMCacheManagePayload.upsertEntry(
                        uid, entryId, "只有内容没有向量的条目", null));
                boolean refused = contentOnly != null && !contentOnly.success()
                        && contentOnly.errorMessage() != null
                        && contentOnly.errorMessage().toLowerCase().contains("embedding");
                if (!refused) {
                    return fail(id, "without a vector lane the content-only write should be refused with "
                            + "EMBEDDING_NOT_READY, got "
                            + (contentOnly == null ? "no result"
                            : contentOnly.success() + "/" + contentOnly.errorMessage()));
                }
                return skip(id, "no vector lane: the content-only write was refused with "
                        + contentOnly.errorMessage() + ", which is the documented degraded branch. The "
                        + "positive path needs a loaded BGE model");
            }
            LLMCacheManageResultPayload written = cache(p, LLMCacheManagePayload.upsertEntry(
                    uid, entryId, "验收用的向量内容", vector));
            if (written == null || !written.success()) {
                return fail(id, "the vector write failed: "
                        + (written == null ? "no result" : written.errorMessage()));
            }
            LLMCacheManageResultPayload searched = cache(p, LLMCacheManagePayload.searchUid(
                    uid, "验收用的向量内容", 4, 0.1F));
            if (searched != null && hitsContain(searched, "验收用的向量内容")) {
                return pass(id, "wrote with a " + vector.length + "-dimension vector and retrieved it");
            }
            return fail(id, "the write succeeded but the search did not return it: hits="
                    + (searched == null ? "no result" : hitCount(searched)));
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome patchEntry(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-03";
        String uid = newUid("patch");
        String entryId = "entry-" + System.nanoTime();
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("patch")));
            upsert(p, uid, entryId, "第一版内容：苹果", null);
            LLMCacheManageResultPayload patched = cache(p, LLMCacheManagePayload.patchEntry(
                    uid, entryId, "第二版内容：香蕉", null, true, false));
            LLMCacheManageResultPayload after = cache(p, LLMCacheManagePayload.searchUid(uid, "香蕉", 4, 0.1F));
            boolean contentUpdated = patched != null && patched.success()
                    && after != null && hitsContain(after, "香蕉");
            LLMCacheManageResultPayload missing = cache(p, LLMCacheManagePayload.patchEntry(
                    uid, "no-such-entry-" + System.nanoTime(), "不存在条目的内容", null, true, false));
            if (contentUpdated && missing != null) {
                return pass(id, "content-only PATCH took effect; patching an unknown entry answered success="
                        + missing.success() + " exists=" + missing.exists() + " without throwing");
            }
            return fail(id, "contentUpdated=" + contentUpdated + " missingControlled=" + (missing != null));
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome deleteEntry(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-04";
        String uid = newUid("delete");
        String entryId = "entry-" + System.nanoTime();
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("delete")));
            upsert(p, uid, entryId, "待删除的条目：橙子", null);
            LLMCacheManageResultPayload deleted = cache(p, LLMCacheManagePayload.deleteEntry(uid, entryId));
            LLMCacheManageResultPayload searched = cache(p, LLMCacheManagePayload.searchUid(uid, "橙子", 4, 0.1F));
            LLMCacheManageResultPayload again = cache(p, LLMCacheManagePayload.deleteEntry(uid, entryId));
            boolean gone = searched != null && hitCount(searched) == 0;
            boolean repeatSafe = again != null && again.success() && !again.exists();
            if (deleted != null && deleted.success() && gone && repeatSafe) {
                return pass(id, "the deleted entry no longer matches; repeating DELETE answers success with "
                        + "exists=false");
            }
            return fail(id, "deleted=" + (deleted != null && deleted.success()) + " gone=" + gone
                    + " repeatSafe=" + repeatSafe);
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome clearUid(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-05";
        String uid = newUid("clear");
        String other = newUid("clear-other");
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "PRIVATE", List.of()));
            cache(p, LLMCacheManagePayload.registerLibrary(other, "labacc", "PRIVATE", List.of()));
            upsert(p, uid, "a-" + System.nanoTime(), "葡萄内容", null);
            upsert(p, other, "b-" + System.nanoTime(), "西瓜内容", null);
            LLMCacheManageResultPayload cleared = cache(p, LLMCacheManagePayload.clearUid(uid));
            LLMCacheManageResultPayload ownSearch = cache(p, LLMCacheManagePayload.searchUid(uid, "葡萄", 4, 0.1F));
            LLMCacheManageResultPayload otherSearch = cache(p, LLMCacheManagePayload.searchUid(other, "西瓜", 4, 0.1F));
            boolean ok = cleared != null && cleared.success()
                    && ownSearch != null && hitCount(ownSearch) == 0
                    && otherSearch != null && hitsContain(otherSearch, "西瓜");
            return ok ? pass(id, "the cleared uid has no hits and the neighbouring uid still matches")
                    : fail(id, "cleared=" + (cleared != null && cleared.success())
                    + " ownHits=" + (ownSearch == null ? "none" : hitCount(ownSearch))
                    + " otherHits=" + (otherSearch == null ? "none" : hitCount(otherSearch)));
        } finally {
            cleanup(p, uid);
            cleanup(p, other);
        }
    }

    private static AcceptanceOutcome unregisterLibrary(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-06";
        String uid = newUid("unregister");
        String modid = "labacc" + System.nanoTime();
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, modid, "SHARED", List.of("gone")));
            upsert(p, uid, "e-" + System.nanoTime(), "注销前的检索内容", null);
            LLMCacheManageResultPayload before = cache(p, LLMCacheManagePayload.searchModid(
                    modid, "注销前的检索内容", 4, 0.1F));
            LLMCacheManageResultPayload unregistered = cache(p, LLMCacheManagePayload.unregisterLibrary(uid));
            LLMCacheManageResultPayload after = cache(p, LLMCacheManagePayload.searchModid(
                    modid, "注销前的检索内容", 4, 0.1F));
            boolean wasVisible = before != null && hitUids(before).contains(uid);
            boolean nowHidden = after == null || !hitUids(after).contains(uid);
            if (wasVisible && nowHidden && unregistered != null && unregistered.success()) {
                return pass(id, "the library was found by modid before unregistering and no longer is");
            }
            return fail(id, "wasVisible=" + wasVisible + " nowHidden=" + nowHidden
                    + " unregister=" + (unregistered != null && unregistered.success()));
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome queryUid(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-07";
        String empty = newUid("q-empty");
        String registered = newUid("q-registered");
        String unknown = "lab.acc.unknown." + System.nanoTime();
        try {
            LLMCacheManageResultPayload plainEmpty = cache(p, LLMCacheManagePayload.queryUid(empty));
            cache(p, LLMCacheManagePayload.registerLibrary(registered, "labacc", "SHARED", List.of()));
            LLMCacheManageResultPayload registeredEmpty = cache(p, LLMCacheManagePayload.queryUid(registered));
            upsert(p, registered, "e-" + System.nanoTime(), "有内容的库", null);
            LLMCacheManageResultPayload registeredFull = cache(p, LLMCacheManagePayload.queryUid(registered));
            LLMCacheManageResultPayload never = cache(p, LLMCacheManagePayload.queryUid(unknown));
            if (plainEmpty == null || registeredEmpty == null || registeredFull == null || never == null) {
                return fail(id, "one of the four QUERY_UID calls returned nothing");
            }
            boolean ok = !plainEmpty.exists()
                    && !registeredEmpty.exists()
                    && registeredFull.exists()
                    && !never.exists()
                    && registeredFull.libraries().size() == 1;
            return ok ? pass(id, "empty uid exists=false, registered-but-empty false, registered-with-entry "
                    + "true, unknown false; registration metadata stays readable")
                    : fail(id, "empty=" + plainEmpty.exists() + " registeredEmpty=" + registeredEmpty.exists()
                    + " registeredFull=" + registeredFull.exists() + " unknown=" + never.exists());
        } finally {
            cleanup(p, empty);
            cleanup(p, registered);
        }
    }

    private static AcceptanceOutcome searchUid(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-08";
        String uid = newUid("search");
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("search")));
            upsert(p, uid, "e1-" + System.nanoTime(), "minecraft 钻石钻石钻石 挖掘", null);
            upsert(p, uid, "e2-" + System.nanoTime(), "minecraft 木头木头木头 砍伐", null);
            LLMCacheManageResultPayload topOne = cache(p, LLMCacheManagePayload.searchUid(uid, "钻石", 1, 0.1F));
            LLMCacheManageResultPayload topTwo = cache(p, LLMCacheManagePayload.searchUid(uid, "钻石", 2, 0.1F));
            LLMCacheManageResultPayload emptyQuery = cache(p, LLMCacheManagePayload.searchUid(uid, "", 2, 0.1F));
            boolean limited = topOne != null && hitCount(topOne) <= 1;
            boolean ordered = topTwo == null || scoresDescending(topTwo);
            boolean emptyIsEmpty = emptyQuery != null && hitCount(emptyQuery) == 0;
            boolean found = topTwo != null && hitsContain(topTwo, "钻石");
            if (found && limited && ordered && emptyIsEmpty) {
                return pass(id, "matching entry returned, topK=1 capped the list, scores stayed descending, "
                        + "empty query returned nothing");
            }
            return fail(id, "found=" + found + " limited=" + limited + " ordered=" + ordered
                    + " emptyIsEmpty=" + emptyIsEmpty);
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome searchModid(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-09";
        String modid = "labacc" + System.nanoTime();
        String shared = newUid("modid-shared");
        String privateLib = newUid("modid-private");
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(shared, modid, "SHARED", List.of("shared")));
            cache(p, LLMCacheManagePayload.registerLibrary(privateLib, modid, "PRIVATE", List.of("private")));
            upsert(p, shared, "s-" + System.nanoTime(), "共享库里的钻石内容", null);
            upsert(p, privateLib, "p-" + System.nanoTime(), "私有库里的钻石内容", null);
            LLMCacheManageResultPayload result = cache(p, LLMCacheManagePayload.searchModid(modid, "钻石", 4, 0.1F));
            List<String> uids = result == null ? List.of() : hitUids(result);
            return uids.contains(shared) && !uids.contains(privateLib)
                    ? pass(id, "the shared library answered and the private library never appeared")
                    : fail(id, "uids=" + uids + " shared=" + shared + " private=" + privateLib);
        } finally {
            cleanup(p, shared);
            cleanup(p, privateLib);
        }
    }

    private static AcceptanceOutcome searchTags(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-10";
        String modid = "labacc" + System.nanoTime();
        String tagged = newUid("tag-hit");
        String outside = newUid("tag-miss");
        String privateLib = newUid("tag-private");
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(tagged, modid, "SHARED", List.of("keep", "shared")));
            cache(p, LLMCacheManagePayload.registerLibrary(outside, modid, "SHARED", List.of("other")));
            cache(p, LLMCacheManagePayload.registerLibrary(privateLib, modid, "PRIVATE", List.of("keep")));
            upsert(p, tagged, "t-" + System.nanoTime(), "标签命中的钻石内容", null);
            upsert(p, outside, "o-" + System.nanoTime(), "标签不命中的钻石内容", null);
            upsert(p, privateLib, "q-" + System.nanoTime(), "私有标签的钻石内容", null);
            LLMCacheManageResultPayload result = cache(p, LLMCacheManagePayload.searchTags(
                    List.of("keep"), "钻石", 4, 0.1F));
            List<String> uids = result == null ? List.of() : hitUids(result);
            return uids.contains(tagged) && !uids.contains(outside) && !uids.contains(privateLib)
                    ? pass(id, "only the shared library carrying the tag answered")
                    : fail(id, "uids=" + uids);
        } finally {
            cleanup(p, tagged);
            cleanup(p, outside);
            cleanup(p, privateLib);
        }
    }

    private static AcceptanceOutcome searchInlineContents(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-11";
        String probeUid = newUid("inline");
        try {
            LLMCacheManagePayload inline = new LLMCacheManagePayload(
                    LLMCacheManagePayload.ACTION_SEARCH_INLINE_CONTENTS,
                    "", "", "SHARED", List.of(), "", "",
                    List.of("内联检索命中：钻石镐", "内联检索无关：木头"),
                    null, false, false, "钻石", 4, 0.1F);
            LLMCacheManageResultPayload result = cache(p, inline);
            LLMCacheManageResultPayload probeState = cache(p, LLMCacheManagePayload.queryUid(probeUid));
            boolean found = result != null && result.success() && hitsContain(result, "钻石镐");
            boolean untouched = probeState != null && !probeState.exists();
            return found && untouched
                    ? pass(id, "the inline contents were searched; the uid used for the check stayed "
                    + "unregistered with no entries")
                    : fail(id, "found=" + found + " untouched=" + untouched);
        } finally {
            cleanup(p, probeUid);
        }
    }

    private static AcceptanceOutcome vectorAndLexical(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-12";
        String uid = newUid("vec");
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("vec")));
            upsert(p, uid, "lex-" + System.nanoTime(), "纯词法内容：钻石", null);
            LLMCacheManageResultPayload lexical = cache(p, LLMCacheManagePayload.searchUid(uid, "钻石", 4, 0.1F));
            boolean lexicalOk = lexical != null && hitsContain(lexical, "钻石");
            boolean vectorOk;
            String vectorNote;
            if (awaitEmbedding(p, 90_000L)) {
                float[] vector = embedding(p, "向量检索内容：红石");
                vectorOk = vector != null;
                if (vector != null) {
                    cache(p, LLMCacheManagePayload.upsertEntry(uid, "vec-" + System.nanoTime(),
                            "向量检索内容：红石", vector));
                    LLMCacheManageResultPayload semantic = cache(p, LLMCacheManagePayload.searchUid(
                            uid, "向量检索内容：红石", 4, 0.1F));
                    vectorOk = semantic != null && hitsContain(semantic, "红石");
                }
                vectorNote = "vector lane available";
            } else {
                vectorOk = lexicalOk;
                vectorNote = "no vector lane; only the lexical branch was observable";
            }
            LLMCacheManageResultPayload poisoned = cache(p, LLMCacheManagePayload.upsertEntry(
                    uid, "bad-" + System.nanoTime(), "非法向量条目",
                    new float[]{Float.NaN, Float.POSITIVE_INFINITY, 1.0F}));
            LLMCacheManageResultPayload after = cache(p, LLMCacheManagePayload.searchUid(uid, "钻石", 4, 0.1F));
            boolean stillWorks = after != null && hitsContain(after, "钻石");
            if (lexicalOk && vectorOk && stillWorks) {
                return pass(id, vectorNote + "; a NaN/infinite vector did not crash the store and the next "
                        + "search still matched. controlledResult=" + (poisoned != null));
            }
            return fail(id, "lexical=" + lexicalOk + " vector=" + vectorOk + " stillWorks=" + stillWorks);
        } finally {
            cleanup(p, uid);
        }
    }

    private static AcceptanceOutcome inputBounds(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-13";
        String uid = newUid("bounds");
        String longText = "x".repeat(64_000);
        try {
            List<String> problems = new ArrayList<>();
            recordStep(problems, "missing uid", cache(p, LLMCacheManagePayload.searchUid("", "q", 4, 0.1F)));
            recordStep(problems, "unknown action", cache(p, new LLMCacheManagePayload(
                    "NOT_AN_ACTION", uid, "", "SHARED", List.of(), "", "", List.of(), null,
                    false, false, "", 4, 0.7F)));
            recordStep(problems, "huge topK", cache(p, LLMCacheManagePayload.searchUid(uid, "q", 100_000, 1.0F)));
            recordStep(problems, "long content", cache(p, LLMCacheManagePayload.upsertEntry(
                    uid, "long-" + System.nanoTime(), longText, null)));
            recordStep(problems, "empty vector", cache(p, LLMCacheManagePayload.upsertEntry(
                    uid, "empty-vec-" + System.nanoTime(), "空向量", new float[0])));
            LLMCacheManageResultPayload alive = cache(p, LLMCacheManagePayload.queryUid(uid));
            if (!problems.isEmpty() || alive == null) {
                return fail(id, "uncontrolled failures: " + problems + " alive=" + (alive != null));
            }
            return pass(id, "missing uid, unknown action, extreme topK, oversized content and an empty vector "
                    + "all came back as results; the module still answers");
        } finally {
            cleanup(p, uid);
        }
    }

    private static void recordStep(List<String> problems, String label, LLMCacheManageResultPayload result) {
        if (result == null) {
            problems.add(label + ": no result");
        }
    }

    private static AcceptanceOutcome diskAndRestart(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-14";
        String uid = LAB_RESTART_UID;
        String phase = System.getProperty("tianshu.lab.acceptance.phase", "").trim()
                .toLowerCase(java.util.Locale.ROOT);
        if ("write".equals(phase)) {
            cache(p, LLMCacheManagePayload.clearUid(uid));
            cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "SHARED", List.of("acceptance")));
            float[] vector = awaitEmbedding(p, 90_000L) ? embedding(p, LAB_RESTART_MARK) : null;
            LLMCacheManageResultPayload written = cache(p,
                    LLMCacheManagePayload.upsertEntry(uid, "restart-entry", LAB_RESTART_MARK, vector));
            if (written == null || !written.success()) {
                return fail(id, "the write failed: "
                        + (written == null ? "no result" : written.errorMessage()));
            }
            // The cache flushes on a debounce; give the writer its window before the process goes away.
            Thread.sleep(3_000L);
            return pass(id, "wrote entry restart-entry under uid " + uid
                    + " (phase=write); quit the client and run again with phase=check");
        }
        if ("check".equals(phase)) {
            LLMCacheManageResultPayload searched = cache(p,
                    LLMCacheManagePayload.searchModid("labacc", LAB_RESTART_MARK, 5, 0.1F));
            int hits = hitCount(searched);
            cache(p, LLMCacheManagePayload.clearUid(uid));
            return hits > 0
                    ? pass(id, "the entry written before the restart was found again (" + hits + " hit(s))")
                    : fail(id, "the entry written before the restart was not found");
        }
        return skip(id, "needs a process restart between two runs: run with tianshuLabPhase=write, quit the "
                + "client, run again with tianshuLabPhase=check");
    }

    private static AcceptanceOutcome parallelReadWrite(LabWeavingProbe p) throws Exception {
        String id = "W-RAG-15";
        String readUid = newUid("par-read");
        String writeUid = newUid("par-write");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            cache(p, LLMCacheManagePayload.registerLibrary(readUid, "labacc", "PRIVATE", List.of()));
            cache(p, LLMCacheManagePayload.registerLibrary(writeUid, "labacc", "PRIVATE", List.of()));
            upsert(p, readUid, "r-" + System.nanoTime(), "并行读取内容：钻石", null);
            List<Future<Boolean>> tasks = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                tasks.add(pool.submit(() -> {
                    LLMCacheManageResultPayload result = cache(p,
                            LLMCacheManagePayload.searchUid(readUid, "钻石", 4, 0.1F));
                    return result != null && hitsContain(result, "钻石");
                }));
            }
            for (int index = 0; index < 4; index++) {
                final int slot = index;
                tasks.add(pool.submit(() -> {
                    LLMCacheManageResultPayload result = upsert(p, writeUid,
                            "w" + slot + "-" + System.nanoTime(), "并行写入内容 " + slot, null);
                    return result != null;
                }));
            }
            int ok = 0;
            for (Future<Boolean> task : tasks) {
                if (task.get(60, TimeUnit.SECONDS)) {
                    ok++;
                }
            }
            LLMCacheManageResultPayload after = cache(p, LLMCacheManagePayload.queryUid(writeUid));
            boolean writable = after != null && after.exists();
            return ok == 8 && writable
                    ? pass(id, "8 parallel operations all finished and the library still answers")
                    : fail(id, "finished=" + ok + "/8 stillAnswers=" + writable);
        } finally {
            pool.shutdownNow();
            cleanup(p, readUid);
            cleanup(p, writeUid);
        }
    }

    private static AcceptanceOutcome crossLibraryVectorReuse(LabWeavingProbe p) {
        return skip("W-RAG-16", "weaving exposes no embedding counter to a consumer, so the count cannot be "
                + "read in-game; the contract (one query vector per shared search) is held by "
                + "RagSharedSearchReuseTest: measured 1 embedding for 3 libraries after the fix, and 3 for 3 "
                + "before it");
    }

    // ---------------------------------------------------------------- W-PRI

    private static AcceptanceOutcome tokenCount(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-01";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String base = "lab.pri01." + System.nanoTime();
        List<LLMPrimitiveResultPayload> results = new ArrayList<>();
        results.add(primitive(p, LLMPrimitiveQueryPayload.tokenCount(base + ".text", "一段用于估算的文本", List.of())));
        results.add(primitive(p, LLMPrimitiveQueryPayload.tokenCount(base + ".messages", "",
                List.of(new LLMPrimitiveQueryPayload.MessageItemPayload("user", "你好，世界")))));
        results.add(primitive(p, LLMPrimitiveQueryPayload.tokenCount(base + ".both", "前缀文本",
                List.of(new LLMPrimitiveQueryPayload.MessageItemPayload("user", "正文")))));
        results.add(primitive(p, LLMPrimitiveQueryPayload.tokenCount(base + ".empty", "", List.of())));
        for (LLMPrimitiveResultPayload result : results) {
            if (result == null) {
                return fail(id, "one of the four queries got no answer");
            }
            if (!"COMPLETED".equals(result.status()) || result.tokenCount() < 0
                    || !"TOKEN_COUNT".equals(result.queryType())) {
                return fail(id, "query " + result.requestId() + " answered " + result.status()
                        + " count=" + result.tokenCount());
            }
        }
        return pass(id, "text/messages/both/empty all answered non-negative counts ("
                + results.get(0).tokenCount() + "/" + results.get(1).tokenCount() + "/"
                + results.get(2).tokenCount() + "/" + results.get(3).tokenCount() + ")");
    }

    private static AcceptanceOutcome embedSingle(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-02";
        if (!awaitEmbedding(p, 90_000L)) {
            return skip(id, "no vector model is loaded; this is the positive EMBED path");
        }
        LLMPrimitiveResultPayload result = primitive(p, LLMPrimitiveQueryPayload.embed(
                "lab.pri02." + System.nanoTime(), List.of("单条向量查询"), true, true));
        if (result == null || !"COMPLETED".equals(result.status()) || result.embedResults().size() != 1) {
            return fail(id, "answer=" + (result == null ? "none" : result.status())
                    + " results=" + (result == null ? 0 : result.embedResults().size()));
        }
        LLMPrimitiveResultPayload.EmbedResultPayload embed = result.embedResults().get(0);
        boolean dimensionMatches = embed.dimension() == embed.vector().length;
        boolean details = !embed.embeddingModelName().isBlank() && !embed.embeddingNamespace().isBlank();
        return dimensionMatches && details
                ? pass(id, "dimension=" + embed.dimension() + " matches the vector length; model="
                + embed.embeddingModelName() + " namespace=" + embed.embeddingNamespace())
                : fail(id, "dimensionMatches=" + dimensionMatches + " details=" + details);
    }

    private static AcceptanceOutcome embedBatchAndSwitches(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-03";
        if (!awaitEmbedding(p, 90_000L)) {
            return skip(id, "no vector model is loaded; this is the positive EMBED path");
        }
        String base = "lab.pri03." + System.nanoTime();
        List<String> texts = List.of("第一段", "第二段", "第三段");
        LLMPrimitiveResultPayload onlyVector = primitive(p,
                LLMPrimitiveQueryPayload.embed(base + ".v", texts, true, false));
        LLMPrimitiveResultPayload onlyDetails = primitive(p,
                LLMPrimitiveQueryPayload.embed(base + ".d", texts, false, true));
        LLMPrimitiveResultPayload both = primitive(p, LLMPrimitiveQueryPayload.embed(base + ".b", texts, true, true));
        LLMPrimitiveResultPayload neither = primitive(p,
                LLMPrimitiveQueryPayload.embed(base + ".n", texts, false, false));
        for (LLMPrimitiveResultPayload result : List.of(onlyVector, onlyDetails, both, neither)) {
            if (result == null || result.embedResults().size() != texts.size()) {
                return fail(id, "a batch did not return one result per text");
            }
            for (int index = 0; index < texts.size(); index++) {
                if (!texts.get(index).equals(result.embedResults().get(index).text())) {
                    return fail(id, "batch order changed at index " + index);
                }
            }
        }
        boolean dimensionAlways = true;
        for (LLMPrimitiveResultPayload result : List.of(onlyVector, onlyDetails, both, neither)) {
            for (LLMPrimitiveResultPayload.EmbedResultPayload embed : result.embedResults()) {
                dimensionAlways &= embed.dimension() > 0;
            }
        }
        boolean vectorSwitch = onlyVector.embedResults().get(0).vector().length > 0
                && onlyDetails.embedResults().get(0).vector().length == 0;
        boolean detailSwitch = onlyDetails.embedResults().get(0).embeddingModelName().length() > 0
                && onlyVector.embedResults().get(0).embeddingModelName().isEmpty();
        return dimensionAlways && vectorSwitch && detailSwitch
                ? pass(id, "3 texts kept their order; the vector switch and the details switch acted "
                + "independently; dimension was always reported")
                : fail(id, "dimensionAlways=" + dimensionAlways + " vectorSwitch=" + vectorSwitch
                + " detailSwitch=" + detailSwitch);
    }

    private static AcceptanceOutcome embedUnavailable(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-04";
        if (!awaitCloud(p, 120_000L)) {
            return skip(id, NOT_READY);
        }
        if (awaitEmbedding(p, 5_000L)) {
            return skip(id, "a vector lane is loaded, so the unavailable branch cannot be produced here");
        }
        LLMPrimitiveResultPayload result = primitive(p, LLMPrimitiveQueryPayload.embed(
                "lab.pri04." + System.nanoTime(), List.of("没有模型时"), true, true));
        if (result == null) {
            return fail(id, "no answer at all");
        }
        boolean refused = "FAILED".equals(result.status())
                && "LLM_EMBEDDING_UNAVAILABLE".equals(result.errorCode());
        LLMPrimitiveResultPayload stillWorks = primitive(p,
                LLMPrimitiveQueryPayload.tokenCount("lab.pri04.after." + System.nanoTime(), "之后仍可用", List.of()));
        return refused && stillWorks != null && "COMPLETED".equals(stillWorks.status())
                ? pass(id, "EMBED answered LLM_EMBEDDING_UNAVAILABLE and TOKEN_COUNT still completed")
                : fail(id, "status=" + result.status() + " code=" + result.errorCode()
                + " afterUsable=" + (stillWorks != null && "COMPLETED".equals(stillWorks.status())));
    }

    private static AcceptanceOutcome statusQuery(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-05";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LLMRuntimeSnapshotPayload snapshot = runtimeStatus(p);
        boolean sane = snapshot.contextSize() > 0
                && snapshot.contextTokenBudget() >= 0
                && snapshot.contextTokenBudget() <= snapshot.contextSize()
                && snapshot.sampledAtMillis() > 0
                && snapshot.reasoningTierCount() >= 0
                && snapshot.reasoningLevels().size() <= snapshot.reasoningTierCount()
                && (snapshot.embeddingDimension() == -1 || snapshot.embeddingDimension() > 0);
        Optional<LlmModuleService> service = p.moduleService();
        boolean lifecycleVerified = true;
        if (service.isPresent()) {
            service.get().unload();
            try {
                lifecycleVerified = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L) && !runtimeStatus(p).ready();
            } finally {
                service.get().load();
                lifecycleVerified &= p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
            }
        }
        if (!sane || !lifecycleVerified || (snapshot.ready() && (snapshot.modelId().isBlank() || snapshot.providerId().isBlank()))) {
            return fail(id, "snapshot fields are inconsistent: " + snapshot);
        }
        return pass(id, "ready=" + snapshot.ready() + " embedding=" + snapshot.embeddingAvailable()
                + "/" + snapshot.embeddingDimension() + " context=" + snapshot.contextSize()
                + " budget=" + snapshot.contextTokenBudget() + " tiers=" + snapshot.reasoningTierCount()
                + " levels=" + snapshot.reasoningLevels().size()
                + "; model=" + snapshot.modelId() + " provider=" + snapshot.providerId());
    }

    private static AcceptanceOutcome unknownQueryType(LabWeavingProbe p) throws Exception {
        String id = "W-PRI-06";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LLMPrimitiveResultPayload result = primitive(p, new LLMPrimitiveQueryPayload(
                "lab.pri06." + System.nanoTime(), "NOT_A_QUERY", "", List.of(), List.of(), false, false));
        if (result == null) {
            return fail(id, "the envelope never got a result");
        }
        boolean refused = "FAILED".equals(result.status())
                && "UNKNOWN_QUERY_TYPE".equals(result.errorCode());
        LLMPrimitiveResultPayload after = primitive(p,
                LLMPrimitiveQueryPayload.tokenCount("lab.pri06.after." + System.nanoTime(), "恢复", List.of()));
        return refused && after != null && "COMPLETED".equals(after.status())
                ? pass(id, "UNKNOWN_QUERY_TYPE business failure; the next query still completed")
                : fail(id, "status=" + result.status() + " code=" + result.errorCode()
                + " recovered=" + (after != null && "COMPLETED".equals(after.status())));
    }

    // ---------------------------------------------------------------- W-SVC

    private static AcceptanceOutcome moduleServiceControl(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-01";
        Optional<LlmModuleService> found = p.moduleService();
        if (found.isEmpty()) {
            return fail(id, "LlmModuleService is not in the service registry");
        }
        // Loading the module service without a configured lane never reaches RUNNING, so the load/unload/load cycle
        // this case is about cannot be observed on a bench with no endpoint, model or key.
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LlmModuleService service = found.get();
        LlmRuntimeSnapshot running = service.snapshot();
        boolean loaded = p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        LlmRuntimeSnapshot ready = service.snapshot();
        service.unload();
        boolean stopped = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
        LlmRuntimeSnapshot afterStop = service.snapshot();
        service.load();
        boolean restarted = p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        boolean snapshotSane = ready.enabled() == running.enabled()
                && ready.running()
                && !afterStop.running()
                && afterStop.failureMessage().isEmpty();
        if (loaded && restarted && snapshotSane) {
            return pass(id, "running=" + ready.running() + " -> stopped=" + afterStop.state()
                    + " -> running again; the snapshot follows the state and carries no failure text");
        }
        return fail(id, "loaded=" + loaded + " stopped=" + stopped + " restarted=" + restarted
                + " snapshotSane=" + snapshotSane);
    }

    private static AcceptanceOutcome usageLedger(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-02";
        Optional<LlmModuleService> found = p.moduleService();
        if (found.isEmpty()) {
            return fail(id, "LlmModuleService is not in the service registry");
        }
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        LlmModuleService service = found.get();
        LlmUsageSnapshot before = service.usageSnapshot();
        LlmUsageCounter beforeModule = before.module(LabWeavingProbe.PROBE_SOURCE);
        LLMPromptResultPayload result = promptResult(p, simplePrompt("lab.svc02." + System.nanoTime(), false));
        LlmUsageSnapshot after = service.usageSnapshot();
        LlmUsageCounter afterModule = after.module(LabWeavingProbe.PROBE_SOURCE);
        if (result == null) {
            return fail(id, "the measured request did not answer");
        }
        boolean counted = afterModule.requests() > beforeModule.requests();
        boolean tokensMoved = afterModule.outputTokens() > beforeModule.outputTokens()
                || afterModule.inputTokens() > beforeModule.inputTokens();
        boolean pricingVisible = service.usagePricing() != null;
        var reported = primitive(p, LLMPrimitiveQueryPayload.usage(newUid(id)));
        boolean protocolMatches = reported != null && afterModule.equals(reported.usage());
        return counted && tokensMoved && pricingVisible && protocolMatches
                ? pass(id, "requests " + beforeModule.requests() + " -> " + afterModule.requests()
                + ", input " + beforeModule.inputTokens() + " -> " + afterModule.inputTokens()
                + ", output " + beforeModule.outputTokens() + " -> " + afterModule.outputTokens())
                : fail(id, "counted=" + counted + " tokensMoved=" + tokensMoved
                + " pricing=" + pricingVisible + " protocolMatches=" + protocolMatches);
    }

    private static AcceptanceOutcome modelCatalog(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-04";
        Optional<LlmModuleService> found = p.moduleService();
        if (found.isEmpty()) {
            return fail(id, "LlmModuleService is not in the service registry");
        }
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Object> answer = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        found.get().requestModelCatalog(LabWeavingProbe.ACCEPTANCE_ENDPOINT, "",
                LlmModelCatalogKeySource.NONE, result -> {
                    calls.incrementAndGet();
                    answer.set(result);
                    latch.countDown();
                });
        boolean answered = latch.await(20, TimeUnit.SECONDS);
        Thread.sleep(300L);
        if (!answered || answer.get() == null) {
            return fail(id, "the catalog request answered nothing within 20 s");
        }
        if (calls.get() != 1) {
            return fail(id, "the sink ran " + calls.get() + " time(s) instead of once");
        }
        return pass(id, "one answer for one request (a blank key is expected to fail against the acceptance "
                + "endpoint, which is exactly the failure shape being checked)");
    }

    private static AcceptanceOutcome modelAvailability(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-05";
        Optional<LlmModelService> found = p.modelService();
        if (found.isEmpty()) {
            return fail(id, "LlmModelService is not in the service registry");
        }
        LlmModelService service = found.get();
        LlmModelInfo info = service.embeddingModelByName("bge-m3");
        if (info == null) {
            return fail(id, "the bundled catalog does not name bge-m3");
        }
        boolean installed = service.isModelInstalled(info);
        CountDownLatch latch = new CountDownLatch(1);
        service.refreshModelAvailabilityAsync(latch::countDown);
        boolean refreshed = latch.await(20, TimeUnit.SECONDS);
        boolean stable = service.isModelInstalled(info) == installed;
        if (!refreshed) {
            return fail(id, "the asynchronous refresh never completed");
        }
        if (!stable) {
            return fail(id, "the installed answer changed across a refresh with no download running");
        }
        return pass(id, "bge-m3 resolvable, installed=" + installed
                + "; the asynchronous refresh completed and agreed");
    }

    private static AcceptanceOutcome downloadControl(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-06";
        Optional<LlmModelService> found = p.modelService();
        if (found.isEmpty()) {
            return fail(id, "LlmModelService is not in the service registry");
        }
        LlmModelService service = found.get();
        if (service.isDownloading()) {
            return skip(id, "a download is already running; this case must not disturb it");
        }
        service.stop();
        Thread.sleep(200L);
        service.stop();
        LlmModelService.DownloadSnapshot snapshot = service.downloadSnapshot();
        boolean idle = !snapshot.running() && !snapshot.paused() && !snapshot.cancelling();
        return idle
                ? pass(id, "no download is running and repeated stop() left an idle snapshot")
                : fail(id, "snapshot=" + snapshot);
    }

    private static AcceptanceOutcome serviceChat(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-07";
        Optional<LLMService> found = p.llmService();
        if (found.isEmpty()) {
            return skip(id, "LLMService is not registered: the lane is not running");
        }
        LLMService service = found.get();
        if (!service.isReady()) {
            return skip(id, "LLMService is registered but reports not ready");
        }
        LlmPrompt prompt = new LlmPrompt(List.of(LlmChatMessage.user("回答一个字：好")),
                LLMPromptRequestPayload.SamplingPayload.empty(), 256, false);
        LLMService.LLMResult result = service.chat(prompt, null);
        StringBuilder streamed = new StringBuilder();
        LLMService.LLMStreamResult stream = service.chatStream(prompt, streamed::append, thinking -> { }, null);
        boolean ok = result != null && !result.text().isBlank()
                && stream != null && !stream.text().isBlank()
                && "COMPLETED".equals(stream.finish().type());
        return ok ? pass(id, "chat returned " + result.text().length() + " chars; chatStream returned "
                + stream.text().length() + " chars with finish " + stream.finish().type())
                : fail(id, "chat=" + (result != null) + " stream=" + (stream != null));
    }

    private static AcceptanceOutcome servicePrimitives(LabWeavingProbe p) throws Exception {
        String id = "W-SVC-08";
        Optional<LLMService> found = p.llmService();
        if (found.isEmpty()) {
            return skip(id, "LLMService is not registered: the lane is not running");
        }
        LLMService service = found.get();
        LLMPrimitiveResultPayload tokens = service.tokenCountResponse("lab.svc08.tokens",
                List.of(LlmChatMessage.user("服务层估算")));
        LLMPrimitiveResultPayload snapshot = service.runtimeSnapshotResponse("lab.svc08.status");
        LLMPrimitiveResultPayload embed = service.embedResponse("lab.svc08.embed",
                List.of("服务层向量"), true, true);
        boolean ok = tokens != null && tokens.tokenCount() >= 0
                && snapshot != null && snapshot.runtimeSnapshot() != null
                && embed != null;
        if (!ok) {
            return fail(id, "one of the service-level primitive responses was null");
        }
        boolean embedUsable = "COMPLETED".equals(embed.status())
                ? embed.embedResults().size() == 1
                : "LLM_EMBEDDING_UNAVAILABLE".equals(embed.errorCode());
        LLMPrimitiveResultPayload protocolTokens = primitive(p,
                LLMPrimitiveQueryPayload.tokenCount("lab.svc08.protocol.tokens", "服务层估算", List.of()));
        boolean protocolAgrees = protocolTokens != null && protocolTokens.tokenCount() == tokens.tokenCount();
        return embedUsable && protocolAgrees
                ? pass(id, "token count " + tokens.tokenCount() + " agrees with the protocol answer; snapshot "
                + "ready=" + snapshot.runtimeSnapshot().ready() + "; embed status=" + embed.status())
                : fail(id, "embedUsable=" + embedUsable + " protocolAgrees=" + protocolAgrees);
    }

    // ---------------------------------------------------------------- W-REQ-08 / W-LIFE

    private static AcceptanceOutcome emptyAndNotReady(LabWeavingProbe p) throws Exception {
        String id = "W-REQ-08";
        LLMPromptRequestPayload empty = new LLMPromptRequestPayload(
                "lab.req08." + System.nanoTime(), List.of(), List.of(), null, false, false, 0, null,
                LLMPromptRequestPayload.SamplingPayload.empty());
        LabWeavingProbe.Call call = p.advancedPrompt(empty, CALL_TIMEOUT);
        LLMPromptResultPayload refused = call.first(LLMPromptResultPayload.class);
        boolean emptyRefused = refused != null && "FAILED".equals(refused.status())
                && "LLM_EMPTY_MESSAGES".equals(refused.errorCode());
        Optional<LlmModuleService> service = p.moduleService();
        if (service.isEmpty()) {
            return emptyRefused
                    ? pass(id, "an empty message list was refused with LLM_EMPTY_MESSAGES; the not-ready "
                    + "branch needs LlmModuleService, which is absent")
                    : fail(id, "emptyRefused=" + emptyRefused);
        }
        service.get().unload();
        boolean stopped = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
        LLMPromptResultPayload notReady = promptResult(p,
                simplePrompt("lab.req08.off." + System.nanoTime(), false));
        boolean notReadyRefused = notReady != null && "FAILED".equals(notReady.status())
                && "LLM_SERVICE_NOT_READY".equals(notReady.errorCode());
        service.get().load();
        // Without a configured lane the module cannot reach RUNNING, so demanding that it does would report a missing
        // endpoint as a defect in the request path this case is actually about.
        boolean canRestart = cloudReady(p);
        boolean running = !canRestart || p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        if (emptyRefused && stopped && notReadyRefused && running) {
            return pass(id, "empty messages -> LLM_EMPTY_MESSAGES; stopped lane -> LLM_SERVICE_NOT_READY; "
                    + (canRestart ? "the lane came back up" : "restart not observed: no cloud lane is configured"));
        }
        return fail(id, "empty=" + emptyRefused + " stopped=" + stopped
                + " notReady=" + notReadyRefused + " running=" + running);
    }

    private static AcceptanceOutcome installationAndDiscovery(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-01";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        int capabilities = 0;
        for (String capability : LabWeavingProbe.CAPABILITIES) {
            if (p.providerCount(capability) == 1) {
                capabilities++;
            }
        }
        boolean managers = p.moduleService().isPresent() && p.modelService().isPresent();
        boolean runtimeWithdrawn = true;
        Optional<LlmModuleService> service = p.moduleService();
        if (service.isPresent() && p.llmService().isPresent()) {
            service.get().unload();
            p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
            runtimeWithdrawn = p.llmService().isEmpty();
            service.get().load();
            p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        }
        boolean restored = p.llmService().isPresent();
        if (capabilities == LabWeavingProbe.CAPABILITIES.size() && managers && runtimeWithdrawn && restored) {
            return pass(id, "All capabilities declared, LlmModuleService and LlmModelService present, LLMService "
                    + "withdrawn on stop and restored on start=" + restored);
        }
        return fail(id, "capabilities=" + capabilities + " managers=" + managers
                + " withdrawn=" + runtimeWithdrawn + " restored=" + restored);
    }

    private static AcceptanceOutcome restartCycles(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-02";
        Optional<LlmModuleService> service = p.moduleService();
        if (service.isEmpty()) {
            return skip(id, "LlmModuleService is not in the registry");
        }
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        boolean cycles = true;
        for (int cycle = 0; cycle < 2; cycle++) {
            service.get().unload();
            boolean stopped = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
            service.get().load();
            boolean running = p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
            if (!stopped || !running) {
                cycles = false;
                break;
            }
        }
        LLMPromptResultPayload after = promptResult(p, simplePrompt("lab.life02." + System.nanoTime(), false));
        boolean answers = after != null && "COMPLETED".equals(after.status()) && !after.text().isBlank();
        return cycles && answers
                ? pass(id, "two stop/start cycles, then a prompt completed")
                : fail(id, "cycles=" + cycles + " answers=" + answers);
    }

    private static AcceptanceOutcome failureRecovery(LabWeavingProbe p) throws Exception {
        return recoverFromOutage(p);
    }

    private static AcceptanceOutcome recoverFromOutage(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-03";
        if (!"recover".equals(LabAcceptanceFixture.mode())
                && !"sequence".equals(LabAcceptanceFixture.mode())) {
            return skip(id, "needs an upstream that fails once and then recovers; run with "
                    + "-PtianshuLabFixture=recover and legacyBaseUrl=" + LabAcceptanceFixture.BASE_URL);
        }
        if (!awaitCloud(p, 120_000L)) {
            return skip(id, NOT_READY);
        }
        LLMPromptResultPayload first = promptResult(p, simplePrompt("lab.life03.a." + System.nanoTime(), false));
        boolean failed = first != null && "FAILED".equals(first.status());
        LLMPromptResultPayload second = promptResult(p, simplePrompt("lab.life03.b." + System.nanoTime(), false));
        boolean recovered = second != null && "COMPLETED".equals(second.status()) && !second.text().isBlank();
        return failed && recovered
                ? pass(id, "the outage answered " + first.errorCode() + " and the next request completed")
                : fail(id, "first=" + (first == null ? "none" : first.status() + "/" + first.errorCode())
                        + " second=" + (second == null ? "none" : second.status() + "/" + second.errorCode()));
    }

    private static AcceptanceOutcome credentialMasking(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-04";
        List<String> texts = new ArrayList<>();
        p.moduleService().ifPresent(service -> {
            texts.add(String.valueOf(service.snapshot()));
            texts.add(String.valueOf(service.usageSnapshot()));
        });
        texts.add(String.valueOf(p.moduleSnapshot()));
        texts.add(String.valueOf(runtimeStatus(p)));
        for (String text : texts) {
            if (text.toLowerCase().contains("sk-") || text.toLowerCase().contains("bearer ")) {
                return fail(id, "a credential-shaped string appeared in status text: " + text);
            }
        }
        return pass(id, "status, snapshot and usage text carry no key or authorization header");
    }

    private static AcceptanceOutcome threadCleanup(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-05";
        Optional<LlmModuleService> service = p.moduleService();
        if (service.isEmpty()) {
            return skip(id, "LlmModuleService is not in the registry");
        }
        int before = countThreads("tianshu-llm");
        service.get().unload();
        boolean stopped = p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L);
        Thread.sleep(1_000L);
        int after = countThreads("tianshu-llm");
        service.get().load();
        p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L);
        if (!stopped) {
            return fail(id, "the lane never reached STOPPED");
        }
        return after == 0
                ? pass(id, "weaving-owned threads went " + before + " -> 0 after the lane stopped")
                : fail(id, after + " tianshu-llm thread(s) were still alive after stop");
    }

    private static AcceptanceOutcome mainThreadResponsiveness(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-06";
        if (!cloudReady(p)) {
            return skip(id, NOT_READY);
        }
        String requestId = newUid(id);
        var request = usesProtocolFixture() ? prompt(requestId, id, true, 256, false, null, null) : simplePrompt(requestId, true);
        LabWeavingProbe.Pending stream = p.advancedPromptAsync(request);
        List<Long> samples = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 8_000L;
        try {
            while (System.currentTimeMillis() < deadline) {
                long started = System.nanoTime();
                try {
                    AcceptanceEnvironment.readGame(game -> game.playerId());
                } catch (RuntimeException blocked) {
                    return fail(id, "the client thread stopped answering while a request was in flight: "
                            + blocked.getMessage());
                }
                samples.add((System.nanoTime() - started) / 1_000_000L);
                if (stream.awaitPayload(LLMPromptResultPayload.class, 400L)) {
                    break;
                }
            }
        } finally {
            stream.close();
        }
        if (samples.size() < 3) {
            return fail(id, "only " + samples.size() + " sample(s); the client thread was never observed");
        }
        List<Long> sorted = new ArrayList<>(samples);
        java.util.Collections.sort(sorted);
        long worst = sorted.get(sorted.size() - 1);
        long median = sorted.get(sorted.size() / 2);
        // A blocked render thread shows up as seconds, not tens of milliseconds; 500 ms is a sanity
        // bound for "the request did not take the game thread", not an agreed performance gate.
        return worst < 500L
                ? pass(id, sorted.size() + " client-thread reads while a stream was in flight: median="
                        + median + " ms worst=" + worst + " ms (sanity bound 500 ms, not a performance gate)")
                : fail(id, "a client-thread read took " + worst + " ms while a request was in flight");
    }

    private static AcceptanceOutcome memory(LabWeavingProbe p) throws Exception {
        String id = "W-LIFE-07";
        if (usesProtocolFixture() && "cycles".equals(System.getenv("TIANSHU_LAB_RESOURCE_PHASE"))) {
            return resourceCycles(p, id);
        }
        Runtime runtime = Runtime.getRuntime();
        long before = runtime.totalMemory() - runtime.freeMemory();
        if (cloudReady(p)) {
            promptResult(p, simplePrompt("lab.life07." + System.nanoTime(), false));
        }
        System.gc();
        Thread.sleep(200L);
        long after = runtime.totalMemory() - runtime.freeMemory();
        return pass(id, "used heap " + (before / (1024 * 1024)) + " MB -> " + (after / (1024 * 1024))
                + " MB around one request; no threshold was agreed, so this is a record only");
    }

    private static AcceptanceOutcome resourceCycles(LabWeavingProbe p, String id) throws Exception {
        var service = p.moduleService().orElseThrow();
        if (!awaitCloud(p, 30_000L)) return skip(id, NOT_READY);
        var heap = java.lang.management.ManagementFactory.getMemoryMXBean();
        var samples = new ArrayList<String>();
        for (int cycle = 1; cycle <= 5; cycle++) {
            String uid = newUid("resource");
            long before = heap.getHeapMemoryUsage().getUsed();
            long peak = before;
            try {
                cache(p, LLMCacheManagePayload.registerLibrary(uid, "labacc", "PRIVATE", List.of()));
                var entry = upsert(p, uid, "entry", "resource-cycle", null);
                if (entry == null || !entry.success()) return fail(id, "Failed to populate the resource-cycle library");
                for (int i = 0; i < 8; i++) {
                    var request = prompt(newUid(id), "resource-cycle", true, 64, false, null, null);
                    try (var pending = p.advancedPromptAsync(request)) {
                        var found = cache(p, LLMCacheManagePayload.searchUid(uid, "resource-cycle", 1, 0.0f));
                        if (found == null || !hitsContain(found, "resource-cycle")
                                || !pending.awaitPayload(LLMPromptResultPayload.class, PROMPT_TIMEOUT)) {
                            return fail(id, "Search or generation did not finish in cycle " + cycle);
                        }
                        var result = pending.snapshot().first(LLMPromptResultPayload.class);
                        if (!result.isCompleted() || !"matrix-text".equals(result.text())) return fail(id, "Unexpected generation");
                    }
                    peak = Math.max(peak, heap.getHeapMemoryUsage().getUsed());
                }
            } finally {
                cleanup(p, uid);
            }
            service.unload();
            try {
                if (!p.awaitModuleState(LlmRuntimeState.STOPPED, 20_000L)) return fail(id, "Stop timed out");
                long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                while (countThreads("tianshu-llm") > 0 && System.nanoTime() < until) Thread.sleep(25);
                int workers = countThreads("tianshu-llm");
                if (workers != 0) return fail(id, "Workers remaining after cycle " + cycle + ": " + workers);
                samples.add(cycle + "=" + before + "/" + peak + "/" + heap.getHeapMemoryUsage().getUsed() + "/" + workers);
            } finally {
                service.load();
            }
            if (!p.awaitModuleState(LlmRuntimeState.RUNNING, 60_000L)) return fail(id, "Restart timed out");
        }
        var retry = promptResult(p, prompt(newUid(id), "resource-cycle", false, 64, false, null, null));
        if (retry == null || !retry.isCompleted()) return fail(id, "Request after final restart failed");
        return pass(id, "5 unload/reload cycles, 40 searches and 40 streams; heap bytes before/sampled peak/stopped and remaining workers: "
                + String.join(", ", samples));
    }

    private static AcceptanceOutcome loaderParity(LabWeavingProbe p) {
        String id = "W-LIFE-08";
        boolean fabric = classPresent("net.fabricmc.loader.api.FabricLoader");
        boolean neoforge = classPresent("net.neoforged.fml.loading.FMLLoader");
        if (fabric == neoforge) {
            return fail(id, fabric
                    ? "both loader APIs are on the classpath; the run is not attributable to one loader"
                    : "neither loader API is on the classpath");
        }
        String loader = fabric ? "fabric" : "neoforge";
        String expected = System.getProperty("tianshu.lab.acceptance.loader", "").trim();
        if (!expected.isEmpty() && !expected.equalsIgnoreCase(loader)) {
            return fail(id, "expected " + expected + " but this process is " + loader);
        }
        return pass(id, "this run is " + loader + "; the other loader must produce its own report");
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name, false, WeavingAcceptanceCases.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }
}
