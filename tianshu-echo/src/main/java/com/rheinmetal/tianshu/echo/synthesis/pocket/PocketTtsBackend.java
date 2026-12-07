package com.rheinmetal.tianshu.echo.synthesis.pocket;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.LocalTtsBackend;
import com.rheinmetal.tianshu.echo.synthesis.TtsAudioSink;
import com.rheinmetal.tianshu.echo.synthesis.TtsCodecExecution;
import com.rheinmetal.tianshu.echo.synthesis.TtsPcm16AudioConverter;
import com.rheinmetal.tianshu.echo.synthesis.TtsResolvedModel;
import com.rheinmetal.tianshu.echo.synthesis.TtsWaveformOutput;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Pocket-TTS-ZH-4L backend. Complete-result delivery synthesizes one waveform; streaming delivery
 * overlaps FlowLM generation with Mimi decode on the shared codec lane.
 */
public final class PocketTtsBackend implements LocalTtsBackend {
    private static final List<String> REQUIRED_FILES = List.of(
            "conditioner.onnx",
            "flowlm_prefill.onnx",
            "flowlm_step.onnx",
            "flowlm_shared.data",
            "mimi_encode.onnx",
            "mimi_decode_int8.onnx",
            "ort_glue.npz",
            "tokenizer.model"
    );

    private final IGameEnvironment env;
    private final TtsCodecExecution codecExecution;
    private PocketTtsService service;
    private boolean initialized;
    private volatile boolean interrupted;
    private int sampleRate;
    private VoiceKey cachedVoiceKey;
    private float[][] cachedVoiceConditioning;

    public PocketTtsBackend(IGameEnvironment env, TtsCodecExecution codecExecution) {
        this.env = env;
        this.codecExecution = codecExecution;
    }

    @Override
    public synchronized boolean initialize(TtsResolvedModel model) {
        shutdown();
        boolean ready = false;
        try {
            Path modelDir = model.modelDir();
            for (String required : REQUIRED_FILES) {
                if (!Files.isRegularFile(modelDir.resolve(required))) {
                    throw new IllegalStateException("POCKET_TTS_MODEL_INCOMPLETE: " + modelDir.resolve(required));
                }
            }
            service = new PocketTtsService(env, modelDir, InferenceResourcePolicy.systemDefault(), codecExecution);
            sampleRate = service.sampleRate();
            initialized = true;
            env.info("Pocket-TTS backend initialized, sampleRate=" + sampleRate + "Hz");
            ready = true;
            return true;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("Pocket-TTS backend initialization failed", failure);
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
    public synchronized boolean preloadVoice(TtsVoiceProfile voiceProfile) {
        if (!isInitialized() || voiceProfile == null) {
            return false;
        }
        try {
            voiceConditioning(service, voiceProfile);
            return true;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("Pocket-TTS voice preload failed", failure);
            return false;
        }
    }

    @Override
    public void synthesize(TtsRequest request, TtsAudioSink sink) {
        PocketTtsService current = service;
        if (!initialized || current == null) {
            throw new IllegalStateException("Pocket-TTS backend is not initialized");
        }
        interrupted = false;
        TtsVoiceProfile voice = request.voiceProfile();
        try {
            boolean stream = sink.preferredSynthesisMode() == TtsSynthesisMode.STREAMING && codecExecution != null;
            var output = new TtsWaveformOutput(sink, sampleRate, request,
                    stream ? TtsSynthesisMode.STREAMING : TtsSynthesisMode.FULL, this::isInterrupted);
            float[][] conditioning = voiceConditioning(current, voice);
            if (stream) {
                current.synthesizeStreaming(request.text(), conditioning, output::write, this::isInterrupted);
            } else {
                float[][] audio = current.synthesizeToWaveform(request.text(), conditioning, this::isInterrupted);
                output.write(TtsPcm16AudioConverter.downmixToMono(audio));
            }
            output.finish();
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("Pocket-TTS synthesis failed requestId=" + request.requestId(), failure);
            throw new IllegalStateException("Pocket-TTS synthesis failed", failure);
        }
    }

    private synchronized float[][] voiceConditioning(PocketTtsService current, TtsVoiceProfile voice) throws Exception {
        if (voice.voiceSample() != null && !voice.voiceSample().isBlank()) {
            Path path = Path.of(voice.voiceSample()).toAbsolutePath().normalize();
            VoiceKey key = new VoiceKey(path.toString(), Files.size(path), Files.getLastModifiedTime(path).toMillis(), 0);
            if (key.equals(cachedVoiceKey) && cachedVoiceConditioning != null) {
                return cachedVoiceConditioning;
            }
            float[][] conditioning = current.prepareVoice(path);
            cachedVoiceKey = key;
            cachedVoiceConditioning = conditioning;
            return conditioning;
        }
        if (voice.referenceAudio().length > 0) {
            int hash = Arrays.hashCode(voice.referenceAudio()) * 31 + voice.referenceSampleRate();
            VoiceKey key = new VoiceKey("", 0L, 0L, hash);
            if (key.equals(cachedVoiceKey) && cachedVoiceConditioning != null) {
                return cachedVoiceConditioning;
            }
            float[][] conditioning = current.prepareVoice(voice.referenceAudio(), voice.referenceSampleRate());
            cachedVoiceKey = key;
            cachedVoiceConditioning = conditioning;
            return conditioning;
        }
        throw new IllegalStateException("Pocket-TTS requires a reference voice sample");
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
        PocketTtsService current = service;
        service = null;
        initialized = false;
        sampleRate = 0;
        cachedVoiceKey = null;
        cachedVoiceConditioning = null;
        if (current != null) {
            current.close();
        }
    }

    private record VoiceKey(String path, long size, long modified, int referenceHash) {
    }
}
