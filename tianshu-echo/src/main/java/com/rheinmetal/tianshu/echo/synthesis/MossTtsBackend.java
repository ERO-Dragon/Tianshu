package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.echo.TtsModuleId;

import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.synthesis.moss.MossTtsService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

public final class MossTtsBackend implements LocalTtsBackend {
    private final IGameEnvironment env;
    private MossTtsService service;
    private boolean initialized;
    private volatile boolean interrupted;
    private int sampleRate;
    private Path voiceSamplePath;
    private CachedMossVoice cachedVoice;
    private final TtsCodecExecution codecExecution;

    public MossTtsBackend(IGameEnvironment env, TtsCodecExecution codecExecution) {
        this.env = env;
        this.codecExecution = codecExecution;
    }

    @Override
    public synchronized boolean initialize(TtsResolvedModel model) {
        shutdown();
        boolean ready = false;
        try {
            Path modelRootDir = model.modelDir();
            // Nothing is created here on purpose: the model service owns installation, and creating
            // the folder made "directory exists" disagree with "model installed" while leaving an
            // empty directory behind after every attempt to load a model that was never downloaded.
            // A missing directory therefore falls through to the runtime's model-not-installed failure.
            service = new MossTtsService(env, modelRootDir, codecExecution);
            service.init();
            sampleRate = service.getSampleRate();
            initialized = true;
            env.info("MOSS-TTS backend initialized, sampleRate=" + sampleRate + "Hz");
            ready = true;
            return true;
        } catch (Throwable t) {
            TtsRuntimeFailurePolicy.rethrowFatal(t);
            env.error("MOSS-TTS backend initialization failed", t);
            return false;
        } finally {
            // rethrowFatal leaves this method with a fatal Throwable before the catch body can clean
            // up, so the release has to sit in a finally; it is also the single owner for the plain
            // "initialize returned false" outcome.
            if (!ready) {
                shutdown();
            }
        }
    }

    @Override
    public boolean isInitialized() {
        return initialized && service != null;
    }

    @Override
    public int sampleRate() {
        return sampleRate;
    }

    @Override
    public synchronized int contextualSentenceLimit(List<String> sentences) {
        MossTtsService current = service;
        return !initialized || current == null ? 1 : current.contextualSentenceLimit(sentences);
    }

    @Override
    public synchronized boolean preloadVoice(com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile voiceProfile) {
        MossTtsService current = service;
        if (!initialized || current == null) {
            return false;
        }
        try {
            setVoiceSamplePath(voiceProfile == null ? "" : voiceProfile.voiceSample());
            resolvePromptAudioCodes(current, () -> false);
            return true;
        } catch (Throwable throwable) {
            TtsRuntimeFailurePolicy.rethrowFatal(throwable);
            env.error("MOSS-TTS default voice preload failed", throwable);
            return false;
        }
    }

    @Override
    public void synthesize(TtsRequest request, TtsAudioSink sink) {
        if (sink.isCancellationRequested()) {
            return;
        }
        MossTtsService current = service;
        if (!initialized || current == null) {
            throw new IllegalStateException("MOSS-TTS backend is not initialized");
        }
        interrupted = false;
        BooleanSupplier cancelled = () -> isInterrupted() || sink.isCancellationRequested();
        setVoiceSamplePath(request.voiceProfile().voiceSample());
        env.info("MOSS-TTS synthesis started requestId=" + request.requestId());
        try {
            if (cancelled.getAsBoolean()) {
                env.info("MOSS-TTS synthesis interrupted before synthesis requestId=" + request.requestId());
                return;
            }
            List<List<Integer>> promptAudioCodes = resolvePromptAudioCodes(current, cancelled);
            if (cancelled.getAsBoolean()) {
                env.info("MOSS-TTS synthesis interrupted after prompt preparation requestId=" + request.requestId());
                return;
            }
            boolean complete = sink.delivery() == TtsAudioDelivery.COMPLETE_RESULT;
            TtsSynthesisMode mode = complete ? TtsSynthesisMode.FULL : sink.preferredSynthesisMode();
            var output = new TtsWaveformOutput(sink, sampleRate, request, mode, cancelled);
            if (mode == TtsSynthesisMode.STREAMING) {
                synthesizeStreaming(current, request, promptAudioCodes, output, cancelled);
            } else {
                float[][] audio = complete
                        ? current.synthesizeToWaveformResilient(request.text(), promptAudioCodes, cancelled)
                        : current.synthesizeToWaveform(request.text(), promptAudioCodes, cancelled);
                output.write(TtsPcm16AudioConverter.downmixToMono(audio));
            }
            output.finish();
            if (cancelled.getAsBoolean()) {
                env.info("MOSS-TTS synthesis interrupted requestId=" + request.requestId());
            } else {
                env.info("MOSS-TTS synthesis completed requestId=" + request.requestId());
            }
        } catch (CancellationException cancelledException) {
            if (!cancelled.getAsBoolean()) {
                throw cancelledException;
            }
        } catch (Throwable t) {
            TtsRuntimeFailurePolicy.rethrowFatal(t);
            env.error("MOSS-TTS synthesis failed requestId=" + request.requestId(), t);
            throw new IllegalStateException("MOSS-TTS synthesis failed", t);
        }
    }

    private void synthesizeStreaming(
            MossTtsService current,
            TtsRequest request,
            List<List<Integer>> promptAudioCodes,
            TtsWaveformOutput output,
            BooleanSupplier cancelled
    ) throws Exception {
        current.synthesizeStreaming(request.text(), promptAudioCodes, new MossTtsService.StreamingAudioCallback() {
            @Override
            public void onChunkAudio(float[][] audio, int chunkIndex, int totalChunks) {
                onChunkAudio(audio, chunkIndex, totalChunks, new MossTtsService.StreamingChunkMetadata(0L, 0L, 0L));
            }

            @Override
            public void onChunkAudio(
                    float[][] audio,
                    int chunkIndex,
                    int totalChunks,
                    MossTtsService.StreamingChunkMetadata metadata
            ) {
                if (cancelled.getAsBoolean()) {
                    return;
                }
                output.write(TtsPcm16AudioConverter.downmixToMono(audio));
                env.diagnostics().publish(DiagnosticEvent.now(
                        TtsModuleId.VALUE,
                        "MOSS_TTS_STREAM_CHUNK",
                        DiagnosticSeverity.DEBUG,
                        DiagnosticPrivacy.REDACTED,
                        java.util.Map.of(
                                "requestId", request.requestId(),
                                "chunkIndex", Integer.toString(chunkIndex),
                                "totalChunks", Integer.toString(totalChunks),
                                "pcmDurationMillis", Long.toString(metadata.pcmDurationMillis()),
                                "generationElapsedMillis", Long.toString(metadata.generationElapsedMillis()),
                                "interChunkIntervalMillis", Long.toString(metadata.interChunkIntervalMillis())
                        )
                ));
            }
        }, cancelled);
    }

    @Override
    public void interrupt() {
        interrupted = true;
    }

    private boolean isInterrupted() {
        return interrupted;
    }

    @Override
    public synchronized void shutdown() {
        interrupted = true;
        MossTtsService current = service;
        service = null;
        initialized = false;
        sampleRate = 0;
        cachedVoice = null;
        voiceSamplePath = null;
        if (current != null) {
            try {
                current.close();
            } catch (Throwable throwable) {
                TtsRuntimeFailurePolicy.rethrowFatal(throwable);
                env.error("MOSS-TTS backend shutdown failed", throwable);
            }
        }
    }

    private void setVoiceSamplePath(String voiceSample) {
        Path normalizedPath = voiceSample == null || voiceSample.isBlank() ? null : Path.of(voiceSample).toAbsolutePath().normalize();
        if (voiceSamplePath == null ? normalizedPath != null : !voiceSamplePath.equals(normalizedPath)) {
            voiceSamplePath = normalizedPath;
            cachedVoice = null;
        }
    }

    private List<List<Integer>> resolvePromptAudioCodes(
            MossTtsService current,
            BooleanSupplier cancellationRequested
    ) throws Exception {
        if (cancellationRequested.getAsBoolean()) {
            throw new CancellationException("MOSS voice preparation was cancelled");
        }
        MossVoiceSource source = MossVoiceSource.fromPath(voiceSamplePath);
        if (source == null) {
            cachedVoice = null;
            return null;
        }
        CachedMossVoice cached = cachedVoice;
        if (cached != null && cached.matches(source)) {
            if (cancellationRequested.getAsBoolean()) {
                throw new CancellationException("MOSS voice preparation was cancelled");
            }
            return cached.promptAudioCodes();
        }
        env.info("MOSS-TTS encoding selected voice sample: " + source.path());
        List<List<Integer>> promptAudioCodes = current.encodePromptAudioCodes(source.path(), cancellationRequested);
        if (cancellationRequested.getAsBoolean()) {
            throw new CancellationException("MOSS voice preparation was cancelled");
        }
        cachedVoice = new CachedMossVoice(source, deepImmutableCopy(promptAudioCodes));
        env.info("MOSS-TTS selected voice cached, frames=" + cachedVoice.promptAudioCodes().size());
        return cachedVoice.promptAudioCodes();
    }

    private List<List<Integer>> deepImmutableCopy(List<List<Integer>> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        List<List<Integer>> copy = new ArrayList<>(codes.size());
        for (List<Integer> frame : codes) {
            copy.add(Collections.unmodifiableList(new ArrayList<>(frame)));
        }
        return Collections.unmodifiableList(copy);
    }

    private record MossVoiceSource(Path path, long lastModifiedMillis, long size) {
        private static MossVoiceSource fromPath(Path path) throws Exception {
            if (path == null) {
                return null;
            }
            Path normalizedPath = path.toAbsolutePath().normalize();
            if (!Files.isRegularFile(normalizedPath)) {
                return null;
            }
            BasicFileAttributes attributes = Files.readAttributes(normalizedPath, BasicFileAttributes.class);
            return new MossVoiceSource(normalizedPath, attributes.lastModifiedTime().toMillis(), attributes.size());
        }
    }

    private record CachedMossVoice(MossVoiceSource source, List<List<Integer>> promptAudioCodes) {
        private boolean matches(MossVoiceSource other) {
            return source.equals(other);
        }
    }
}
