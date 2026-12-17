package com.rheinmetal.tianshu.echo.synthesis.pocket;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.core.runtime.InferenceResourcePolicy;
import com.rheinmetal.tianshu.echo.synthesis.TtsCodecExecution;
import com.rheinmetal.tianshu.echo.runtime.TtsRuntimeFailurePolicy;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudio;
import com.rheinmetal.tianshu.echo.voice.TtsReferenceAudioLoader;
import com.sentencepiece.SentencePieceProcessor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Chinese Pocket-TTS synthesis: text front-end, voice prompt encoding, FlowLM generation and Mimi
 * decode. The full-result and streaming paths share the same model assembly; only the decode
 * scheduling differs.
 */
final class PocketTtsService implements AutoCloseable {
    private static final int MIN_FRAMES_BEFORE_EOS = 6;
    private static final int FRAMES_AFTER_EOS = 5;
    private static final int DECODE_BATCH_FRAMES = 4;
    private static final int MAX_PENDING_DECODE_FRAMES = DECODE_BATCH_FRAMES * 2;
    private static final int SAMPLE_RATE = PocketModelRuntime.SAMPLE_RATE;
    private static final int MAX_REFERENCE_AUDIO_SECONDS = 30;
    private static final float[] END_OF_STREAM = new float[0];
    private static final TtsReferenceAudioLoader REFERENCE_AUDIO_LOADER = new TtsReferenceAudioLoader();

    private final PocketModelRuntime runtime;
    private final SentencePieceProcessor tokenizer;
    private final TtsCodecExecution codecExecution;

    PocketTtsService(
            IGameEnvironment env,
            Path modelDir,
            int decoderContextFrames,
            InferenceResourcePolicy policy,
            TtsCodecExecution codecExecution
    ) throws Exception {
        this.runtime = new PocketModelRuntime(env, modelDir, decoderContextFrames, policy);
        runtime.initialize();
        this.tokenizer = runtime.tokenizer();
        this.codecExecution = codecExecution;
    }

    int sampleRate() {
        return SAMPLE_RATE;
    }

    float[][] prepareVoice(Path voiceSamplePath) throws Exception {
        return prepareVoice(voiceSamplePath, () -> false);
    }

    float[][] prepareVoice(Path voiceSamplePath, BooleanSupplier cancelled) throws Exception {
        PocketModelRuntime.throwIfCancelled(cancelled);
        float[] voicePcm = readMono24k(voiceSamplePath, cancelled);
        PocketModelRuntime.throwIfCancelled(cancelled);
        return prepareVoiceFromPcm(voicePcm, cancelled);
    }

    float[][] prepareVoice(float[] referenceAudio, int referenceSampleRate) throws Exception {
        return prepareVoice(referenceAudio, referenceSampleRate, () -> false);
    }

    float[][] prepareVoice(float[] referenceAudio, int referenceSampleRate, BooleanSupplier cancelled) throws Exception {
        float[] voicePcm = prepareReference(referenceAudio, referenceSampleRate, cancelled);
        return prepareVoiceFromPcm(voicePcm, cancelled);
    }

    private float[][] prepareVoiceFromPcm(float[] voicePcm, BooleanSupplier cancelled) throws Exception {
        PocketModelRuntime.throwIfCancelled(cancelled);
        float[][] voiceLatents = runtime.encodeVoice(padToMultiple(voicePcm, PocketModelRuntime.frameSize()));
        PocketModelRuntime.throwIfCancelled(cancelled);
        return runtime.prependBos(runtime.projectVoice(voiceLatents));
    }

    float[][] synthesizeToWaveform(String text, Path voiceSamplePath, BooleanSupplier cancelled) throws Exception {
        return synthesizeToWaveform(text, prepareVoice(voiceSamplePath, cancelled), cancelled);
    }

    float[][] synthesizeToWaveform(String text, float[] referenceAudio, int referenceSampleRate, BooleanSupplier cancelled)
            throws Exception {
        return synthesizeToWaveform(text, prepareVoice(referenceAudio, referenceSampleRate, cancelled), cancelled);
    }

    float[][] synthesizeToWaveform(String text, float[][] voiceConditioning, BooleanSupplier cancelled) throws Exception {
        PocketModelRuntime.throwIfCancelled(cancelled);
        Prepared prepared = prepare(text, voiceConditioning);
        if (prepared == null) {
            return new float[][]{new float[0]};
        }
        List<float[]> latents = generate(prepared.state(), prepared.maxFrames(), cancelled);
        PocketModelRuntime.throwIfCancelled(cancelled);
        if (latents.isEmpty()) {
            return new float[][]{new float[0]};
        }
        float[] audio = runtime.decode(latents, DECODE_BATCH_FRAMES, cancelled);
        PocketModelRuntime.throwIfCancelled(cancelled);
        return new float[][]{audio};
    }

    void synthesizeStreaming(String text, Path voiceSamplePath, Consumer<float[]> sink, BooleanSupplier cancelled)
            throws Exception {
        synthesizeStreaming(text, prepareVoice(voiceSamplePath, cancelled), sink, cancelled);
    }

    void synthesizeStreaming(
            String text,
            float[] referenceAudio,
            int referenceSampleRate,
            Consumer<float[]> sink,
            BooleanSupplier cancelled
    ) throws Exception {
        synthesizeStreaming(text, prepareVoice(referenceAudio, referenceSampleRate, cancelled), sink, cancelled);
    }

    void synthesizeStreaming(
            String text,
            float[][] voiceConditioning,
            Consumer<float[]> sink,
            BooleanSupplier cancelled
    ) throws Exception {
        if (codecExecution == null) {
            throw new IllegalStateException("Pocket-TTS streaming requires a codec execution lane");
        }
        PocketModelRuntime.throwIfCancelled(cancelled);
        Prepared prepared = prepare(text, voiceConditioning);
        if (prepared == null) {
            return;
        }
        PocketModelRuntime.throwIfCancelled(cancelled);
        BlockingQueue<float[]> queue = new ArrayBlockingQueue<>(MAX_PENDING_DECODE_FRAMES);
        AtomicReference<Throwable> decoderFailure = new AtomicReference<>();
        PocketModelRuntime.StreamingDecoder decoder = runtime.openStreamingDecoder();
        TtsCodecExecution.Task task = codecExecution.submit(() -> {
            try {
                List<float[]> batch = new ArrayList<>();
                while (true) {
                    float[] first = queue.take();
                    if (first == END_OF_STREAM) {
                        return;
                    }
                    batch.add(first);
                    while (batch.size() < DECODE_BATCH_FRAMES) {
                        float[] next = queue.poll();
                        if (next == null) {
                            break;
                        }
                        if (next == END_OF_STREAM) {
                            queue.put(END_OF_STREAM);
                            break;
                        }
                        batch.add(next);
                    }
                    sink.accept(decoder.decode(batch));
                    batch.clear();
                }
            } catch (Throwable failure) {
                decoderFailure.set(failure);
            }
        });
        if (!task.accepted()) {
            throw new IllegalStateException("Pocket-TTS codec lane rejected the decode task");
        }
        try {
            generate(prepared.state(), prepared.maxFrames(),
                    () -> cancelled.getAsBoolean() || decoderFailure.get() != null,
                    frame -> enqueueFrame(queue, frame, cancelled, decoderFailure));
            PocketModelRuntime.throwIfCancelled(cancelled);
            Throwable failure = decoderFailure.get();
            if (failure != null) {
                TtsRuntimeFailurePolicy.rethrowFatal(failure);
                throw new IllegalStateException("Pocket-TTS Mimi decode failed", failure);
            }
            enqueueFrame(queue, END_OF_STREAM, cancelled, decoderFailure);
            task.await(cancelled);
        } catch (Exception | Error failure) {
            task.cancelAndAwait(failure.getClass().getSimpleName());
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        }
        Throwable failure = decoderFailure.get();
        if (failure != null) {
            TtsRuntimeFailurePolicy.rethrowFatal(failure);
            if (failure instanceof CancellationException cancellation) {
                throw cancellation;
            }
            throw new IllegalStateException("Pocket-TTS Mimi decode failed", failure);
        }
    }

    private Prepared prepare(String text, float[][] voiceConditioning) throws Exception {
        if (text == null || text.isBlank()) {
            return null;
        }
        String normalized = PocketTextNormalizer.normalize(text);
        int[] textTokens = tokenizer.encode(normalized).stream().mapToInt(Integer::intValue).toArray();
        if (textTokens.length == 0) {
            return null;
        }

        int maxFrames = Math.max(32, (int) Math.ceil((textTokens.length / 3.0 + 2.0) * 12.5));
        int capacity = Math.addExact(Math.addExact(voiceConditioning.length, textTokens.length), maxFrames);
        PocketModelRuntime.State state = runtime.newState(capacity);
        runtime.prefill(voiceConditioning, state);
        runtime.prefill(runtime.conditioner(textTokens), state);
        return new Prepared(state, maxFrames);
    }

    private List<float[]> generate(PocketModelRuntime.State state, int maxFrames, BooleanSupplier cancelled) throws Exception {
        List<float[]> latents = new ArrayList<>();
        generate(state, maxFrames, cancelled, latents::add);
        return latents;
    }

    private void generate(
            PocketModelRuntime.State state,
            int maxFrames,
            BooleanSupplier cancelled,
            FrameConsumer sink
    ) throws Exception {
        Random random = new Random(ThreadLocalRandom.current().nextLong());
        float[] backbone = new float[PocketModelRuntime.LATENT_DIM];
        Arrays.fill(backbone, Float.NaN);
        int eosStep = -1;
        for (int step = 0; step < maxFrames; step++) {
            if (cancelled.getAsBoolean()) {
                break;
            }
            float[] noise = new float[PocketModelRuntime.LATENT_DIM];
            for (int i = 0; i < noise.length; i++) {
                noise[i] = (float) (random.nextGaussian() * Math.sqrt(0.3));
            }
            PocketModelRuntime.Step output = runtime.step(backbone, noise, state);
            if (output.eos() && eosStep < 0 && step >= MIN_FRAMES_BEFORE_EOS) {
                eosStep = step;
            }
            if (eosStep >= 0 && step >= eosStep + FRAMES_AFTER_EOS) {
                break;
            }
            sink.accept(output.latent());
            backbone = output.latent();
        }
    }

    private static void enqueueFrame(
            BlockingQueue<float[]> queue,
            float[] frame,
            BooleanSupplier cancelled,
            AtomicReference<Throwable> decoderFailure
    ) throws Exception {
        while (true) {
            Throwable failure = decoderFailure.get();
            if (failure != null) {
                TtsRuntimeFailurePolicy.rethrowFatal(failure);
                throw new IllegalStateException("Pocket-TTS Mimi decode failed", failure);
            }
            PocketModelRuntime.throwIfCancelled(cancelled);
            if (queue.offer(frame, 100, TimeUnit.MILLISECONDS)) {
                return;
            }
        }
    }

    static float[] prepareReference(float[] audio, int sourceRate, BooleanSupplier cancelled) {
        if (audio == null || audio.length == 0 || sourceRate <= 0) {
            throw new IllegalArgumentException("Pocket reference audio and sample rate are required");
        }
        float[] trimmed = trimPrompt(audio, sourceRate, cancelled);
        if (sourceRate == SAMPLE_RATE) {
            return trimmed;
        }
        return resample(trimmed, sourceRate, SAMPLE_RATE, cancelled);
    }

    static float[] readMono24k(Path wav, BooleanSupplier cancelled) throws Exception {
        PocketModelRuntime.throwIfCancelled(cancelled);
        if (wav == null) {
            throw new IllegalArgumentException("Pocket-TTS reference audio is missing");
        }
        TtsReferenceAudio reference = REFERENCE_AUDIO_LOADER.loadMono(
                wav, cancelled);
        PocketModelRuntime.throwIfCancelled(cancelled);
        return prepareReference(reference.samples(), reference.sampleRate(), cancelled);
    }

    private static float[] trimPrompt(float[] audio, int sampleRate, BooleanSupplier cancelled) {
        int window = Math.max(1, Math.round(sampleRate / 50.0f));
        int windows = audio.length / window;
        int first = -1;
        int last = -1;
        for (int i = 0; i < windows; i++) {
            if ((i & 255) == 0) {
                PocketModelRuntime.throwIfCancelled(cancelled);
            }
            double sum = 0;
            for (int j = 0; j < window; j++) {
                float value = audio[i * window + j];
                sum += value * value;
            }
            if (Math.sqrt(sum / window) > 1e-3) {
                if (first < 0) {
                    first = i;
                }
                last = i;
            }
        }
        if (first < 0) {
            throw new IllegalArgumentException("Pocket reference contains no audible speech");
        }
        int start = Math.max(0, (first - 1) * window);
        int end = Math.min(audio.length, (last + 1) * window);
        int maximumSamples = Math.multiplyExact(sampleRate, MAX_REFERENCE_AUDIO_SECONDS);
        return Arrays.copyOfRange(audio, start, start + Math.min(end - start, maximumSamples));
    }

    private static float[] padToMultiple(float[] audio, int frame) {
        int extra = (frame - audio.length % frame) % frame;
        return extra == 0 ? audio : Arrays.copyOf(audio, audio.length + extra);
    }

    private static float[] resample(float[] input, int from, int to, BooleanSupplier cancelled) {
        int gcd = gcd(from, to);
        int up = to / gcd;
        int down = from / gcd;
        if (up == 1 && down == 2) {
            return resamplePoly2(input, cancelled);
        }
        int outputLength = (int) Math.round(input.length * (double) to / from);
        float[] output = new float[outputLength];
        double cutoff = 0.45 * Math.min(1.0, to / (double) from);
        int radius = 24;
        for (int n = 0; n < outputLength; n++) {
            if ((n & 1023) == 0) {
                PocketModelRuntime.throwIfCancelled(cancelled);
            }
            double position = n * (double) down / up;
            int center = (int) Math.round(position);
            double sum = 0;
            double weight = 0;
            for (int k = -radius; k <= radius; k++) {
                int index = center + k;
                if (index < 0 || index >= input.length) {
                    continue;
                }
                double distance = index - position;
                double sinc = distance == 0 ? 1 : Math.sin(2 * Math.PI * cutoff * distance) / (2 * Math.PI * cutoff * distance);
                double w = 2 * cutoff * sinc * (0.54 + 0.46 * Math.cos(Math.PI * distance / (radius + 1)));
                sum += input[index] * w;
                weight += w;
            }
            output[n] = weight == 0 ? 0f : (float) (sum / weight);
        }
        return output;
    }

    private static float[] resamplePoly2(float[] input, BooleanSupplier cancelled) {
        int half = 20;
        int taps = 2 * half + 1;
        double[] filter = new double[taps];
        double cutoff = 0.5;
        for (int i = 0; i < taps; i++) {
            int m = i - half;
            double sinc = m == 0 ? 1 : Math.sin(Math.PI * cutoff * m) / (Math.PI * cutoff * m);
            double ratio = m / (double) half;
            double kaiser = besselI0(5.0 * Math.sqrt(Math.max(0, 1 - ratio * ratio))) / besselI0(5.0);
            filter[i] = sinc * kaiser;
        }
        double sum = 0;
        for (double value : filter) {
            sum += value;
        }
        for (int i = 0; i < taps; i++) {
            filter[i] /= sum;
        }
        int outputLength = (input.length + 1) / 2;
        float[] output = new float[outputLength];
        for (int n = 0; n < outputLength; n++) {
            if ((n & 1023) == 0) {
                PocketModelRuntime.throwIfCancelled(cancelled);
            }
            int center = n * 2;
            double value = 0;
            for (int k = 0; k < taps; k++) {
                int index = center + k - half;
                if (index >= 0 && index < input.length) {
                    value += input[index] * filter[k];
                }
            }
            output[n] = (float) value;
        }
        return output;
    }

    private static double besselI0(double x) {
        double sum = 1;
        double term = 1;
        for (int k = 1; k < 25; k++) {
            term *= (x / (2.0 * k)) * (x / (2.0 * k));
            sum += term;
        }
        return sum;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int temp = a % b;
            a = b;
            b = temp;
        }
        return Math.max(1, a);
    }

    @Override
    public synchronized void close() {
        runtime.close();
    }

    private record Prepared(PocketModelRuntime.State state, int maxFrames) {
    }

    @FunctionalInterface
    private interface FrameConsumer {
        void accept(float[] frame) throws Exception;
    }
}
