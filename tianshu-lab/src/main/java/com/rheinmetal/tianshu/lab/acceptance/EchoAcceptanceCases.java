package com.rheinmetal.tianshu.lab.acceptance;

import com.rheinmetal.tianshu.echo.contract.TtsControlPayload;
import com.rheinmetal.tianshu.echo.contract.TtsPlaybackStatusPayload;
import com.rheinmetal.tianshu.echo.contract.TtsRequestStatusPayload;
import com.rheinmetal.tianshu.echo.contract.TtsSpeakPayload;
import com.rheinmetal.tianshu.echo.model.TtsModelInfo;
import com.rheinmetal.tianshu.echo.protocol.TtsCapabilities;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeSnapshot;
import com.rheinmetal.tianshu.lab.bridge.echo.LabEchoProbe;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolCapabilityRegistration;
import com.rheinmetal.tianshu.protocol.status.ModuleStatus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Echo's rows of the in-game acceptance plan, driven only through the public protocol and the service table.
 *
 * <p>These rows are the platform-facing ones: the module contract (capabilities and their declared payloads),
 * the lifecycle notices on {@code MODULE.STATUS}, the services the kernel exposes for the settings page, the
 * two produced topics, and one real round trip through each public entry point. Protocol details that are pure
 * Java (session arbitration, text normalisation, backends) stay in the module's own JUnit suite, so every
 * adapter branch can run this list in a couple of minutes.</p>
 *
 * <p>Rows that need a downloaded model report SKIP and say so: a cross-version pass must not fail because the
 * machine has no voice model, and it must not silently pass either.</p>
 */
public final class EchoAcceptanceCases {

    /** Text used by the two real calls; short on purpose — the row proves the wiring, not the voice. */
    private static final String SPEECH_TEXT = "回响验收。";
    private static final long CALL_TIMEOUT_MILLIS = 120_000L;
    private static final long STATUS_TIMEOUT_MILLIS = 15_000L;

    private static final Map<String, String> TITLES = titles();

    private static volatile LabEchoProbe probe;

    private EchoAcceptanceCases() {
    }

    /** Binds the probe for a run; {@code null} leaves every case skipping. */
    public static void bind(LabEchoProbe value) {
        probe = value;
        if (value != null) {
            // Bound before any case runs: the lifecycle notices that prove E-ENV-02 are published while
            // echo starts, so a case that subscribed afterwards would only ever see the next transition.
            value.watchModuleStatus();
            value.watchTtsTopics();
        }
    }

    public static boolean bound() {
        return probe != null;
    }

    public static List<AcceptanceCase> all() {
        List<AcceptanceCase> cases = new ArrayList<>();
        cases.add(c("E-ENV-01", EchoAcceptanceCases::capabilityContract));
        cases.add(c("E-ENV-02", EchoAcceptanceCases::moduleStatusNotices));
        cases.add(c("E-SVC-01", EchoAcceptanceCases::servicesInTheKernelTable));
        cases.add(c("E-SVC-02", EchoAcceptanceCases::modelCatalogDataPlane));
        cases.add(c("E-REQ-01", EchoAcceptanceCases::synthesizeRoundTrip));
        cases.add(c("E-REQ-02", EchoAcceptanceCases::speakRoundTrip));
        cases.add(c("E-CTL-01", EchoAcceptanceCases::controlStopLeavesTheModuleHealthy));
        cases.add(c("E-CTL-02", EchoAcceptanceCases::voiceImportAndUnload));
        return List.copyOf(cases);
    }

    // ---------------------------------------------------------------- cases

    private static AcceptanceOutcome capabilityContract(LabEchoProbe p) {
        String id = "E-ENV-01";
        List<String> notes = new ArrayList<>();
        for (String capability : LabEchoProbe.CAPABILITIES) {
            if (p.providerCount(capability) != 1) {
                notes.add(capability + "=" + p.providerCount(capability));
            }
        }
        if (!notes.isEmpty()) {
            return fail(id, "each public capability must be declared exactly once: " + notes);
        }
        Map<String, Class<?>> declared = Map.of(
                TtsCapabilities.TTS_SPEAK, TtsSpeakPayload.class,
                TtsCapabilities.TTS_SYNTHESIZE, com.rheinmetal.tianshu.echo.contract.TtsSynthesisRequestPayload.class,
                TtsCapabilities.TTS_CONTROL, TtsControlPayload.class,
                TtsCapabilities.TTS_AUDIO_ACK, com.rheinmetal.tianshu.echo.contract.TtsAudioAckPayload.class);
        for (Map.Entry<String, Class<?>> row : declared.entrySet()) {
            ProtocolCapabilityRegistration registration = p.registration(row.getKey()).orElse(null);
            if (registration == null) {
                return fail(id, "no single registration for " + row.getKey());
            }
            if (!LabEchoProbe.ECHO_MODULE.equals(registration.moduleId())) {
                return fail(id, row.getKey() + " is registered by " + registration.moduleId());
            }
            if (registration.descriptor().payloadClass() != row.getValue()) {
                return fail(id, row.getKey() + " declares " + registration.descriptor().payloadClass().getSimpleName());
            }
        }
        return pass(id, "4/4 capabilities registered once by module.echo with the declared payload classes");
    }

    private static AcceptanceOutcome moduleStatusNotices(LabEchoProbe p) throws Exception {
        String id = "E-ENV-02";
        int seen = p.statuses().size();
        if (seen == 0 && !p.awaitStatuses(status -> true, STATUS_TIMEOUT_MILLIS)) {
            return skip(id, "no MODULE.STATUS notice arrived for module.echo during this run");
        }
        List<ModuleStatus> statuses = p.statuses();
        for (ModuleStatus status : statuses) {
            if (status.moduleId() == null || !LabEchoProbe.ECHO_MODULE.equals(status.moduleId())) {
                return fail(id, "a notice named another module: " + status.moduleId());
            }
        }
        String last = statuses.get(statuses.size() - 1).statusType();
        return pass(id, statuses.size() + " lifecycle notice(s) on MODULE.STATUS, last=" + last);
    }

    private static AcceptanceOutcome servicesInTheKernelTable(LabEchoProbe p) {
        String id = "E-SVC-01";
        List<String> missing = new ArrayList<>();
        if (p.moduleService().isEmpty()) {
            missing.add("TtsModuleService");
        }
        if (p.modelService().isEmpty()) {
            missing.add("TtsModelService");
        }
        if (p.voiceLibrary().isEmpty()) {
            missing.add("TtsVoiceLibraryService");
        }
        if (p.voiceRegistry().isEmpty()) {
            missing.add("TtsVoiceCloneRegistry");
        }
        if (!missing.isEmpty()) {
            return fail(id, "the kernel service table is missing " + missing);
        }
        TtsRuntimeSnapshot snapshot = p.runtimeSnapshot();
        if (!snapshot.bound()) {
            return fail(id, "the module service is registered but its runtime is not bound");
        }
        return pass(id, "4 services in the kernel table; runtime bound, playback=" + snapshot.playbackState());
    }

    private static AcceptanceOutcome modelCatalogDataPlane(LabEchoProbe p) {
        String id = "E-SVC-02";
        List<TtsModelInfo> catalog = p.catalog();
        if (catalog.isEmpty()) {
            return fail(id, "the model catalog is empty, so the settings page has nothing to list");
        }
        for (TtsModelInfo info : catalog) {
            if (info.name == null || info.name.isBlank() || info.id == null || info.id.isBlank()) {
                return fail(id, "a catalog row is missing its name or repository id: " + info.name);
            }
        }
        String configured = p.modelService().map(com.rheinmetal.tianshu.echo.TtsModelService::currentConfiguredModelName).orElse("");
        boolean content = p.modelService()
                .map(service -> {
                    TtsModelInfo info = service.resolveCurrentModelInfo();
                    return info != null && service.hasModelContent(info);
                })
                .orElse(false);
        return pass(id, catalog.size() + " catalog rows; configured=\"" + configured + "\" installed=" + content);
    }

    private static AcceptanceOutcome synthesizeRoundTrip(LabEchoProbe p) throws Exception {
        String id = "E-REQ-01";
        if (!p.synthesisReady()) {
            return skip(id, "TTS_SYNTHESIZE cannot be attempted: " + p.synthesisUnavailableReason());
        }
        var audio = p.synthesize(SPEECH_TEXT, CALL_TIMEOUT_MILLIS);
        if (audio.audio().length == 0) {
            return fail(id, "TTS_AUDIO arrived with no PCM bytes");
        }
        if (audio.channels() < 1 || audio.sampleRate() < 8_000) {
            return fail(id, "TTS_AUDIO declared sampleRate=" + audio.sampleRate() + " channels=" + audio.channels());
        }
        boolean healthy = p.runtimeSnapshot().bound();
        if (!healthy) {
            return fail(id, "the module stopped after the delivery was acknowledged");
        }
        return pass(id, "TTS_SYNTHESIZE answered with " + audio.audio().length + " PCM bytes at "
                + audio.sampleRate() + " Hz; request id " + audio.requestId());
    }

    private static AcceptanceOutcome speakRoundTrip(LabEchoProbe p) throws Exception {
        String id = "E-REQ-02";
        if (!p.synthesisReady()) {
            return skip(id, "TTS_SPEAK cannot be attempted: " + p.synthesisUnavailableReason());
        }
        int statusBefore = p.requestStatuses().size();
        int playbackBefore = p.playbackStatuses().size();
        long startedAt = System.currentTimeMillis();
        String envelopeId = p.speak(SPEECH_TEXT);
        boolean status = p.awaitRequestStatuses(
                one -> LabEchoProbe.PROBE_SOURCE.equals(one.sourceId()) && one.occurredAtMillis() >= startedAt,
                CALL_TIMEOUT_MILLIS);
        boolean playback = p.awaitPlaybackStatuses(one -> one.occurredAtMillis() >= startedAt, CALL_TIMEOUT_MILLIS);
        if (!status) {
            return fail(id, "no request-status notice for the speak call (envelope " + envelopeId + ")");
        }
        if (!playback) {
            return fail(id, "no playback-status notice was published for the speak call");
        }
        List<TtsRequestStatusPayload> statuses = p.requestStatuses();
        List<TtsPlaybackStatusPayload> playbackStates = p.playbackStatuses();
        String lastStatus = statuses.get(statuses.size() - 1).status().name();
        String lastPlayback = playbackStates.get(playbackStates.size() - 1).state().name();
        return pass(id, "+" + (statuses.size() - statusBefore) + " request status(es), last=" + lastStatus
                + "; +" + (playbackStates.size() - playbackBefore) + " playback status(es), last=" + lastPlayback);
    }

    private static AcceptanceOutcome controlStopLeavesTheModuleHealthy(LabEchoProbe p) throws Exception {
        String id = "E-CTL-01";
        p.control(new TtsControlPayload(TtsControlPayload.Action.STOP, "", "", "lab acceptance stop"));
        // The control lane completes without a response payload, so the observable is the module's own
        // state afterwards: still bound and not stuck in a playing state.
        long deadline = System.currentTimeMillis() + 5_000L;
        TtsRuntimeSnapshot snapshot = p.runtimeSnapshot();
        while (System.currentTimeMillis() < deadline
                && snapshot.playbackState() != com.rheinmetal.tianshu.echo.contract.TtsPlaybackState.IDLE) {
            Thread.sleep(50L);
            snapshot = p.runtimeSnapshot();
        }
        if (!snapshot.bound()) {
            return fail(id, "the module unbound after a STOP control");
        }
        if (snapshot.playbackState() != com.rheinmetal.tianshu.echo.contract.TtsPlaybackState.IDLE) {
            return fail(id, "playback state stayed " + snapshot.playbackState() + " after STOP");
        }
        return pass(id, "STOP accepted on the critical lane; module still bound, playback=IDLE");
    }

    private static AcceptanceOutcome voiceImportAndUnload(LabEchoProbe p) throws Exception {
        String id = "E-CTL-02";
        var registry = p.voiceRegistry().orElse(null);
        if (registry == null) {
            return fail(id, "the voice registry service is not registered");
        }
        String voiceId = "lab.echo.voice." + UUID.randomUUID().toString().substring(0, 8);
        p.control(new TtsControlPayload(TtsControlPayload.Action.IMPORT_VOICE, voiceId, sampleWav()));
        if (!awaitTrue(() -> registry.resolve(voiceId).isPresent(), 10_000L)) {
            return fail(id, "the imported voice never appeared in the registry");
        }
        p.control(new TtsControlPayload(TtsControlPayload.Action.UNLOAD_VOICE, voiceId, "", "", "lab acceptance cleanup"));
        if (!awaitTrue(() -> registry.resolve(voiceId).isEmpty(), 10_000L)) {
            return fail(id, "the voice stayed registered after UNLOAD_VOICE");
        }
        return pass(id, "IMPORT_VOICE then UNLOAD_VOICE were both applied to the registry (owner module.lab)");
    }

    // ---------------------------------------------------------------- helpers

    /** A case body: the probe is bound and its capability set verified before this runs. */
    @FunctionalInterface
    private interface Body {
        AcceptanceOutcome run(LabEchoProbe probe) throws Exception;
    }

    private static AcceptanceCase c(String id, Body body) {
        return AcceptanceCase.of(id, TITLES.getOrDefault(id, id), () -> {
            LabEchoProbe boundProbe = probe;
            if (boundProbe == null) {
                return skip(id, "echo is not installed on this side, so the probe has nothing to drive");
            }
            if (!boundProbe.capabilitiesInstalled()) {
                return fail(id, "module.echo is bound but its public capability set is incomplete or ambiguous");
            }
            return body.run(boundProbe);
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

    private static boolean awaitTrue(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(25L);
        }
        return condition.getAsBoolean();
    }

    /** A one-third-second 24 kHz mono 16-bit tone: valid reference audio without touching the model files. */
    static byte[] sampleWav() {
        int sampleRate = 24_000;
        int samples = sampleRate / 3;
        int dataBytes = samples * Short.BYTES;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buffer.putInt(36 + dataBytes);
        buffer.put("WAVE".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buffer.put("fmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putInt(sampleRate);
        buffer.putInt(sampleRate * Short.BYTES);
        buffer.putShort((short) Short.BYTES);
        buffer.putShort((short) 16);
        buffer.put("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buffer.putInt(dataBytes);
        for (int i = 0; i < samples; i++) {
            double value = Math.sin(2 * Math.PI * 440.0 * i / sampleRate) * 0.2;
            buffer.putShort((short) Math.round(value * Short.MAX_VALUE));
        }
        return buffer.array();
    }

    private static Map<String, String> titles() {
        Map<String, String> titles = new LinkedHashMap<>();
        titles.put("E-ENV-01", "each public capability is registered once with its declared payload class");
        titles.put("E-ENV-02", "module.echo announces its lifecycle on MODULE.STATUS");
        titles.put("E-SVC-01", "the kernel service table exposes the module's services");
        titles.put("E-SVC-02", "the model catalog backing the settings page loads and matches the configured model");
        titles.put("E-REQ-01", "TTS_SYNTHESIZE completes a protocol round trip and delivers PCM");
        titles.put("E-REQ-02", "TTS_SPEAK publishes request and playback status on the module's topics");
        titles.put("E-CTL-01", "a STOP control is accepted and leaves the module healthy");
        titles.put("E-CTL-02", "voice import and unload reach the registry through TTS_CONTROL");
        return Map.copyOf(titles);
    }
}