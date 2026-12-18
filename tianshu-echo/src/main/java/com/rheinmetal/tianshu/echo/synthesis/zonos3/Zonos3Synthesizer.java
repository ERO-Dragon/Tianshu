package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import ai.onnxruntime.OrtException;

import java.io.IOException;
import java.util.Map;
import java.util.function.BooleanSupplier;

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
     * <p>A voice arrives one of two ways, never both: a reference clip is embedded into the speaker row, while a
     * built-in voice brings the release's own codec codes and is used as a reference prefix. The second form is what
     * the built-in voices are for, and it is why the codes are a request input rather than something read here.</p>
     *
     * @param speakerEmbedding the clip's speaker vector, or {@code null}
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
    public record Output(float[] pcm, int sampleRate, int frames, long seed, java.util.List<String> ignoredControls) {
        public Output {
            ignoredControls = ignoredControls == null ? java.util.List.of() : java.util.List.copyOf(ignoredControls);
        }
    }

    /** The checkpoint has no phoneme tokens; these markers belong to a sibling vocabulary. */
    private static final char PHONEME_OPEN = '\uE000';
    private static final char PHONEME_CLOSE = '\uE001';

    private final Zonos3ModelRuntime runtime;
    private final Zonos3Config config;
    private final Zonos3Steering steering;
    private final Zonos3PromptBuilder prompts;
    private final Zonos3Sampler sampler;
    private final Zonos3Generator generator;
    private final Zonos3Codec codec;
    private final Zonos3SpeakerEncoder speakerEncoder;

    public Zonos3Synthesizer(Zonos3ModelRuntime runtime, Zonos3Config config, Zonos3Tokenizer tokenizer,
                             Zonos3Steering steering) throws OrtException {
        this.runtime = runtime;
        this.config = config;
        this.steering = steering;
        this.prompts = new Zonos3PromptBuilder(config, tokenizer);
        this.sampler = new Zonos3Sampler();
        Zonos3LanguageModel languageModel = new Zonos3LanguageModel(runtime, config);
        this.generator = new Zonos3Generator(languageModel, sampler, config);
        this.codec = new Zonos3Codec(runtime, config);
        this.speakerEncoder = new Zonos3SpeakerEncoder(runtime, config);
    }

    public Zonos3Config config() {
        return config;
    }

    public int sampleRate() {
        return config.samplingRate();
    }

    /** The speaker vector of a reference clip: the expensive half of a voice, worth caching per voice. */
    public float[] embedSpeaker(float[] samples, int sampleRate) throws OrtException {
        return speakerEncoder.embed(samples, sampleRate);
    }

    public Output synthesize(Request request, BooleanSupplier cancelled) throws OrtException {
        if (request.text() == null || request.text().isBlank()) {
            throw new IllegalArgumentException("there is nothing to speak");
        }
        String text = normalize(request.text());
        Zonos3Steering.Result adjusted = steering == null
                ? new Zonos3Steering.Result(request.speakerEmbedding(), null, java.util.List.of())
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
        int budget = budget(prompt, request.maxFrames());
        Zonos3Generator.Result generated = generator.generate(
                prompt, cfgScale, config.generation().sampling(), request.seed(), budget, cancelled,
                adjusted.delivery() == null ? null : adjusted.delivery()::at
        );
        Zonos3Take take = Zonos3Take.take(
                generated.rows(),
                generated.endOfAudio(),
                prompt.silence(),
                config.generation().overlapFrames(),
                config.lm().codebooks(),
                config.lm().audioPadId(),
                config.lm().eoaId()
        );
        if (take.codes().length == 0) {
            return new Output(new float[0], config.samplingRate(), 0, request.seed(), adjusted.ignored());
        }
        float[] audio = codec.decode(take.codes());
        audio = outputStage(audio);
        return new Output(audio, config.samplingRate(), take.codes().length, request.seed(), adjusted.ignored());
    }

    /**
     * How many frames the loop may produce.
     *
     * <p>A caller that knows how long the sentence should take passes its own bound; {@code 0} means "until the model
     * stops", capped by what the context window still has room for.</p>
     */
    private int budget(Zonos3Prompt prompt, int requested) {
        int promptRows = Math.max(prompt.cond().height(),
                prompt.hasTwin() ? prompt.twin().height() : 0);
        int capacity = config.lm().maxSequenceLength() - promptRows;
        if (capacity <= 0) {
            throw new IllegalArgumentException(
                    "the text is too long: " + promptRows + " rows leave no room in " + config.lm().maxSequenceLength());
        }
        return requested <= 0 ? capacity : Math.min(requested, capacity);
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
