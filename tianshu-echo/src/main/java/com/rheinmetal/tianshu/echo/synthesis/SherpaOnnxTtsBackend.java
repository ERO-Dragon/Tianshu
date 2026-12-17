package com.rheinmetal.tianshu.echo.synthesis;

import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudio;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;
import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;

public final class SherpaOnnxTtsBackend implements LocalTtsBackend {
    private final IGameEnvironment env;
    private final SherpaOnnxTtsConfigFactory configFactory;
    private OfflineTts tts;
    private TtsBackendType backendType;
    private volatile boolean initialized;
    private volatile boolean interrupted;
    private int sampleRate;
    private Path defaultReferencePath;
    private TtsReferenceAudio defaultReference;
    private final TtsReferenceAudioLoader audioLoader = new TtsReferenceAudioLoader();

    public SherpaOnnxTtsBackend(IGameEnvironment env) {
        this.env = env;
        this.configFactory = new SherpaOnnxTtsConfigFactory(env);
    }

    @Override
    public synchronized boolean initialize(TtsResolvedModel model) {
        shutdown();
        boolean ready = false;
        try {
            SherpaOnnxTtsConfigFactory.ResolvedConfig resolvedConfig = configFactory.build(model).orElse(null);
            if (resolvedConfig == null) {
                return false;
            }
            backendType = model.backendType();
            if (backendType == TtsBackendType.SHERPA_POCKET) {
                defaultReferencePath = model.modelDir().resolve(model.modelInfo().defaultVoiceSample).toAbsolutePath().normalize();
                defaultReference = audioLoader.loadMono(defaultReferencePath);
                if (defaultReference.isEmpty()) throw new IllegalArgumentException("Empty Pocket TTS reference audio");
            }
            tts = new OfflineTts(resolvedConfig.config());
            sampleRate = tts.getSampleRate();
            initialized = true;
            env.info("Sherpa ONNX TTS backend initialized, sampleRate=" + sampleRate + "Hz, speakers=" + tts.getNumSpeakers());
            ready = true;
            return true;
        } catch (Throwable t) {
            TtsRuntimeFailurePolicy.rethrowFatal(t);
            env.error("Sherpa ONNX TTS backend initialization failed", t);
            return false;
        } finally {
            // rethrowFatal leaves this method with a fatal Throwable before the catch body can clean
            // up, so the release has to sit in a finally; it is also the single owner for the plain
            // "initialize returned false" outcomes.
            if (!ready) {
                shutdown();
            }
        }
    }

    @Override
    public boolean isInitialized() {
        return initialized && tts != null;
    }

    @Override
    public int sampleRate() {
        return sampleRate;
    }

    @Override
    public synchronized void synthesize(TtsRequest request, TtsAudioSink sink) {
        if (sink.isCancellationRequested()) {
            return;
        }
        OfflineTts current = tts;
        if (!initialized || current == null) {
            throw new IllegalStateException("Sherpa ONNX TTS backend is not initialized");
        }
        interrupted = false;
        BooleanSupplier cancelled = () -> interrupted || sink.isCancellationRequested();
        float speed = request.voiceProfile().speed();
        int speakerId = request.voiceProfile().speakerId();
        env.info("Sherpa ONNX TTS synthesis started: " + request.text() + " (speed=" + speed + ", speaker=" + speakerId + ")");
        try {
            if (backendType == TtsBackendType.SHERPA_POCKET) {
                synthesizePocket(current, request, sink, cancelled);
                return;
            }
            current.generateWithCallback(request.text(), speakerId, speed, samples -> {
                if (cancelled.getAsBoolean()) {
                    return 0;
                }
                byte[] pcm = TtsPcm16AudioConverter.fromMonoFloat(samples);
                if (pcm.length > 0) {
                    sink.accept(pcm);
                }
                return 1;
            });
            if (cancelled.getAsBoolean()) {
                env.info("Sherpa ONNX TTS synthesis interrupted: " + request.text());
            } else {
                env.info("Sherpa ONNX TTS synthesis completed: " + request.text());
            }
        } catch (Throwable t) {
            TtsRuntimeFailurePolicy.rethrowFatal(t);
            env.error("Sherpa ONNX TTS synthesis failed: " + request.text(), t);
            throw new IllegalStateException("Sherpa ONNX TTS synthesis failed", t);
        }
    }

    private void synthesizePocket(
            OfflineTts current,
            TtsRequest request,
            TtsAudioSink sink,
            BooleanSupplier cancelled
    ) throws Exception {
        TtsVoiceProfile voice = request.voiceProfile();
        GenerationConfig generation = new GenerationConfig();
        float[] inline = voice.referenceAudio();
        if (cancelled.getAsBoolean()) {
            return;
        }
        if (inline.length > 0) {
            generation.setReferenceAudio(inline);
            generation.setReferenceSampleRate(voice.referenceSampleRate());
        } else {
            Path path = voice.voiceSample().isBlank() ? defaultReferencePath
                    : Path.of(voice.voiceSample()).toAbsolutePath().normalize();
            TtsReferenceAudio reference = path.equals(defaultReferencePath)
                    ? defaultReference
                    : audioLoader.loadMono(path, cancelled);
            if (reference.isEmpty()) throw new IllegalArgumentException("Empty Pocket TTS reference audio");
            generation.setReferenceAudio(reference.samples());
            generation.setReferenceSampleRate(reference.sampleRate());
        }
        if (cancelled.getAsBoolean()) {
            return;
        }
        // Keep native synthesis at its natural pace and use the same pitch-preserving tempo as Chinese Pocket.
        var output = new TtsWaveformOutput(sink, sampleRate, request, TtsSynthesisMode.STREAMING, cancelled);
        current.generateWithConfigAndCallback(request.text(), generation, samples -> {
            output.write(samples);
            return cancelled.getAsBoolean() ? 0 : 1;
        });
        output.finish();
    }

    @Override
    public void interrupt() {
        interrupted = true;
    }

    @Override
    public synchronized void shutdown() {
        interrupted = true;
        OfflineTts current = tts;
        tts = null;
        backendType = null;
        defaultReference = null;
        defaultReferencePath = null;
        initialized = false;
        sampleRate = 0;
        if (current != null) {
            try {
                current.release();
            } catch (Throwable failure) {
                TtsRuntimeFailurePolicy.rethrowFatal(failure);
                env.error("Sherpa ONNX TTS backend shutdown failed", failure);
            }
        }
    }
}
