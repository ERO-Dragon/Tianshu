package com.rheinmetal.tianshu.echo.synthesis;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureCode;
import com.rheinmetal.tianshu.echo.runtime.TtsFailureException;
import com.rheinmetal.tianshu.echo.runtime.TtsRequest;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.runtime.TtsVoiceProfile;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Config;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3GenerationCancelledException;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelFiles;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3ModelRuntime;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Steering;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Synthesizer;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Tokenizer;
import com.rheinmetal.tianshu.echo.synthesis.zonos3.Zonos3Voices;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudio;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioCheck;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

/**
 * The local ZONOS3 backend: one reference clip in, PCM out.
 *
 * <p>The model conditions on a reference clip through an embedding and on the voice panel through a separate
 * hidden-state delta, so a request can use the clip, the controls, or both. Whichever it picks, the expensive half —
 * embedding the clip — is remembered per distinct clip, because a sentence at a time is the unit a streamed reply is
 * spoken in and re-embedding it per sentence would dominate the latency.</p>
 *
 * <p>Each sentence uses one generation pass and one tempo processor. A streaming decoder can feed playback
 * during that pass. Prepared sentences and complete results use the whole-utterance decoder.</p>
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
    /** How many distinct voices keep their embedding; a player switching between presets should not re-encode. */
    private static final int VOICE_CACHE_SIZE = 4;

    private final IGameEnvironment env;
    private final TtsReferenceAudioLoader audioLoader = new TtsReferenceAudioLoader();
    /** Least recently used first, so a small table covers the voices a player actually alternates between. */
    private final Map<VoiceKey, float[]> speakerCache = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<VoiceKey, float[]> eldest) {
            return size() > VOICE_CACHE_SIZE;
        }
    };
    private Zonos3Synthesizer synthesizer;
    private Zonos3Steering steering;
    private Zonos3Voices voices;
    private volatile boolean initialized;
    private volatile boolean interrupted;
    private int sampleRate;

    public Zonos3TtsBackend(IGameEnvironment env) {
        this.env = env;
    }

    @Override
    public synchronized boolean initialize(TtsResolvedModel model) {
        shutdown();
        boolean ready = false;
        // Held outside the block that hands it over: until the synthesizer owns it, this frame is the only owner
        // that can release the three native sessions, and an exception between the two would otherwise leak them.
        Zonos3ModelRuntime runtime = null;
        try {
            Path modelRootDir = model.modelDir();
            // The model service owns installation; a missing directory therefore falls through to a load failure
            // instead of being created empty and looking installed.
            Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelRootDir);
            files.verifyDigests();
            Zonos3Config config = Zonos3Config.load(files.config());
            Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
            Zonos3Voices loadedVoices = Zonos3Voices.load(
                    files.voices(Zonos3ModelFiles.VOICES_INDEX), files.voices(Zonos3ModelFiles.VOICES_TENSORS));
            int threads = InferenceResourcePolicy.systemDefault().zonos3TtsThreads();
            Zonos3Steering loadedSteering = loadSteering(files, config);
            runtime = Zonos3ModelRuntime.open(files, threads);
            Zonos3Synthesizer built = new Zonos3Synthesizer(runtime, config, tokenizer, loadedSteering);
            // From here on the synthesizer closes the runtime, so this frame must not.
            runtime = null;
            steering = loadedSteering;
            voices = loadedVoices;
            synthesizer = built;
            sampleRate = built.sampleRate();
            env.info("ZONOS3 backend initialized: sampleRate=" + sampleRate + "Hz threads=" + threads
                    + " voices=" + loadedVoices.size());
            initialized = true;
            ready = true;
            return true;
        } catch (java.io.IOException | IllegalArgumentException | com.google.gson.JsonParseException failure) {
            throw new TtsFailureException(TtsFailureCode.ZONOS3_MODEL_INCOMPLETE,
                    "Invalid ZONOS3 model data", failure);
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("ZONOS3 backend initialization failed", failure);
            return false;
        } finally {
            // A fatal Throwable leaves through rethrowFatal before the catch body can clean up, so the release sits
            // here and is also the single owner of the plain "initialize returned false" outcome.
            if (runtime != null) {
                runtime.close();
            }
            if (!ready) {
                shutdown();
            }
        }
    }

    private static Zonos3Steering loadSteering(Zonos3ModelFiles files, Zonos3Config config) throws Exception {
        // Required, not optional: the panel renders its axes from the catalog's engine, so a model without the tables
        // would show a full set of sliders that quietly do nothing.
        return Zonos3Steering.load(config,
                files.steering(Zonos3ModelFiles.STEERING_CONTROLS),
                files.steering(Zonos3ModelFiles.STEERING_DIRECTIONS),
                config.samplingRate() / (double) config.codec().hop());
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
            resolveIdentity(current, voiceProfile, () -> false);
            return true;
        } catch (Throwable failure) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            env.error("ZONOS3 default voice preload failed", failure);
            return false;
        }
    }

    @Override
    public synchronized void synthesize(TtsRequest request, TtsAudioSink sink) {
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
        TtsVoiceProfile voice = request.voiceProfile();
        Map<String, Float> controls = effectiveControls(voice);
        env.info("ZONOS3 synthesis started requestId=" + request.requestId() + " seed=" + seed
                + " mode=" + voice.mode() + " controls=" + controls.size());
        try {
            Identity identity = resolveIdentity(current, voice, cancelled);
            if (identity.referenceCodes() != null) {
                env.info("ZONOS3 speaking as " + identity.source() + ", " + identity.referenceCodes().length
                        + " frames of reference codes");
            }
            if (cancelled.getAsBoolean()) {
                env.info("ZONOS3 synthesis interrupted before generation requestId=" + request.requestId());
                return;
            }
            TtsSynthesisMode mode = synthesisMode(sink, current.supportsStreaming());
            TtsWaveformOutput output = new TtsWaveformOutput(sink, sampleRate, request, mode, cancelled);
            Zonos3Synthesizer.Summary result = current.synthesize(new Zonos3Synthesizer.Request(
                    request.text(),
                    identity.speaker(),
                    controls,
                    1.0,
                    seed,
                    maxFrames(request.text()),
                    identity.referenceCodes()
            ), cancelled, mode, output::write);
            if (!cancelled.getAsBoolean()) {
                output.finish();
            }
            if (!result.ignoredControls().isEmpty()) {
                env.info("ZONOS3 ignored " + result.ignoredControls()
                        + " for requestId=" + request.requestId() + ": this request has no speaker to move");
            }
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

    static TtsSynthesisMode synthesisMode(TtsAudioSink sink, boolean streamingAvailable) {
        // Only live playback can use early chunks. A model with only the full decoder always runs in FULL.
        return streamingAvailable && sink.delivery() == TtsAudioDelivery.PLAYBACK
                && sink.preferredSynthesisMode() == TtsSynthesisMode.STREAMING
                ? TtsSynthesisMode.STREAMING : TtsSynthesisMode.FULL;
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
        steering = null;
        voices = null;
        initialized = false;
        sampleRate = 0;
        speakerCache.clear();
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
     * The controls this request actually applies, after the mode has decided which axes are allowed to take effect.
     *
     * <p>The clip-only mode applies none. The podcast mode drops the axes that move the speaker, reading that property
     * from the checkpoint's steering tables rather than from a list of names here: a control whose directions all land
     * on the hidden state is safe next to a cloned voice, and one that edits the speaker would pull the voice away
     * from the clip it was cloned from.</p>
     */
    private Map<String, Float> effectiveControls(TtsVoiceProfile voice) {
        if (voice == null || !voice.mode().usesControls() || steering == null) {
            return Map.of();
        }
        Map<String, Float> controls = voice.controls();
        Map<String, Float> effective = steering.controls().effective(voice.mode(), controls);
        if (effective.size() != controls.size()) {
            env.info("ZONOS3 filtered " + (controls.size() - effective.size())
                    + " control(s) for mode " + voice.mode());
        }
        return effective;
    }

    /** A built-in prefix supplies reference codes. Its speaker vector also lets identity controls take effect. */
    private Identity resolveIdentity(
            Zonos3Synthesizer current,
            TtsVoiceProfile voice,
            BooleanSupplier cancelled
    ) throws Exception {
        if (voice == null) {
            throw new TtsFailureException(TtsFailureCode.ZONOS3_MODE_INCOMPLETE, "Missing ZONOS3 voice");
        }
        if (!voice.hasReferenceClip()) {
            if (voice.mode().requiresReference()) {
                throw new TtsFailureException(TtsFailureCode.ZONOS3_MODE_INCOMPLETE,
                        "ZONOS3 mode " + voice.mode() + " needs a reference voice clip: this voice has no audio");
            }
            Zonos3Voices.Voice builtIn = voices == null ? null : voices.find(voice.voiceId());
            if (builtIn == null) {
                if (voice.voiceId().isBlank()) {
                    throw new TtsFailureException(TtsFailureCode.ZONOS3_MODE_INCOMPLETE,
                            "ZONOS3 text-only mode needs a built-in voice");
                }
                throw new TtsFailureException(TtsFailureCode.ZONOS3_VOICE_UNKNOWN,
                        "ZONOS3 voice is not present in the installed model: " + voice.voiceId());
            }
            return new Identity(builtIn.embedding(), builtIn.codes(), "built-in " + builtIn.name());
        }
        float[] inline = voice.referenceAudio();
        double maxSeconds = current.config().speaker().maxSeconds();
        float[] samples;
        int sampleRate;
        VoiceKey key;
        if (inline.length > 0) {
            TtsReferenceAudioCheck.Inspection inspection = TtsReferenceAudioCheck.inspect(
                    inline, voice.referenceSampleRate(), maxSeconds, cancelled);
            requireUsableReference(inspection, "inline reference audio");
            samples = inline;
            sampleRate = voice.referenceSampleRate();
            key = new VoiceKey("inline", inline.length, sampleRate, Arrays.hashCode(inline));
        } else {
            Path path;
            try {
                path = Path.of(voice.voiceSample()).toAbsolutePath().normalize();
            } catch (RuntimeException invalidPath) {
                throw invalidReference("reference audio path is invalid", invalidPath);
            }
            if (!Files.isRegularFile(path)) {
                throw invalidReference("reference audio file is unavailable: " + path, null);
            }
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(path, BasicFileAttributes.class);
            } catch (Exception failure) {
                throw invalidReference("reference audio file cannot be inspected: " + path, failure);
            }
            key = new VoiceKey(path.toString(), attributes.size(), attributes.lastModifiedTime().toMillis(), 0);
            float[] cached = cachedSpeaker(key);
            if (cached != null) {
                return new Identity(cached, null, "cached clip");
            }
            try {
                TtsReferenceAudio loaded = audioLoader.loadMono(path, cancelled);
                samples = loaded.samples();
                sampleRate = loaded.sampleRate();
            } catch (CancellationException cancelledFailure) {
                throw cancelledFailure;
            } catch (Exception failure) {
                TtsReferenceAudioCheck.Inspection inspection = TtsReferenceAudioCheck.inspect(
                        path, maxSeconds, cancelled);
                requireUsableReference(inspection, "reference audio file");
                throw invalidReference("reference audio file cannot be decoded: " + path, failure);
            }
            TtsReferenceAudioCheck.Inspection inspection = TtsReferenceAudioCheck.inspect(
                    samples, sampleRate, maxSeconds, cancelled);
            requireUsableReference(inspection, "reference audio file");
        }
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("ZONOS3 voice preparation was cancelled");
        }
        float[] cached = cachedSpeaker(key);
        if (cached != null) {
            return new Identity(cached, null, "cached clip");
        }
        float[] speaker = current.embedSpeaker(samples, sampleRate);
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("ZONOS3 voice preparation was cancelled");
        }
        rememberSpeaker(key, speaker);
        env.info("ZONOS3 voice embedded, samples=" + samples.length + " rate=" + sampleRate
                + " cached=" + cachedVoiceCount());
        return new Identity(speaker, null, "clip");
    }

    private static void requireUsableReference(TtsReferenceAudioCheck.Inspection inspection, String source)
            throws TtsFailureException {
        if (inspection == null) {
            throw invalidReference(source + " did not produce a validation result", null);
        }
        if (inspection.quality() == TtsReferenceAudioCheck.Quality.TOO_LONG) {
            throw new TtsFailureException(TtsFailureCode.ZONOS3_REFERENCE_TOO_LONG,
                    source + " exceeds the model reference duration");
        }
        if (!inspection.usable()) {
            throw invalidReference(source + " is missing usable speech", null);
        }
    }

    private static TtsFailureException invalidReference(String message, Throwable cause) {
        return new TtsFailureException(TtsFailureCode.ZONOS3_REFERENCE_INVALID, message, cause);
    }

    /** @param speaker        the speaker row, or {@code null} when the reference prefix carries the voice */
    private record Identity(float[] speaker, int[][] referenceCodes, String source) {
    }

    private synchronized float[] cachedSpeaker(VoiceKey key) {
        return speakerCache.get(key);
    }

    private synchronized void rememberSpeaker(VoiceKey key, float[] speaker) {
        speakerCache.put(key, speaker);
    }

    private synchronized int cachedVoiceCount() {
        return speakerCache.size();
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
