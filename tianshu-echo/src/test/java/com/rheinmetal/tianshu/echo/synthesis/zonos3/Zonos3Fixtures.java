package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
/**
 * The golden fixtures the ZONOS3 tests share.
 *
 * <p>They were exported by {@code zonos3-bench/export_java_fixtures.py} from the released reference code, so a failure
 * here is a porting difference rather than a fixture that drifted.</p>
 *
 * <p>Fixtures that need the graphs read the model from {@code -Dzonos3.model=<dir>} (or {@code ZONOS3_MODEL}); without
 * it those tests skip themselves, so a checkout that has not downloaded the 1.4 GB release still passes.</p>
 */
final class Zonos3Fixtures {
    private static final String ROOT = "/zonos3/";

    private Zonos3Fixtures() {
    }

    /** The release directory, or {@code null} when the property and the environment variable are both unset. */
    static Path modelDirectory() {
        String configured = System.getProperty("zonos3.model");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("ZONOS3_MODEL");
        }
        if (configured == null || configured.isBlank()) {
            return null;
        }
        Path path = Path.of(configured);
        return Files.isDirectory(path) ? path : null;
    }

    static Zonos3ModelFiles modelFiles() throws IOException {
        Path directory = modelDirectory();
        return directory == null ? null : Zonos3ModelFiles.resolve(directory);
    }

    static Zonos3Config config(Zonos3ModelFiles files) throws IOException {
        return Zonos3Config.load(files.config());
    }

    static JsonObject json(String name) throws IOException {
        try (InputStream stream = resource(name);
             InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return new Gson().fromJson(reader, JsonObject.class);
        }
    }

    static float[] floats(String name) throws IOException {
        try (InputStream stream = resource(name)) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length % Float.BYTES != 0) {
                throw new IOException(name + " is not whole float32 values");
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            float[] values = new float[bytes.length / Float.BYTES];
            for (int index = 0; index < values.length; index++) {
                values[index] = buffer.getFloat();
            }
            return values;
        }
    }

    static float[][] floatMatrix(String name, int rows, int columns) throws IOException {
        float[] flat = floats(name);
        if (flat.length != rows * columns) {
            throw new IOException(name + " holds " + flat.length + " values, expected " + rows + " x " + columns);
        }
        float[][] matrix = new float[rows][columns];
        for (int row = 0; row < rows; row++) {
            System.arraycopy(flat, row * columns, matrix[row], 0, columns);
        }
        return matrix;
    }

    static int[] ints(JsonArray array) {
        int[] values = new int[array.size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = array.get(index).getAsInt();
        }
        return values;
    }

    static int[][] rows(JsonArray array) {
        int[][] rows = new int[array.size()][];
        for (int row = 0; row < rows.length; row++) {
            rows[row] = ints(array.get(row).getAsJsonArray());
        }
        return rows;
    }

    static float[] floats(JsonArray array) {
        float[] values = new float[array.size()];
        for (int index = 0; index < values.length; index++) {
            values[index] = array.get(index).getAsFloat();
        }
        return values;
    }

    static float[][] floatRows(JsonArray array) {
        float[][] rows = new float[array.size()][];
        for (int row = 0; row < rows.length; row++) {
            rows[row] = floats(array.get(row).getAsJsonArray());
        }
        return rows;
    }

    static InputStream resource(String name) throws IOException {
        InputStream stream = Zonos3Fixtures.class.getResourceAsStream(ROOT + name);
        if (stream == null) {
            throw new IOException("missing fixture " + ROOT + name);
        }
        return stream;
    }

    /** The largest absolute difference, paired with the index where it happens, for a readable assert message. */
    static Worst worst(float[] expected, float[] actual) {
        if (expected.length != actual.length) {
            throw new IllegalArgumentException(
                    "lengths differ: expected " + expected.length + ", got " + actual.length);
        }
        float worst = 0.0f;
        int index = -1;
        for (int position = 0; position < expected.length; position++) {
            float difference = Math.abs(expected[position] - actual[position]);
            if (difference > worst) {
                worst = difference;
                index = position;
            }
        }
        return new Worst(worst, index);
    }

    record Worst(float difference, int index) {
        @Override
        public String toString() {
            return "max |delta| = " + difference + " at " + index;
        }
    }
}
