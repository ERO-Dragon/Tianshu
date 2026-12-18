package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The numbers and tables {@code assets/config.json} publishes for one ZONOS3 checkpoint.
 *
 * <p>Every value the backend needs is read here rather than written into the code: the release ships this file beside
 * the graphs, so a re-exported or retuned checkpoint keeps working, and a ported constant that silently disagrees with
 * the graph becomes impossible.</p>
 */
public record Zonos3Config(
        LanguageModel lm,
        Generation generation,
        Speaker speaker,
        Codec codec,
        int samplingRate
) {
    public static Zonos3Config load(Path configJson) throws IOException {
        JsonObject root;
        try (Reader reader = Files.newBufferedReader(configJson, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader).getAsJsonObject();
        }
        return new Zonos3Config(
                LanguageModel.read(section(root, "lm", configJson), configJson),
                Generation.read(section(root, "generation", configJson), configJson),
                Speaker.read(section(root, "speaker_encoder", configJson), configJson),
                Codec.read(section(root, "codec", configJson), configJson),
                integer(root, "sampling_rate", configJson)
        );
    }

    /** The autoregressive language model's vocabulary, layouts and limits. */
    public record LanguageModel(
            int codebooks,
            int audioPadId,
            int codebookSize,
            int eoaId,
            int textVocab,
            int speakerDimension,
            int maxSequenceLength,
            int referenceMaxFrames,
            List<String> conditionNames,
            int[] conditionBucketCounts,
            Map<String, float[]> conditionEdges
    ) {
        static LanguageModel read(JsonObject object, Path source) throws IOException {
            JsonObject edges = object.has("condition_edges") ? object.getAsJsonObject("condition_edges") : new JsonObject();
            Map<String, float[]> parsed = new LinkedHashMap<>();
            for (String name : edges.keySet()) {
                parsed.put(name, floats(edges.getAsJsonArray(name)));
            }
            return new LanguageModel(
                    integer(object, "n_codebooks", source),
                    integer(object, "audio_pad_id", source),
                    integer(object, "codebook_size", source),
                    integer(object, "eoa_id", source),
                    integer(object, "text_vocab", source),
                    integer(object, "speaker_embedding_dim", source),
                    integer(object, "max_seqlen", source),
                    integer(object, "reference_max_frames", source),
                    strings(object.getAsJsonArray("condition_names")),
                    integers(object.getAsJsonArray("condition_bucket_counts")),
                    Collections.unmodifiableMap(parsed)
            );
        }

        /** Rows one prompt may occupy; the graphs are exported for this many rows of cache. */
        public int width() {
            return codebooks + 1;
        }

        /**
         * The absolute index the LM's condition tables give {@code bucket} of {@code table}.
         *
         * <p>The graph holds one embedding table per condition name, each with a trailing "unknown" bucket, so a
         * bucket is addressed by its table's start plus the bucket itself. Sending the bare bucket silently reads
         * another table.</p>
         */
        public int conditionIndex(int table, int bucket) {
            int offset = 0;
            for (int index = 0; index < table; index++) {
                offset += conditionBucketCounts[index] + 1;
            }
            return offset + bucket;
        }

        /** The bucket that means "not specified", which is one past the last edge of a table. */
        public int unknownBucket(int table) {
            return conditionBucketCounts[table];
        }
    }

    /** Sampling defaults and the audio-output stage. */
    public record Generation(
            int silencePrefillFrames,
            int silencePrefillMaxFrames,
            int overlapFrames,
            int[] silenceFrame,
            double headroomDb,
            double outputLimitDbfs,
            double temperature,
            int topK,
            double topP,
            double minP,
            int repetitionWindow,
            double repetitionPenalty,
            int repetitionCodebooks,
            int decodeContextFrames
    ) {
        static Generation read(JsonObject object, Path source) throws IOException {
            return new Generation(
                    integer(object, "silence_prefill_frames", source),
                    integer(object, "silence_prefill_max_frames", source),
                    integer(object, "overlap_frames", source),
                    integers(object.getAsJsonArray("silence_frame")),
                    number(object, "headroom_db", source),
                    number(object, "output_limit_dbfs", source),
                    number(object, "temperature", source),
                    integer(object, "topk", source),
                    number(object, "top_p", source),
                    number(object, "min_p", source),
                    integer(object, "repetition_window", source),
                    number(object, "repetition_penalty", source),
                    integer(object, "repetition_codebooks", source),
                    integer(object, "decode_context_frames", source)
            );
        }

        /** The sampler settings this checkpoint was released with. */
        public Zonos3Sampler.Settings sampling() {
            return new Zonos3Sampler.Settings(
                    temperature, topK, topP, minP, repetitionWindow, repetitionPenalty, repetitionCodebooks);
        }
    }

    /** The Kaldi fbank front end of the speaker encoder. */
    public record Speaker(
            int sampleRate,
            int melBins,
            double frameLengthMs,
            double frameShiftMs,
            double waveformScale,
            double maxSeconds,
            int embeddingDimension
    ) {
        static Speaker read(JsonObject object, Path source) throws IOException {
            return new Speaker(
                    integer(object, "sample_rate", source),
                    integer(object, "num_mel_bins", source),
                    number(object, "frame_length_ms", source),
                    number(object, "frame_shift_ms", source),
                    number(object, "waveform_scale", source),
                    number(object, "max_seconds", source),
                    integer(object, "embed_dim", source)
            );
        }
    }

    /** What one codec frame covers in samples. */
    public record Codec(int hop, int codebookSize) {
        static Codec read(JsonObject object, Path source) throws IOException {
            return new Codec(integer(object, "hop", source), integer(object, "codebook_size", source));
        }
    }

    private static JsonObject section(JsonObject root, String name, Path source) throws IOException {
        if (!root.has(name) || !root.get(name).isJsonObject()) {
            throw new IOException("config.json has no '" + name + "' object: " + source);
        }
        return root.getAsJsonObject(name);
    }

    private static int integer(JsonObject object, String name, Path source) throws IOException {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            throw new IOException("config.json is missing '" + name + "': " + source);
        }
        return element.getAsInt();
    }

    private static double number(JsonObject object, String name, Path source) throws IOException {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            throw new IOException("config.json is missing '" + name + "': " + source);
        }
        return element.getAsDouble();
    }

    private static int[] integers(JsonArray array) throws IOException {
        if (array == null) {
            throw new IOException("config.json is missing an integer array");
        }
        int[] values = new int[array.size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = array.get(index).getAsInt();
        }
        return values;
    }

    private static float[] floats(JsonArray array) throws IOException {
        if (array == null) {
            throw new IOException("config.json is missing a numeric array");
        }
        float[] values = new float[array.size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = array.get(index).getAsFloat();
        }
        return values;
    }

    private static List<String> strings(JsonArray array) throws IOException {
        if (array == null) {
            throw new IOException("config.json is missing a string array");
        }
        List<String> values = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            values.add(element.getAsString());
        }
        return List.copyOf(values);
    }
}
