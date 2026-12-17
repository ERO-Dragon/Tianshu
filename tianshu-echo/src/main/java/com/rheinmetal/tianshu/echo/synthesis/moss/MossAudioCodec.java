package com.rheinmetal.tianshu.echo.synthesis.moss;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.IGameEnvironment;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Owns MOSS prompt encoding and full/streaming audio codec execution. */
final class MossAudioCodec {
    private static final int DECODE_CHUNK_FRAMES = 8;
    private static final int MAX_REFERENCE_AUDIO_SECONDS = 30;
    private static final long MAX_REFERENCE_SOURCE_PCM_BYTES = 64L * 1024 * 1024;
    private static final long MAX_REFERENCE_FLOAT_BUFFER_BYTES = 64L * 1024 * 1024;
    private static final int ACCUMULATOR_PEAK_BUFFER_FACTOR = 3;
    private static final int PCM_READ_BUFFER_BYTES = 8192;
    private static final int MAX_SOURCE_CHANNELS = 32;

    private final IGameEnvironment env;
    private final MossModelRuntime modelRuntime;

    MossAudioCodec(IGameEnvironment env, MossModelRuntime modelRuntime) {
        this.env = env;
        this.modelRuntime = modelRuntime;
    }

    int channels() {
        return Math.max(
                1,
                modelRuntime.codecMeta().getAsJsonObject("codec_config").get("channels").getAsInt()
        );
    }

    List<List<Integer>> encodePromptAudioCodes(Path wavPath) throws Exception {
        return encodePromptAudioCodes(wavPath, () -> false);
    }

    List<List<Integer>> encodePromptAudioCodes(Path wavPath, BooleanSupplier cancellationRequested) throws Exception {
        BooleanSupplier cancellation = cancellationRequested == null ? () -> false : cancellationRequested;
        throwIfCancelled(cancellation);
        if (wavPath == null || !Files.isRegularFile(wavPath)) {
            throw new IOException("MOSS reference audio file does not exist: " + wavPath);
        }

        int targetSampleRate = modelRuntime.sampleRate();
        DecodedWav decodedWav = readWavAsFloatChannels(wavPath, channels(), cancellation);
        throwIfCancelled(cancellation);
        float[][] promptChannels = resampleIfNeeded(
                decodedWav.channels(), decodedWav.sampleRate(), targetSampleRate, cancellation);
        throwIfCancelled(cancellation);

        float[][][] waveform = new float[][][]{promptChannels};
        int waveformLength = promptChannels.length == 0 ? 0 : promptChannels[0].length;
        try (OnnxTensor waveformTensor = OnnxTensor.createTensor(modelRuntime.environment(), waveform);
             OnnxTensor lengthsTensor = OnnxTensor.createTensor(
                     modelRuntime.environment(),
                     IntBuffer.wrap(new int[]{waveformLength}),
                     new long[]{1}
             )) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("waveform", waveformTensor);
            inputs.put("input_lengths", lengthsTensor);
            try (OrtSession.Result result = modelRuntime.requireSession("codec_encode").run(inputs)) {
                throwIfCancelled(cancellation);
                int[][][] audioCodes = (int[][][]) result.get("audio_codes").orElseThrow().getValue();
                int codeLength = ((int[]) result.get("audio_code_lengths").orElseThrow().getValue())[0];
                int numQuantizers = modelRuntime.codecMeta()
                        .getAsJsonObject("codec_config")
                        .get("num_quantizers")
                        .getAsInt();

                List<List<Integer>> promptAudioCodes = new ArrayList<>(codeLength);
                for (int frameIndex = 0; frameIndex < codeLength; frameIndex++) {
                    List<Integer> frame = new ArrayList<>(numQuantizers);
                    for (int quantizer = 0; quantizer < numQuantizers; quantizer++) {
                        frame.add(audioCodes[0][frameIndex][quantizer]);
                    }
                    promptAudioCodes.add(frame);
                }
                return promptAudioCodes;
            }
        }
    }

    /**
     * Decodes a whole frame list in fixed windows through the streaming decoder.
     *
     * <p>The one-shot {@code codec_decode} session materialises a tensor that grows with the
     * utterance; on a runaway generation (hundreds of frames) it asked ONNX Runtime for gigabytes of
     * contiguous memory and failed, so a long result could not be decoded at all. Windowed decoding
     * keeps the footprint flat and is the same session the playback path already uses per batch.</p>
     */
    MossTtsService.DecodeResult decodeFullAudio(List<List<Integer>> generatedFrames) throws Exception {
        return decodeFullAudio(generatedFrames, () -> false);
    }

    MossTtsService.DecodeResult decodeFullAudio(
            List<List<Integer>> generatedFrames,
            BooleanSupplier cancellationRequested
    ) throws Exception {
        if (generatedFrames == null || generatedFrames.isEmpty()) {
            return emptyResult();
        }
        BooleanSupplier cancellation = cancellationRequested == null ? () -> false : cancellationRequested;
        throwIfCancelled(cancellation);
        List<float[][]> audioChunks;
        try (StreamingDecoder decoder = openStreamingDecoder()) {
            audioChunks = decodeFullAudioWindows(generatedFrames, cancellation, decoder::decodeFrames);
        }
        float[][] channels = mergeChannelChunks(audioChunks);
        return new MossTtsService.DecodeResult(
                channels,
                channels.length == 0 ? 0 : channels[0].length
        );
    }

    static List<float[][]> decodeFullAudioWindows(
            List<List<Integer>> generatedFrames,
            BooleanSupplier cancellationRequested,
            AudioWindowDecoder decoder
    ) throws Exception {
        if (generatedFrames == null || generatedFrames.isEmpty()) {
            return List.of();
        }
        BooleanSupplier cancellation = cancellationRequested == null ? () -> false : cancellationRequested;
        List<float[][]> audioChunks = new ArrayList<>();
        for (int startIndex = 0; startIndex < generatedFrames.size(); startIndex += DECODE_CHUNK_FRAMES) {
            throwIfCancelled(cancellation);
            int endIndex = Math.min(startIndex + DECODE_CHUNK_FRAMES, generatedFrames.size());
            MossTtsService.DecodeResult decoded = decoder.decode(generatedFrames.subList(startIndex, endIndex));
            throwIfCancelled(cancellation);
            if (decoded != null && decoded.audioLength > 0) {
                audioChunks.add(decoded.channels);
            }
        }
        return audioChunks;
    }

    private static void throwIfCancelled(BooleanSupplier cancellation) {
        if (cancellation.getAsBoolean()) {
            throw new CancellationException("TTS_MOSS_AUDIO_DECODE_CANCELLED");
        }
    }

    @FunctionalInterface
    interface AudioWindowDecoder {
        MossTtsService.DecodeResult decode(List<List<Integer>> frames) throws Exception;
    }

    StreamingDecoder openStreamingDecoder() throws OrtException {
        return new StreamingDecoder();
    }

    final class StreamingDecoder implements AutoCloseable {
        private final Map<String, String> outputToInputName;
        private final JsonArray stateOutputNames;
        private Map<String, OnnxTensor> initialFeeds;
        /** Kept open between calls: its state tensors are fed back as the next step's inputs. */
        private OrtSession.Result stateResult;
        private boolean closed;

        private StreamingDecoder() throws OrtException {
            Map<String, String> outputToInputName = buildStreamingOutputToInputMapping();
            JsonArray stateOutputNames = modelRuntime.codecMeta()
                    .getAsJsonObject("onnx")
                    .getAsJsonArray("decode_step_output_names");
            Map<String, OnnxTensor> initialFeeds = createStreamingDecodeState();
            this.outputToInputName = outputToInputName;
            this.stateOutputNames = stateOutputNames;
            this.initialFeeds = initialFeeds;
        }

        MossTtsService.DecodeResult decodeFrames(List<List<Integer>> frames) throws Exception {
            if (frames == null || frames.isEmpty()) {
                return emptyResult();
            }
            List<List<Integer>> frameChunk = new ArrayList<>(frames);
            int frameCount = frameChunk.size();
            Map<String, OnnxTensor> stateInputs = currentStateInputs();
            try (OnnxTensor audioCodesTensor = OnnxTensor.createTensor(
                         modelRuntime.environment(), toAudioCodes(frameChunk)
                 );
                 OnnxTensor audioLengthsTensor = OnnxTensor.createTensor(
                         modelRuntime.environment(),
                         IntBuffer.wrap(new int[]{frameCount}),
                         new long[]{1}
                 )) {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("audio_codes", audioCodesTensor);
                inputs.put("audio_code_lengths", audioLengthsTensor);
                inputs.putAll(stateInputs);
                OrtSession.Result next = modelRuntime.requireSession("codec_decode_step").run(inputs);
                boolean adopted = false;
                try {
                    float[][][] audio = (float[][][]) next.get("audio").orElseThrow().getValue();
                    int audioLength = ((int[]) next.get("audio_lengths").orElseThrow().getValue())[0];
                    MossTtsService.DecodeResult decoded = new MossTtsService.DecodeResult(
                            sliceChannelMajorAudio(audio, 0, audioLength),
                            audioLength
                    );
                    adoptState(next);
                    adopted = true;
                    return decoded;
                } finally {
                    if (!adopted) {
                        next.close();
                    }
                }
            }
        }

        /**
         * The codec step output tensors are handed straight back as the next step's inputs. The previous
         * result owns them, so it must stay open until the next run has consumed them; only then is it
         * closed. This removes the native→Java→native copy that {@code cloneTensor} used to perform for
         * every state tensor on every batch.
         */
        private Map<String, OnnxTensor> currentStateInputs() throws Exception {
            if (stateResult == null) {
                return initialFeeds;
            }
            Map<String, OnnxTensor> inputs = new HashMap<>();
            for (int index = 2; index < stateOutputNames.size(); index++) {
                String outputName = stateOutputNames.get(index).getAsString();
                OnnxValue value = stateResult.get(outputName).orElseThrow();
                if (!(value instanceof OnnxTensor tensor)) {
                    throw new IllegalStateException("Unexpected MOSS codec state type: " + value.getClass());
                }
                inputs.put(outputToInputName.getOrDefault(outputName, outputName), tensor);
            }
            return inputs;
        }

        private void adoptState(OrtSession.Result next) {
            OrtSession.Result previous = stateResult;
            stateResult = next;
            if (previous != null) {
                closeResult(previous);
            } else {
                closeTensors(initialFeeds);
                initialFeeds = Map.of();
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            OrtSession.Result ownedResult = stateResult;
            stateResult = null;
            closeResult(ownedResult);
            closeTensors(initialFeeds);
            initialFeeds = Map.of();
        }
    }

    private Map<String, OnnxTensor> createStreamingDecodeState() throws OrtException {
        JsonObject streamingDecode = modelRuntime.codecMeta().getAsJsonObject("streaming_decode");
        Map<String, OnnxTensor> state = new HashMap<>();
        try {
            JsonArray transformerOffsets = streamingDecode.getAsJsonArray("transformer_offsets");
            for (JsonObject spec : objects(transformerOffsets)) {
                long[] shape = jsonArrayToLongArray(spec.getAsJsonArray("shape"));
                IntBuffer zeros = IntBuffer.wrap(new int[Math.toIntExact(product(shape))]);
                state.put(
                        spec.get("input_name").getAsString(),
                        OnnxTensor.createTensor(modelRuntime.environment(), zeros, shape)
                );
            }

            JsonArray attentionCaches = streamingDecode.getAsJsonArray("attention_caches");
            for (JsonObject spec : objects(attentionCaches)) {
                long[] offsetShape = jsonArrayToLongArray(spec.getAsJsonArray("offset_shape"));
                state.put(
                        spec.get("offset_input_name").getAsString(),
                        OnnxTensor.createTensor(
                                modelRuntime.environment(),
                                IntBuffer.wrap(new int[Math.toIntExact(product(offsetShape))]),
                                offsetShape
                        )
                );

                long[] cacheShape = jsonArrayToLongArray(spec.getAsJsonArray("cache_shape"));
                state.put(
                        spec.get("cached_keys_input_name").getAsString(),
                        OnnxTensor.createTensor(
                                modelRuntime.environment(),
                                FloatBuffer.wrap(new float[Math.toIntExact(product(cacheShape))]),
                                cacheShape
                        )
                );
                state.put(
                        spec.get("cached_values_input_name").getAsString(),
                        OnnxTensor.createTensor(
                                modelRuntime.environment(),
                                FloatBuffer.wrap(new float[Math.toIntExact(product(cacheShape))]),
                                cacheShape
                        )
                );

                long[] positionsShape = jsonArrayToLongArray(spec.getAsJsonArray("positions_shape"));
                int[] positions = new int[Math.toIntExact(product(positionsShape))];
                Arrays.fill(positions, -1);
                state.put(
                        spec.get("cached_positions_input_name").getAsString(),
                        OnnxTensor.createTensor(
                                modelRuntime.environment(),
                                IntBuffer.wrap(positions),
                                positionsShape
                        )
                );
            }
            return state;
        } catch (OrtException | RuntimeException | Error failure) {
            closeTensors(state);
            throw failure;
        }
    }

    private Map<String, String> buildStreamingOutputToInputMapping() {
        JsonObject streamingDecode = modelRuntime.codecMeta().getAsJsonObject("streaming_decode");
        Map<String, String> mapping = new HashMap<>();
        for (JsonObject spec : objects(streamingDecode.getAsJsonArray("transformer_offsets"))) {
            mapping.put(spec.get("output_name").getAsString(), spec.get("input_name").getAsString());
        }
        for (JsonObject spec : objects(streamingDecode.getAsJsonArray("attention_caches"))) {
            mapping.put(spec.get("offset_output_name").getAsString(), spec.get("offset_input_name").getAsString());
            mapping.put(
                    spec.get("cached_keys_output_name").getAsString(),
                    spec.get("cached_keys_input_name").getAsString()
            );
            mapping.put(
                    spec.get("cached_values_output_name").getAsString(),
                    spec.get("cached_values_input_name").getAsString()
            );
            mapping.put(
                    spec.get("cached_positions_output_name").getAsString(),
                    spec.get("cached_positions_input_name").getAsString()
            );
        }
        return mapping;
    }

    static float[][] mergeChannelChunks(List<float[][]> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return new float[0][];
        }
        int channels = chunks.get(0).length;
        int totalSamples = 0;
        for (float[][] chunk : chunks) {
            if (chunk.length != channels) {
                throw new IllegalArgumentException("MOSS codec chunk channel count changed during decode");
            }
            totalSamples += chunk.length == 0 ? 0 : chunk[0].length;
        }

        float[][] merged = new float[channels][totalSamples];
        int offset = 0;
        for (float[][] chunk : chunks) {
            int chunkSamples = chunk.length == 0 ? 0 : chunk[0].length;
            for (int channel = 0; channel < channels; channel++) {
                if (chunk[channel].length != chunkSamples) {
                    throw new IllegalArgumentException("MOSS codec chunk channels have different lengths");
                }
                System.arraycopy(chunk[channel], 0, merged[channel], offset, chunkSamples);
            }
            offset += chunkSamples;
        }
        return merged;
    }

    private static List<JsonObject> objects(JsonArray array) {
        List<JsonObject> result = new ArrayList<>(array.size());
        array.forEach(element -> result.add(element.getAsJsonObject()));
        return result;
    }

    private static int[][][] toAudioCodes(List<List<Integer>> frames) {
        int codeWidth = frames.get(0).size();
        int[][][] audioCodes = new int[1][frames.size()][codeWidth];
        for (int frameIndex = 0; frameIndex < frames.size(); frameIndex++) {
            List<Integer> frame = frames.get(frameIndex);
            if (frame.size() != codeWidth) {
                throw new IllegalArgumentException("MOSS audio-code frame width changed during decode");
            }
            for (int codeIndex = 0; codeIndex < codeWidth; codeIndex++) {
                audioCodes[0][frameIndex][codeIndex] = frame.get(codeIndex);
            }
        }
        return audioCodes;
    }

    private static MossTtsService.DecodeResult emptyResult() {
        return new MossTtsService.DecodeResult(new float[0][], 0);
    }

    private static float[][] sliceChannelMajorAudio(float[][][] audio, int startSample, int endSample) {
        int channels = audio[0].length;
        float[][] result = new float[channels][];
        for (int channelIndex = 0; channelIndex < channels; channelIndex++) {
            result[channelIndex] = Arrays.copyOfRange(audio[0][channelIndex], startSample, endSample);
        }
        return result;
    }

    private DecodedWav readWavAsFloatChannels(
            Path wavPath,
            int targetChannels,
            BooleanSupplier cancellationRequested
    ) throws Exception {
        throwIfCancelled(cancellationRequested);
        try (AudioInputStream sourceStream = AudioSystem.getAudioInputStream(wavPath.toFile())) {
            return readWavAsFloatChannels(sourceStream, targetChannels, cancellationRequested);
        }
    }

    static DecodedWav readWavAsFloatChannels(AudioInputStream sourceStream, int targetChannels) throws Exception {
        return readWavAsFloatChannels(sourceStream, targetChannels, () -> false);
    }

    static DecodedWav readWavAsFloatChannels(
            AudioInputStream sourceStream,
            int targetChannels,
            BooleanSupplier cancellationRequested
    ) throws Exception {
        BooleanSupplier cancellation = cancellationRequested == null ? () -> false : cancellationRequested;
        throwIfCancelled(cancellation);
        AudioFormat sourceFormat = sourceStream.getFormat();
        float sourceSampleRate = sourceFormat.getSampleRate();
        int sampleRate = Math.round(sourceSampleRate);
        int sourceChannels = sourceFormat.getChannels();
        if (!Float.isFinite(sourceSampleRate) || sampleRate <= 0 || sourceChannels <= 0) {
            throw new IOException("MOSS reference audio has an invalid sample rate or channel count");
        }
        if (targetChannels <= 0) {
            throw new IOException("MOSS reference audio target channel count is invalid");
        }
        if (sourceChannels > MAX_SOURCE_CHANNELS) {
            throw new IOException("MOSS reference audio has too many channels");
        }
        int frameSize;
        try {
            frameSize = Math.multiplyExact(sourceChannels, 2);
        } catch (ArithmeticException invalidChannelCount) {
            throw new IOException("MOSS reference audio has too many channels", invalidChannelCount);
        }
        AudioFormat pcmFormat = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                sourceSampleRate,
                16,
                sourceChannels,
                frameSize,
                sourceSampleRate,
                false
        );
        try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(pcmFormat, sourceStream)) {
            long maxSamplesByBytes = MAX_REFERENCE_SOURCE_PCM_BYTES / frameSize;
            long maxSamplesByDuration = (long) sampleRate * MAX_REFERENCE_AUDIO_SECONDS;
            long bytesPerTargetSample = (long) targetChannels * Float.BYTES;
            long maxSamplesByDecodedBuffers = MAX_REFERENCE_FLOAT_BUFFER_BYTES
                    / (bytesPerTargetSample * ACCUMULATOR_PEAK_BUFFER_FACTOR);
            long maxSamplesLong = Math.min(
                    Math.min(maxSamplesByBytes, maxSamplesByDuration),
                    maxSamplesByDecodedBuffers
            );
            if (maxSamplesLong <= 0L || maxSamplesLong > Integer.MAX_VALUE) {
                throw new IOException("MOSS reference audio limits are invalid for this format");
            }
            String tooLargeMessage = maxSamplesLong == maxSamplesByDecodedBuffers
                    ? "MOSS reference audio exceeds the decoded float-buffer limit"
                    : maxSamplesLong == maxSamplesByDuration
                    ? "MOSS reference audio exceeds the 30-second limit"
                    : "MOSS reference audio exceeds the 64 MiB source PCM limit";
            int maxSamples = (int) maxSamplesLong;
            long declaredFrames = pcmStream.getFrameLength();
            if (declaredFrames != AudioSystem.NOT_SPECIFIED && declaredFrames > maxSamplesLong) {
                throw new IOException(tooLargeMessage);
            }

            PcmChannelAccumulator accumulator = new PcmChannelAccumulator(
                    Math.max(1, targetChannels),
                    sourceChannels,
                    maxSamples
            );
            int inputSize = Math.max(PCM_READ_BUFFER_BYTES, frameSize);
            inputSize -= inputSize % frameSize;
            byte[] input = new byte[inputSize];
            int framesPerRead = inputSize / frameSize;
            long totalFramesRead = 0L;
            while (true) {
                throwIfCancelled(cancellation);
                long framesUntilLimit = maxSamplesLong - totalFramesRead;
                int framesToRead = (int) Math.min(framesPerRead, framesUntilLimit + 1L);
                int readLimit = framesToRead * frameSize;
                int bytesRead = pcmStream.read(input, 0, readLimit);
                if (bytesRead < 0) {
                    break;
                }
                if (bytesRead == 0) {
                    throw new IOException("MOSS reference audio stream made no read progress");
                }
                if (bytesRead % frameSize != 0) {
                    throw new IOException("MOSS reference audio stream returned a partial PCM frame");
                }
                int frameCount = bytesRead / frameSize;
                if (frameCount > framesUntilLimit) {
                    throw new IOException(tooLargeMessage);
                }
                accumulator.append(input, frameCount, frameSize, cancellation);
                totalFramesRead += frameCount;
            }
            throwIfCancelled(cancellation);
            return new DecodedWav(accumulator.toChannels(), sampleRate);
        }
    }

    private static float[][] resampleIfNeeded(
            float[][] channels,
            int sourceRate,
            int targetRate,
            BooleanSupplier cancellationRequested
    ) {
        BooleanSupplier cancellation = cancellationRequested == null ? () -> false : cancellationRequested;
        throwIfCancelled(cancellation);
        if (sourceRate <= 0 || targetRate <= 0) {
            throw new IllegalArgumentException("MOSS audio sample rates must be positive");
        }
        if (sourceRate == targetRate) {
            return channels;
        }
        double ratio = (double) targetRate / sourceRate;
        int sourceLength = channels.length == 0 ? 0 : channels[0].length;
        double newLengthValue = sourceLength * ratio;
        if (!Double.isFinite(newLengthValue) || newLengthValue > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("MOSS resampled audio is too large");
        }
        int newLength = (int) newLengthValue;
        long sourceBufferBytes = (long) channels.length * sourceLength * Float.BYTES;
        long resampledBufferBytes = (long) channels.length * newLength * Float.BYTES;
        long estimatedPeakBytes = sourceBufferBytes * ACCUMULATOR_PEAK_BUFFER_FACTOR + resampledBufferBytes;
        if (estimatedPeakBytes > MAX_REFERENCE_FLOAT_BUFFER_BYTES) {
            throw new IllegalArgumentException("MOSS reference audio exceeds the decoded float-buffer limit");
        }
        float[][] result = new float[channels.length][newLength];
        for (int channel = 0; channel < channels.length; channel++) {
            float[] source = channels[channel];
            for (int index = 0; index < newLength; index++) {
                if ((index & 4095) == 0) {
                    throwIfCancelled(cancellation);
                }
                double sourcePosition = index / ratio;
                int sourceIndex = (int) sourcePosition;
                if (sourceIndex + 1 < source.length) {
                    float fraction = (float) (sourcePosition - sourceIndex);
                    result[channel][index] = source[sourceIndex] * (1 - fraction)
                            + source[sourceIndex + 1] * fraction;
                } else if (sourceIndex < source.length) {
                    result[channel][index] = source[sourceIndex];
                }
            }
        }
        return result;
    }

    record DecodedWav(float[][] channels, int sampleRate) {
    }

    private static final class PcmChannelAccumulator {
        private final int targetChannelCount;
        private final int sourceChannelCount;
        private final int maxSampleCount;
        private float[][] channels;
        private int sampleCount;

        private PcmChannelAccumulator(int targetChannelCount, int sourceChannelCount, int maxSampleCount) {
            this.targetChannelCount = targetChannelCount;
            this.sourceChannelCount = sourceChannelCount;
            this.maxSampleCount = maxSampleCount;
            int initialCapacity = Math.min(1024, maxSampleCount);
            this.channels = new float[targetChannelCount][initialCapacity];
        }

        private void append(
                byte[] bytes,
                int frameCount,
                int frameSize,
                BooleanSupplier cancellationRequested
        ) throws IOException {
            if (frameCount <= 0) {
                return;
            }
            if (frameCount > maxSampleCount - sampleCount) {
                throw new IOException("MOSS reference audio exceeds its decoded PCM limits");
            }
            ensureCapacity(sampleCount + frameCount);
            for (int frame = 0; frame < frameCount; frame++) {
                if ((frame & 1023) == 0) {
                    throwIfCancelled(cancellationRequested);
                }
                int frameOffset = frame * frameSize;
                for (int targetChannel = 0; targetChannel < targetChannelCount; targetChannel++) {
                    int sourceChannel = Math.min(targetChannel, sourceChannelCount - 1);
                    int sampleOffset = frameOffset + sourceChannel * 2;
                    short sample = (short) ((bytes[sampleOffset + 1] << 8) | (bytes[sampleOffset] & 0xFF));
                    channels[targetChannel][sampleCount + frame] = Math.max(
                            -1.0f,
                            Math.min(1.0f, sample / 32768.0f)
                    );
                }
            }
            sampleCount += frameCount;
        }

        private void ensureCapacity(int requiredCapacity) {
            if (channels[0].length >= requiredCapacity) {
                return;
            }
            int doubledCapacity = channels[0].length > maxSampleCount / 2
                    ? maxSampleCount
                    : channels[0].length * 2;
            int newCapacity = Math.min(maxSampleCount, Math.max(requiredCapacity, doubledCapacity));
            float[][] expanded = new float[targetChannelCount][newCapacity];
            for (int channel = 0; channel < channels.length; channel++) {
                System.arraycopy(channels[channel], 0, expanded[channel], 0, sampleCount);
            }
            channels = expanded;
        }

        private float[][] toChannels() {
            float[][] result = new float[targetChannelCount][];
            for (int channel = 0; channel < targetChannelCount; channel++) {
                result[channel] = Arrays.copyOf(channels[channel], sampleCount);
            }
            return result;
        }
    }

    private static long[] jsonArrayToLongArray(JsonArray array) {
        long[] result = new long[array.size()];
        for (int index = 0; index < array.size(); index++) {
            result[index] = array.get(index).getAsLong();
        }
        return result;
    }

    private static long product(long[] values) {
        long product = 1;
        for (long value : values) {
            product = Math.multiplyExact(product, value);
        }
        return product;
    }

    private static void closeValue(OnnxValue value) {
        if (value == null) {
            return;
        }
        try {
            value.close();
        } catch (Exception ignored) {
        }
    }

    private static void closeTensors(Map<String, OnnxTensor> tensors) {
        if (tensors == null) {
            return;
        }
        for (OnnxTensor tensor : tensors.values()) {
            closeValue(tensor);
        }
        tensors.clear();
    }

    private static void closeResult(OrtSession.Result result) {
        if (result == null) {
            return;
        }
        try {
            result.close();
        } catch (Exception ignored) {
        }
    }
}
