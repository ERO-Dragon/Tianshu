package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;
import com.rheinmetal.tianshu.echo.synthesis.TtsSynthesisMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * One sentence in, PCM out: the whole ZONOS3 request path over one set of graphs.
 *
 * <p>The graphs are heavy (1.4 GB of weights) and building them costs seconds, so this owns them for the life of a
 * model and every request reuses them. It is the only place the steps are ordered: prompt, generate, cut, decode,
 * output stage.</p>
 */
public final class Zonos3Synthesizer implements AutoCloseable {
    /**
     * One utterance and the inputs a voice contributes.
     *
     * <p>A built-in voice can supply both its editable speaker row and the codec prefix of its recording
     * when guidance is off. Speaker CFG accepts only one of the two conditioning inputs.</p>
     *
     * @param speakerEmbedding the recording's or built-in voice's speaker vector, or {@code null}
     * @param referenceCodes   the built-in voice's codes, {@code [frames][codebooks]}, or {@code null}
     */
    public record Request(
            String text,
            float[] speakerEmbedding,
            Map<String, Float> controls,
            double cfgScale,
            long seed,
            int maxFrames,
            int[][] referenceCodes
    ) {
        public Request {
            controls = controls == null ? Map.of() : Map.copyOf(controls);
        }

        public Request(String text, float[] speakerEmbedding, Map<String, Float> controls, double cfgScale, long seed,
                       int maxFrames) {
            this(text, speakerEmbedding, controls, cfgScale, seed, maxFrames, null);
        }
    }

    /**
     * @param pcm             mono float samples at {@link #sampleRate()}
     * @param ignoredControls directions the request asked for but had no speaker to move, reported rather than thrown
     *                        so a control-only request carrying identity axes still speaks
     */
    public record Output(float[] pcm, int sampleRate, int frames, long seed, List<String> ignoredControls) {
        public Output {
            ignoredControls = ignoredControls == null ? List.of() : List.copyOf(ignoredControls);
        }
    }

    /** Metadata for a finished request. The caller receives PCM directly as it becomes available. */
    public record Summary(int frames, List<String> ignoredControls) {
        public Summary {
            ignoredControls = List.copyOf(ignoredControls);
        }
    }

    /** Six frames at the release's 15 Hz give the decoder 400 ms of speech per call. */
    private static final int STREAM_BLOCK_FRAMES = 6;

    /** The checkpoint has no phoneme tokens; these markers belong to a sibling vocabulary. */
    private static final char PHONEME_OPEN = '\uE000';
    private static final char PHONEME_CLOSE = '\uE001';

    private final Zonos3ModelRuntime runtime;
    private final Zonos3Config config;
    private final Zonos3Steering steering;
    private final Zonos3PromptBuilder prompts;
    private final Zonos3Generator generator;
    private final Zonos3Codec codec;
    private final Zonos3SpeakerEncoder speakerEncoder;

    public Zonos3Synthesizer(Zonos3ModelRuntime runtime, Zonos3Config config, Zonos3Tokenizer tokenizer,
                             Zonos3Steering steering) throws OrtException {
        this.runtime = runtime;
        this.config = config;
        this.steering = steering;
        this.prompts = new Zonos3PromptBuilder(config, tokenizer);
        Zonos3LanguageModel languageModel = new Zonos3LanguageModel(runtime, config);
        this.generator = new Zonos3Generator(languageModel, new Zonos3Sampler(), config);
        this.codec = new Zonos3Codec(runtime, config);
        this.speakerEncoder = new Zonos3SpeakerEncoder(runtime, config);
    }

    public Zonos3Config config() {
        return config;
    }

    public int sampleRate() {
        return config.samplingRate();
    }

    public boolean supportsStreaming() {
        return codec.supportsStreaming();
    }

    /** The speaker vector of a reference clip: the expensive half of a voice, worth caching per voice. */
    public float[] embedSpeaker(float[] samples, int sampleRate) throws OrtException {
        return speakerEncoder.embed(samples, sampleRate);
    }

    public Output synthesize(Request request, BooleanSupplier cancelled) throws OrtException {
        Objects.requireNonNull(request, "request");
        List<float[]> whole = new ArrayList<>(1);
        Summary result = synthesize(request, cancelled, TtsSynthesisMode.FULL, whole::add);
        float[] audio = collect(whole);
        return new Output(audio, sampleRate(), result.frames(), request.seed(), result.ignoredControls());
    }

    /**
     * Both modes sample one continuous utterance. Streaming owns its codec state for this invocation and only
     * drains the decoder on successful completion, so cancellation and downstream failures discard its tail.
     */
    public Summary synthesize(Request request, BooleanSupplier cancelled, TtsSynthesisMode mode,
                              Consumer<float[]> output) throws OrtException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(output, "output");
        checkCancelled(cancelled);
        if (request.text() == null || request.text().isBlank()) {
            throw new IllegalArgumentException("there is nothing to speak");
        }
        String text = normalize(request.text());
        Zonos3Steering.Result adjusted = steering == null
                ? new Zonos3Steering.Result(request.speakerEmbedding(), null, List.of())
                : steering.apply(request.speakerEmbedding(), request.controls());
        double cfgScale = request.cfgScale();
        if (!Double.isFinite(cfgScale) || cfgScale < 0.0) {
            throw new IllegalArgumentException("cfgScale must be a finite nonnegative number: " + cfgScale);
        }

        Zonos3Prompt prompt = prompts.build(
                text,
                adjusted.speakerVector(),
                request.referenceCodes(),
                null,
                config.generation().silencePrefillFrames(),
                cfgScale != 1.0
        );
        try (Zonos3Codec.Stream stream = mode == TtsSynthesisMode.STREAMING ? codec.openStream() : null) {
            Zonos3Take take = new Zonos3Take(
                    prompt.silence(), config.generation().overlapFrames(), config.lm().codebooks(), config.lm().eoaId(),
                    stream == null ? 0 : STREAM_BLOCK_FRAMES, codes -> {
                        checkCancelled(cancelled);
                        float[] audio = stream == null ? codec.decode(codes) : stream.decode(codes);
                        deliver(audio, cancelled, output);
                    });
            int frames = generator.generate(
                    prompt, cfgScale, config.generation().sampling(), request.seed(), request.maxFrames(), cancelled,
                    adjusted.delivery() == null ? null : adjusted.delivery()::at, take
            );
            checkCancelled(cancelled);
            if (stream != null && frames > 0) {
                deliver(stream.finish(), cancelled, output);
                checkCancelled(cancelled);
            }
            return new Summary(frames, adjusted.ignored());
        }
    }

    private void deliver(float[] audio, BooleanSupplier cancelled, Consumer<float[]> output) {
        if (audio.length > 0) {
            checkCancelled(cancelled);
            output.accept(outputStage(audio));
        }
    }

    private static float[] collect(List<float[]> chunks) {
        if (chunks.isEmpty()) {
            return new float[0];
        }
        if (chunks.size() == 1) {
            return chunks.get(0);
        }
        int length = 0;
        for (float[] chunk : chunks) {
            length = Math.addExact(length, chunk.length);
        }
        float[] audio = new float[length];
        int offset = 0;
        for (float[] chunk : chunks) {
            System.arraycopy(chunk, 0, audio, offset, chunk.length);
            offset += chunk.length;
        }
        return audio;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    /**
     * The release's output stage: the headroom gain and the soft limiter.
     *
     * <p>Above the knee the signal is bent by a hyperbolic tangent instead of being clipped, so a loud take loses
     * peaks without the harmonic splatter a hard clip would add.</p>
     */
    private float[] outputStage(float[] audio) {
        double headroom = Math.pow(10.0, -config.generation().headroomDb() / 20.0);
        float knee = (float) Math.pow(10.0, config.generation().outputLimitDbfs() / 20.0);
        float width = 1.0f - knee;
        float[] out = new float[audio.length];
        for (int index = 0; index < audio.length; index++) {
            float sample = (float) (audio[index] * headroom);
            if (Math.abs(sample) > knee) {
                float magnitude = Math.abs(sample);
                sample = Math.signum(sample) * (knee + width * (float) Math.tanh((magnitude - knee) / width));
            }
            out[index] = sample;
        }
        return out;
    }

    /**
     * Collapses every whitespace run that holds a line break or tab into one space.
     *
     * <p>The release also reads numbers, dates and units out loud when its text normaliser is installed; that step is a
     * separate dependency, and the backend normalises text before it gets here.</p>
     */
    static String normalize(String text) {
        if (text.indexOf(PHONEME_OPEN) >= 0 || text.indexOf(PHONEME_CLOSE) >= 0) {
            throw new IllegalArgumentException(
                    "this checkpoint has no phoneme tokens: remove the pronunciation groups from the text");
        }
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (!Character.isWhitespace(current)) {
                out.append(current);
                index++;
                continue;
            }
            int end = index;
            boolean breakFound = false;
            while (end < text.length() && Character.isWhitespace(text.charAt(end))) {
                breakFound |= text.charAt(end) != ' ';
                end++;
            }
            if (breakFound) {
                out.append(' ');
            } else {
                out.append(text, index, end);
            }
            index = end;
        }
        return out.toString().trim();
    }

    @Override
    public void close() {
        runtime.close();
    }
}
