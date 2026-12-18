package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the sampler's filter chain and its draw against the reference's own numbers.
 *
 * <p>The fixture was produced by the released sampler with only its multinomial replaced by an explicit inverse-CDF
 * draw, so it carries the probability table that every filter left behind and the index a given uniform picks from it.
 * Nothing here needs the model.</p>
 */
class Zonos3SamplerTest {
    /** The filtered probabilities are floats summed in the same order, so anything above rounding is a real bug. */
    private static final float MAX_PROBABILITY_DIFFERENCE = 1.0e-6f;

    @Test
    void reproducesTheReferenceProbabilityTablesAndDraws() throws Exception {
        JsonObject fixture = Zonos3Fixtures.json("sampler-fixture.json");
        int codebooks = fixture.get("codebooks").getAsInt();
        int vocabulary = fixture.get("vocab").getAsInt();
        int codebookSize = fixture.get("codebook_size").getAsInt();
        int pad = fixture.get("pad").getAsInt();
        int stop = fixture.get("stop").getAsInt();
        int textVocab = fixture.get("text_vocab").getAsInt();
        int width = Math.max(stop, pad) + 1;

        JsonObject sampling = fixture.getAsJsonObject("sampling");
        Zonos3Sampler.Settings settings = new Zonos3Sampler.Settings(
                sampling.get("temperature").getAsDouble(),
                sampling.get("topk").getAsInt(),
                sampling.get("top_p").getAsDouble(),
                sampling.get("min_p").getAsDouble(),
                sampling.get("repetition_window").getAsInt(),
                sampling.get("repetition_penalty").getAsDouble(),
                sampling.get("repetition_codebooks").getAsInt()
        );
        int[][] history = Zonos3Fixtures.rows(fixture.getAsJsonArray("history"));
        Zonos3Sampler sampler = new Zonos3Sampler();

        var steps = fixture.getAsJsonArray("steps");
        for (int step = 0; step < steps.size(); step++) {
            JsonObject entry = steps.get(step).getAsJsonObject();
            float[][] logits = Zonos3Fixtures.floatRows(entry.getAsJsonArray("logits"));
            assertEquals(codebooks, logits.length, "step " + step + " codebook count");
            assertEquals(vocabulary, logits[0].length, "step " + step + " vocabulary");

            float[][] probabilities = sampler.probabilities(
                    logits, settings, history, history.length, codebookSize, pad, stop);
            JsonObject draw = entry.getAsJsonObject("draw");
            float[] expected = Zonos3Fixtures.floats(draw.getAsJsonArray("probs"));
            assertEquals(codebooks * width, expected.length, "step " + step + " probability count");
            for (int book = 0; book < codebooks; book++) {
                for (int token = 0; token < width; token++) {
                    float difference = Math.abs(expected[book * width + token] - probabilities[book][token]);
                    assertTrue(difference <= MAX_PROBABILITY_DIFFERENCE,
                            "step " + step + " codebook " + book + " token " + token + " differs by " + difference);
                }
            }

            double[] uniforms = new double[codebooks];
            float[] raw = Zonos3Fixtures.floats(draw.getAsJsonArray("uniforms"));
            for (int index = 0; index < codebooks; index++) {
                uniforms[index] = raw[index];
            }
            double[] source = uniforms;
            int[] cursor = {0};
            int[] row = sampler.draw(probabilities, textVocab, () -> source[cursor[0]++]);
            assertArrayEquals(Zonos3Fixtures.ints(draw.getAsJsonArray("picks")),
                    java.util.Arrays.copyOf(row, codebooks), "step " + step + " draws");
            assertArrayEquals(Zonos3Fixtures.ints(entry.getAsJsonArray("row")), row,
                    "step " + step + " row, including the text marker");
        }
    }

    @Test
    void neverDrawsThePadOrACodeBeyondTheCodebookRange() {
        // A table that puts almost all its mass on tokens the release forbids must still not produce one.
        int codebooks = 1;
        int vocabulary = 8;
        float[][] logits = new float[codebooks][vocabulary];
        logits[0][5] = 40.0f;
        logits[0][1] = 1.0f;
        Zonos3Sampler sampler = new Zonos3Sampler();
        Zonos3Sampler.Settings settings = new Zonos3Sampler.Settings(1.0, 0, 1.0, 0.0, 0, 1.0, 0);

        float[][] probabilities = sampler.probabilities(logits, settings, new int[0][], 0, 4, 5, 6);
        assertEquals(7, probabilities[0].length, "the drawable width stops at the stop token");
        for (int token = 0; token < probabilities[0].length; token++) {
            if (token == 5) {
                assertEquals(0.0f, probabilities[0][token], "the pad token must carry no probability");
            }
        }
        int[] row = sampler.draw(probabilities, 7, () -> 0.5);
        assertEquals(1, row[0], "only the reachable token may be drawn");
        assertEquals(7, row[1], "the row carries the text marker");
    }
}
