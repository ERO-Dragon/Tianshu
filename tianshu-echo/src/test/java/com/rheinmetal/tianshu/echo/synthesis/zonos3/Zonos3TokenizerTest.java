package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Compares the Java tokenizer against ids the reference implementation produced for the same texts.
 *
 * <p>The fixture is generated from the model's own tokenizer, so a mismatch here means our BPE, byte alphabet, split
 * pattern or BOS/EOS template differs from what produced the release's training data - and the language model would
 * receive different ids than it was trained and validated with.</p>
 *
 * <p>Needs the release on disk: {@code -Dzonos3.model=<dir>} or {@code ZONOS3_MODEL}. The tokenizer file itself is read
 * from {@code <dir>/assets/tokenizer.json}.</p>
 */
class Zonos3TokenizerTest {

    @Test
    void encodesTheFixtureTextsLikeTheReferenceTokenizer() throws Exception {
        Path modelDir = modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to run the tokenizer check");

        Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(modelDir.resolve("assets").resolve("tokenizer.json"));
        List<Case> cases = readFixture();
        assumeTrue(!cases.isEmpty(), "fixture has no cases");

        List<String> failures = new ArrayList<>();
        for (Case testCase : cases) {
            int[] actual = tokenizer.encode(testCase.text);
            if (!java.util.Arrays.equals(actual, testCase.ids)) {
                failures.add(testCase.text + ": expected " + java.util.Arrays.toString(testCase.ids)
                        + " but was " + java.util.Arrays.toString(actual));
            }
        }
        assertArrayEquals(new String[0], failures.toArray(new String[0]), String.join("\n", failures));
    }

    private record Case(String text, int[] ids) {
    }

    private static List<Case> readFixture() throws Exception {
        try (InputStream stream = Zonos3TokenizerTest.class.getResourceAsStream("/zonos3/tokenizer-fixture.json")) {
            if (stream == null) {
                throw new IllegalStateException("missing fixture /zonos3/tokenizer-fixture.json");
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                JsonArray cases = root.getAsJsonArray("cases");
                List<Case> result = new ArrayList<>();
                for (var element : cases) {
                    JsonObject entry = element.getAsJsonObject();
                    JsonArray ids = entry.getAsJsonArray("ids");
                    result.add(new Case(entry.get("text").getAsString(),
                            IntStream.range(0, ids.size()).map(index -> ids.get(index).getAsInt()).toArray()));
                }
                return result;
            }
        }
    }

    private static Path modelDirectory() {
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
}
