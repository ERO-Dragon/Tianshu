package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks the language-model step against logits the same graph produced for the same rows.
 *
 * <p>The graph is deterministic, so a difference beyond thread-dependent reduction order means the port feeds it
 * something other than what the reference fed it: a wrong row order, a missing speaker row, a condition index read from
 * the wrong table, or state that is not carried between steps. The prefill catches the prompt wiring and the decode
 * steps catch the state.</p>
 */
class Zonos3LanguageModelParityTest {
    /**
     * The exports were made with two intra-op threads; a different thread count changes the summation order inside the
     * quantised matmuls, which moves the logits in the last digits.
     */
    private static final float MAX_LOGIT_DIFFERENCE = 1.0e-3f;
    private static final int THREADS = 2;

    @Test
    void reproducesTheReferenceLogitsForAPromptAndItsDecodeSteps() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check the language model");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
        Zonos3PromptBuilder builder = new Zonos3PromptBuilder(config, tokenizer);
        JsonObject fixture = Zonos3Fixtures.json("prompt-fixture.json");
        JsonObject cases = Zonos3Fixtures.json("lm-fixture.json").getAsJsonObject("steps");

        try (Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, THREADS)) {
            Zonos3LanguageModel model = new Zonos3LanguageModel(runtime, config);
            assertEquals(config.lm().codebooks(), model.codebooks(), "codebook count");
            assertTrue(model.vocabulary() > config.lm().eoaId(), "the vocabulary covers the stop token");

            check(model, config, builder, cases.getAsJsonArray("plain"),
                    fixture.getAsJsonObject("cases").getAsJsonObject("plain"), "plain");
            check(model, config, builder, cases.getAsJsonArray("speaker"),
                    fixture.getAsJsonObject("cases").getAsJsonObject("speaker"), "speaker");
        }
    }

    private static void check(
            Zonos3LanguageModel model,
            Zonos3Config config,
            Zonos3PromptBuilder builder,
            com.google.gson.JsonArray steps,
            JsonObject promptCase,
            String name
    ) throws Exception {
        int[] conditions = promptCase.get("conditionIds").isJsonNull()
                ? null : Zonos3Fixtures.ints(promptCase.getAsJsonArray("conditionIds"));
        float[] speaker = promptCase.getAsJsonObject("cond").get("speaker").isJsonNull()
                ? null : Zonos3Fixtures.floats(promptCase.getAsJsonObject("cond").getAsJsonArray("speaker"));
        boolean guided = !promptCase.get("twin").isJsonNull();

        Zonos3Prompt prompt = builder.build(promptCase.get("text").getAsString(), speaker, null, conditions,
                promptCase.get("silencePrefillFrames").getAsInt(), guided);

        try (Zonos3LanguageModel.State state = model.newState()) {
            int row = prompt.cond().height();
            for (int step = 0; step < steps.size(); step++) {
                JsonObject entry = steps.get(step).getAsJsonObject();
                int[][] expectedRows = Zonos3Fixtures.rows(entry.getAsJsonArray("rows"));
                int baseRow;
                int[][] fed;
                if (step == 0) {
                    fed = prompt.cond().rows();
                    baseRow = 0;
                } else {
                    fed = expectedRows;
                    baseRow = row;
                }
                float[][] actual = model.step(state, Zonos3LanguageModel.Batch.of(
                        config, prompt.cond(), baseRow, fed, model.speakerDimension()), null);
                row += fed.length;

                float[][] expected = Zonos3Fixtures.floatMatrix(
                        entry.get("logits").getAsString(), actual.length, actual[0].length);
                float worst = 0.0f;
                int worstBook = -1;
                int worstToken = -1;
                for (int book = 0; book < expected.length; book++) {
                    for (int token = 0; token < expected[book].length; token++) {
                        float difference = Math.abs(expected[book][token] - actual[book][token]);
                        if (difference > worst) {
                            worst = difference;
                            worstBook = book;
                            worstToken = token;
                        }
                    }
                }
                if (worst > MAX_LOGIT_DIFFERENCE) {
                    throw new AssertionError(name + " step " + step + " (" + entry.get("kind").getAsString()
                            + ") differs by " + worst + " at codebook " + worstBook + " token " + worstToken
                            + ": expected " + expected[worstBook][worstToken]
                            + ", got " + actual[worstBook][worstToken]);
                }
            }
        }
    }
}
