package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The release's built-in voices: a name, its speaker embedding, and the codec codes of its recording.
 *
 * <p>The embedding alone is the weaker half. The reference implementation picks the reference prefix for a built-in
 * voice, which means the codes — the model's own view of how that voice sounds — and only falls back to the speaker row
 * for a bare embedding. A request naming a voice therefore gets both, exactly as {@code voices.json} and
 * {@code voices.safetensors} ship them.</p>
 *
 * <p>Reads the safetensors container directly (8-byte header length, JSON header, then the buffers) so the backend
 * needs no new dependency for a 234 KB file it reads once per model load.</p>
 */
public final class Zonos3Voices {
    /** One built-in voice: its 192-value embedding and its reference codes, shaped {@code [frames][codebooks]}. */
    public record Voice(String name, float[] embedding, int[][] codes) {
    }

    private static final int HEADER_LENGTH_BYTES = Long.BYTES;
    private static final String METADATA = "__metadata__";
    private static final String EMBEDDING = ".embedding";
    private static final String CODES = ".codes";
    private static final String F32 = "F32";
    private static final String I32 = "I32";

    private final Map<String, Voice> voices;

    private Zonos3Voices(Map<String, Voice> voices) {
        this.voices = voices;
    }

    /**
     * Reads the voices a model ships.
     *
     * @param index    {@code voices.json}, which names the voices and gives them a language, style and gender
     * @param tensors  {@code voices.safetensors}, which holds the embedding and the codes per voice
     */
    public static Zonos3Voices load(Path index, Path tensors) throws IOException {
        if (!Files.isRegularFile(index) || !Files.isRegularFile(tensors)) {
            throw new IOException("ZONOS3 model has no built-in voices: " + index.getParent());
        }
        List<String> declared = declaredNames(index);
        Map<String, float[]> embeddings = new LinkedHashMap<>();
        Map<String, int[][]> codes = new LinkedHashMap<>();
        try (InputStream stream = Files.newInputStream(tensors)) {
            byte[] header = readHeader(stream);
            readTensors(stream, header, tensors, embeddings, codes);
        }
        Map<String, Voice> voices = new LinkedHashMap<>();
        for (String name : declared) {
            String key = name.toUpperCase(Locale.ROOT);
            float[] embedding = embeddings.get(key);
            int[][] voiceCodes = codes.get(key);
            if (embedding == null || voiceCodes == null) {
                throw new IOException("voices.safetensors is missing '" + name + "' that voices.json declares");
            }
            if (voices.putIfAbsent(key, new Voice(name, embedding, voiceCodes)) != null) {
                throw new IOException("ambiguous voice name in voices.json: " + name);
            }
        }
        if (voices.isEmpty()) {
            throw new IOException("voices.json declares no voices: " + index);
        }
        return new Zonos3Voices(voices);
    }

    /** The voice with this name, comparing case-insensitively, or {@code null} when the model has no such voice. */
    public Voice find(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String wanted = name.trim();
        return voices.get(wanted.toUpperCase(Locale.ROOT));
    }

    public List<String> names() {
        return voices.values().stream().map(Voice::name).toList();
    }

    public int size() {
        return voices.size();
    }

    /** Preserve display spelling and order. Only the lookup keys are case-insensitive. */
    private static List<String> declaredNames(Path index) throws IOException {
        JsonObject root;
        try (InputStream stream = Files.newInputStream(index)) {
            root = JsonParser.parseReader(new java.io.InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
        List<String> declared = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                throw new IOException("voices.json entry '" + entry.getKey() + "' is not an object");
            }
            declared.add(entry.getKey());
        }
        return declared;
    }

    private static byte[] readHeader(InputStream stream) throws IOException {
        byte[] length = stream.readNBytes(HEADER_LENGTH_BYTES);
        if (length.length != HEADER_LENGTH_BYTES) {
            throw new IOException("voices.safetensors is too short to hold a header");
        }
        long headerLength = ByteBuffer.wrap(length).order(ByteOrder.LITTLE_ENDIAN).getLong();
        if (headerLength <= 0 || headerLength > 1 << 24) {
            throw new IOException("voices.safetensors declares an implausible header of " + headerLength + " bytes");
        }
        byte[] header = stream.readNBytes((int) headerLength);
        if (header.length != headerLength) {
            throw new IOException("voices.safetensors ended inside its header");
        }
        return header;
    }

    private static void readTensors(
            InputStream stream,
            byte[] rawHeader,
            Path source,
            Map<String, float[]> embeddings,
            Map<String, int[][]> codes
    ) throws IOException {
        JsonObject header = JsonParser.parseString(new String(rawHeader, StandardCharsets.UTF_8)).getAsJsonObject();
        // The offsets in the header are relative to the start of the data area, so they index this array directly.
        byte[] data = stream.readAllBytes();
        for (Map.Entry<String, JsonElement> entry : header.entrySet()) {
            if (METADATA.equals(entry.getKey())) {
                continue;
            }
            String key = entry.getKey();
            JsonObject tensor = entry.getValue().getAsJsonObject();
            String dtype = tensor.get("dtype").getAsString();
            if (!F32.equals(dtype) && !I32.equals(dtype)) {
                throw new IOException(key + " has an unexpected dtype " + dtype + " in " + source);
            }
            ByteBuffer buffer = slice(data, tensor, key, source);
            String name = key.endsWith(EMBEDDING) ? key.substring(0, key.length() - EMBEDDING.length()) : null;
            if (name != null) {
                requireDtype(dtype, F32, key, source);
                embeddings.put(name.toUpperCase(Locale.ROOT), floats(buffer, tensor, key, source));
            } else if (key.endsWith(CODES)) {
                requireDtype(dtype, I32, key, source);
                codes.put(key.substring(0, key.length() - CODES.length()).toUpperCase(Locale.ROOT),
                        codes(buffer, tensor, key, source));
            }
        }
    }

    private static void requireDtype(String actual, String expected, String key, Path source) throws IOException {
        if (!expected.equals(actual)) {
            throw new IOException(key + " is " + actual + " but a " + expected + " was expected, in " + source);
        }
    }

    private static ByteBuffer slice(byte[] data, JsonObject tensor, String key, Path source) throws IOException {
        JsonElement declared = tensor.get("data_offsets");
        if (declared == null || declared.getAsJsonArray().size() != 2) {
            throw new IOException(key + " has no data_offsets in " + source);
        }
        long start = declared.getAsJsonArray().get(0).getAsLong();
        long end = declared.getAsJsonArray().get(1).getAsLong();
        if (start < 0 || end < start || end > data.length) {
            throw new IOException(key + " declares offsets beyond the file in " + source);
        }
        return ByteBuffer.wrap(data, (int) start, (int) (end - start)).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    private static float[] floats(ByteBuffer buffer, JsonObject tensor, String key, Path source) throws IOException {
        if (buffer.remaining() % Float.BYTES != 0) {
            throw new IOException(key + " does not hold whole float32 values in " + source);
        }
        float[] values = new float[buffer.remaining() / Float.BYTES];
        for (int index = 0; index < values.length; index++) {
            values[index] = buffer.getFloat();
        }
        requireShape(tensor, key, source, new int[]{values.length});
        return values;
    }

    private static int[][] codes(ByteBuffer buffer, JsonObject tensor, String key, Path source) throws IOException {
        int[] shape = shape(tensor, key, source);
        if (shape.length != 2) {
            throw new IOException(key + " must be [frames, codebooks], got " + List.of(shape));
        }
        if (buffer.remaining() != shape[0] * shape[1] * Integer.BYTES) {
            throw new IOException(key + " holds " + buffer.remaining() + " bytes, not " + shape[0] + "x" + shape[1]);
        }
        int[][] values = new int[shape[0]][shape[1]];
        for (int frame = 0; frame < shape[0]; frame++) {
            for (int book = 0; book < shape[1]; book++) {
                values[frame][book] = buffer.getInt();
            }
        }
        return values;
    }

    private static int[] shape(JsonObject tensor, String key, Path source) throws IOException {
        List<Integer> dimensions = new ArrayList<>();
        for (JsonElement dimension : tensor.get("shape").getAsJsonArray()) {
            dimensions.add(dimension.getAsInt());
        }
        int[] shape = new int[dimensions.size()];
        for (int index = 0; index < shape.length; index++) {
            if (dimensions.get(index) <= 0) {
                throw new IOException(key + " has a non-positive dimension in " + source);
            }
            shape[index] = dimensions.get(index);
        }
        return shape;
    }

    private static void requireShape(JsonObject tensor, String key, Path source, int[] expected) throws IOException {
        int[] actual = shape(tensor, key, source);
        if (!java.util.Arrays.equals(actual, expected)) {
            throw new IOException(key + " is " + List.of(actual) + " but its data is " + List.of(expected));
        }
    }
}
