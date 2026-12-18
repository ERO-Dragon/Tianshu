package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceMode;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Config;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3GenerationCancelledException;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelFiles;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelRuntime;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Steering;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Synthesizer;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Tokenizer;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudio;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

/**
 * The local ZONOS3 backend: one reference clip in, PCM out.
 *
 * <p>The model conditions on a reference clip through an embedding and on the voice panel through a separate
 * hidden-state delta, so a request can use the clip, the controls, or both. Whichever it picks, the expensive half —
 * embedding the clip — is computed once per distinct clip and reused, because a sentence at a time is the unit a
 * streamed reply is spoken in and re-embedding it per sentence would dominate the latency.</p>
 *
 * <p>Generation is whole-utterance: the vocoder decodes a sentence in one pass, so nothing is delivered until the
 * sentence is finished. A reply is therefore spoken sentence by sentence rather than word by word, which is also the
 * granularity the text pipeline hands this backend.</p>
 */
public final class Zonos3TtsBackend implements LocalTtsBackend {
    /**
     * How many codec frames one character of text may produce before generation is treated as runaway.
     *
     * <p>One codec frame is a fifteenth of a second, and speech is nowhere near this slow; the bound only exists so a
     * model that never emits its stop token cannot sit on the context window for half an hour. It scales with the
     * text because that is the only signal about how long the answer should be.</p>
     */
    private static final int MAX_FRAMES_PER_CHARACTER = 12;
    /** The floor for very short text, which still needs room for a sentence's worth of silence and stop tokens. */
    private static final int MIN_FRAMES = 150;

    private final IGameEnvironment env;
    private final TtsReferenceAudioLoader audioLoader = new TtsReferenceAudioLoader();
    private Zonos3Synthesizer synthesizer;
    private boolean initialized;
    private volatile boolean interrupted;
    private int sampleRate;
    private VoiceKey cachedVoiceKey;
    private float[] cachedSpeaker;

    public Zonos3TtsBackend(IGameEnvironment env) {
        this.env = env;
    }

    @Override
    public synchronized boolean initialize(TtsResolvedModel model) {
        shutdown();
        boolean ready = false;
        try {
            Path modelRootDir = model.modelDir();
            // The model service owns installation; a missing directory therefore falls through to a load failure
            // instead of being created empty and looking installed.
            Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelRootDir);
            if (Boolean.getBoolean("tianshu.zonos3.verifyDigests")) {
                files.verifyDigests();
            }
            Zonos3Config config = Zonos3Config.load(files.config());
            Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
            int threads = InferenceResourcePolicy.systemDefault().zonos3TtsThreads();
            Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, threads);
            boolean steering = Files.isRegularFile(files.steering("controls.json"))
                    && Files.isRegularFile(files.steering("directions.npz"));
            Zonos3Synthesizer built = new Zonos3Synthesizer(runtime, config, tokenizer, steering
                    ? Zonos3Steering.load(config, files.steering("controls.json"), files.steering("directions.npz"),
                    config.samplingRate() / (double) config.codec().hop())
                    : null);
            synthesizer = built;
            sampleRate = built.sampleRate();
            initialized = true;
            env.info("ZONOS3 backend initialized: sampleRate=" + sampleRate + "Hz threads=" + threads
                    + " steering=" + steering);
            ready = true;
            return true;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("ZONOS3 backend initialization failed", failure);
            return false;
        } finally {
            // A fatal Throwable leaves through rethrowFatal before the catch body can clean up, so the release sits
            // here and is also the single owner of the plain "initialize returned false" outcome.
            if (!ready) {
                shutdown();
            }
        }
    }

    @Override
    public boolean isInitialized() {
        return initialized && synthesizer != null;
    }

    @Override
    public int sampleRate() {
        return sampleRate;
    }

    @Override
    public synchronized boolean preloadVoice(TtsVoiceProfile voiceProfile) {
        Zonos3Synthesizer current = synthesizer;
        if (!initialized || current == null) {
            return false;
        }
        try {
            resolveSpeaker(current, voiceProfile, () -> false);
            return true;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("ZONOS3 default voice preload failed", failure);
            return false;
        }
    }

    @Override
    public void synthesize(TtsRequest request, TtsAudioSink sink) {
        if (sink.isCancellationRequested()) {
            return;
        }
        Zonos3Synthesizer current = synthesizer;
        if (!initialized || current == null) {
            throw new IllegalStateException("ZONOS3 backend is not initialized");
        }
        interrupted = false;
        BooleanSupplier cancelled = () -> isInterrupted() || sink.isCancellationRequested();
        long seed = ThreadLocalRandom.current().nextLong();
        env.info("ZONOS3 synthesis started requestId=" + request.requestId() + " seed=" + seed);
        try {
            TtsVoiceProfile voice = request.voiceProfile();
            float[] speaker = resolveSpeaker(current, voice, cancelled);
            if (cancelled.getAsBoolean()) {
                env.info("ZONOS3 synthesis interrupted before generation requestId=" + request.requestId());
                return;
            }
            Map<String, Float> controls = voice.mode().usesControls() ? voice.controls() : Map.of();
            TtsSynthesisMode mode = sink.delivery() == TtsAudioDelivery.COMPLETE_RESULT
                    ? TtsSynthesisMode.FULL : sink.preferredSynthesisMode();
            // The vocoder decodes a whole sentence at once, so both modes deliver the same thing; the mode only
            // describes what the caller asked for and is carried into the metrics below.
            TtsWaveformOutput output = new TtsWaveformOutput(sink, sampleRate, request, mode, cancelled);
            Zonos3Synthesizer.Output result = current.synthesize(new Zonos3Synthesizer.Request(
                    request.text(),
                    speaker,
                    controls,
                    1.0,
                    seed,
                    maxFrames(request.text())
            ), cancelled);
            output.write(result.pcm());
            output.finish();
            if (cancelled.getAsBoolean()) {
                env.info("ZONOS3 synthesis interrupted requestId=" + request.requestId());
            } else {
                env.info("ZONOS3 synthesis completed requestId=" + request.requestId()
                        + " frames=" + result.frames());
            }
        } catch (Zonos3GenerationCancelledException | CancellationException stopped) {
            if (!cancelled.getAsBoolean()) {
                throw new IllegalStateException("ZONOS3 generation stopped without a cancellation", stopped);
            }
            env.info("ZONOS3 synthesis cancelled requestId=" + request.requestId());
        } catch (TtsFailureException reported) {
            throw reported;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("ZONOS3 synthesis failed requestId=" + request.requestId(), failure);
            throw new IllegalStateException("ZONOS3 synthesis failed", failure);
        }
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
        Zonos3Synthesizer current = synthesizer;
        synthesizer = null;
        initialized = false;
        sampleRate = 0;
        cachedVoiceKey = null;
        cachedSpeaker = null;
        if (current != null) {
            try {
                current.close();
            } catch (Throwable failure) {
                TtsRuntimeFailurePolicy.rethrowFatal(failure);
                env.error("ZONOS3 backend shutdown failed", failure);
            }
        }
    }

    /**
     * The speaker vector for this request, or {@code null} when the mode asks for a voice built from controls alone.
     *
     * <p>The clip arrives either inline (the runtime already decoded it) or as a path, and both are fingerprinted so a
     * request that reuses a voice reuses its embedding.</p>
     */
    private float[] resolveSpeaker(
            Zonos3Synthesizer current,
            TtsVoiceProfile voice,
            BooleanSupplier cancelled
    ) throws Exception {
        if (voice == null || voice.mode() == TtsVoiceMode.TEXT) {
            return null;
        }
        float[] inline = voice.referenceAudio();
        VoiceKey key;
        float[] samples;
        int sampleRate;
        if (inline.length > 0) {
            samples = inline;
            sampleRate = voice.referenceSampleRate();
            key = new VoiceKey("inline", inline.length, sampleRate, Arrays.hashCode(inline));
        } else if (!voice.voiceSample().isBlank()) {
            Path path = Path.of(voice.voiceSample()).toAbsolutePath().normalize();
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            key = new VoiceKey(path.toString(), attributes.size(), attributes.lastModifiedTime().toMillis(), 0);
            if (key.equals(cachedVoiceKey) && cachedSpeaker != null) {
                return cachedSpeaker;
            }
            TtsReferenceAudio loaded = audioLoader.loadMono(path, cancelled);
            samples = loaded.samples();
            sampleRate = loaded.sampleRate();
        } else {
            throw new TtsFailureException(TtsFailureCode.VOICE_CLONE_UNAVAILABLE,
                    "ZONOS3 needs a reference voice clip: this voice has no audio and no path");
        }
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("ZONOS3 voice preparation was cancelled");
        }
        if (key.equals(cachedVoiceKey) && cachedSpeaker != null) {
            return cachedSpeaker;
        }
        float[] speaker = current.embedSpeaker(samples, sampleRate);
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("ZONOS3 voice preparation was cancelled");
        }
        cachedVoiceKey = key;
        cachedSpeaker = speaker;
        env.info("ZONOS3 voice embedded and cached, samples=" + samples.length + " rate=" + sampleRate);
        return speaker;
    }

    /** A voice's identity, so the embedding is recomputed only when the audio behind it changed. */
    private record VoiceKey(String source, long size, long stamp, int contentHash) {
    }

    private static int maxFrames(String text) {
        int characters = text == null ? 0 : Math.max(1, text.length());
        long scaled = (long) characters * MAX_FRAMES_PER_CHARACTER;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(MIN_FRAMES, scaled));
    }
}
