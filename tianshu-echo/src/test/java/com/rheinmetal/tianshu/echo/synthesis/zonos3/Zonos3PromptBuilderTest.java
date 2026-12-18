package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks the row layout against the reference's own prompt.
 *
 * <p>The fixture covers the three shapes a request can take: text alone, a speaker row with condition buckets, and a
 * reference prefix with a speaker-CFG twin. Row order, the sheared audio columns and the two row indices (where the
 * speaker sits, where the buckets sit) are all compared exactly, because a prompt that is off by one row still
 * generates speech — just not the speech that was asked for.</p>
 */
class Zonos3PromptBuilderTest {
    @Test
    void builtInSpeakerPrecedesTheIntactReferencePrefixAndConditions() throws Exception {
        Zonos3ModelFiles files = Zonos3Fixtures.modelFiles();
        assumeTrue(files != null, "set -Dzonos3.model to check the built-in voice prompt");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3PromptBuilder builder = new Zonos3PromptBuilder(config, Zonos3Tokenizer.load(files.tokenizer()));
        Zonos3Voices voices = Zonos3Voices.load(files.voices(Zonos3ModelFiles.VOICES_INDEX),
                files.voices(Zonos3ModelFiles.VOICES_TENSORS));
        var voice = voices.find("Savannah");
        assertNotNull(voice);
        int[] conditions = new int[config.lm().conditionNames().size()];
        var codesOnly = builder.build("Hello there.", null, voice.codes(), conditions, 0, false).cond();
        var both = builder.build("Hello there.", voice.embedding(), voice.codes(), conditions, 0, false).cond();
        assertEquals(codesOnly.height() + 1, both.height());
        assertEquals(codesOnly.conditionStart() + 1, both.conditionStart());
        assertArrayEquals(codesOnly.rows(), java.util.Arrays.copyOfRange(both.rows(), 1, both.height()));

        var batch = Zonos3LanguageModel.Batch.of(config, both, 0, both.rows(), config.lm().speakerDimension());
        int[] expectedFlags = new int[both.height()];
        expectedFlags[0] = 1;
        assertArrayEquals(expectedFlags, batch.speakerFlags());
        assertArrayEquals(voice.embedding(), batch.speakerVectors()[0]);
        assertEquals(config.lm().conditionIndex(0, 0), batch.conditionIndex()[both.conditionStart()]);
    }

    @Test
    void reproducesTheReferencePromptForEveryRequestShape() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check the prompt layout");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Tokenizer tokenizer = Zonos3Tokenizer.load(files.tokenizer());
        Zonos3PromptBuilder builder = new Zonos3PromptBuilder(config, tokenizer);

        JsonObject fixture = Zonos3Fixtures.json("prompt-fixture.json");
        assertEquals(config.lm().codebooks(), fixture.get("n_codebooks").getAsInt(), "codebook count");
        assertEquals(config.lm().audioPadId(), fixture.get("audio_pad_id").getAsInt(), "audio pad id");
        assertEquals(config.lm().textVocab(), fixture.get("text_vocab").getAsInt(), "text vocabulary marker");

        for (Map.Entry<String, JsonElement> entry : fixture.getAsJsonObject("cases").entrySet()) {
            JsonObject expected = entry.getValue().getAsJsonObject();
            String name = entry.getKey();

            int[] conditions = expected.get("conditionIds").isJsonNull()
                    ? null : Zonos3Fixtures.ints(expected.getAsJsonArray("conditionIds"));
            float[] speaker = speaker(expected);
            int[][] reference = expected.get("referenceCodes").isJsonNull()
                    ? null : Zonos3Fixtures.rows(expected.getAsJsonArray("referenceCodes"));
            boolean speakerCfg = !expected.get("twin").isJsonNull();

            Zonos3Prompt prompt = builder.build(expected.get("text").getAsString(), speaker, reference, conditions,
                    expected.get("silencePrefillFrames").getAsInt(), speakerCfg);

            assertBranch(name, expected.getAsJsonObject("cond"), prompt.cond());
            assertArrayEquals(Zonos3Fixtures.rows(expected.getAsJsonArray("silence")), prompt.silence(),
                    name + ": silence prefill rows");

            if (expected.get("twin").isJsonNull()) {
                assertNull(prompt.twin(), name + ": no twin without speaker guidance");
            } else {
                assertNotNull(prompt.twin(), name + ": the twin branch");
                assertBranch(name + " twin", expected.getAsJsonObject("twin"), prompt.twin());
                assertTrue(prompt.twin().height() < prompt.cond().height(),
                        name + ": the twin starts at the speaker row");
            }
        }
    }

    @Test
    void rejectsReferencesAndSpeakerVectorsAtTheSameTime() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check prompt validation");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3PromptBuilder builder = new Zonos3PromptBuilder(config, Zonos3Tokenizer.load(files.tokenizer()));

        int[][] reference = new int[4][config.lm().codebooks()];
        float[] speaker = new float[config.lm().speakerDimension()];
        var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> builder.build("Hello there.", speaker, reference, null, 3, true));
        assertTrue(failure.getMessage().contains("not both"), failure.getMessage());
    }

    @Test
    void rejectsConditionBucketsOutsideTheirTable() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check prompt validation");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3PromptBuilder builder = new Zonos3PromptBuilder(config, Zonos3Tokenizer.load(files.tokenizer()));

        int count = config.lm().conditionNames().size();
        int[] tooMany = new int[count];
        java.util.Arrays.fill(tooMany, config.lm().unknownBucket(0) + 1);
        var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> builder.build("Hello there.", null, null, tooMany, 3, false));
        assertTrue(failure.getMessage().contains("must be in"), failure.getMessage());
        assertEquals(count, config.lm().conditionBucketCounts().length, "one bucket count per condition name");
    }

    private static void assertBranch(String name, JsonObject expected, Zonos3Prompt.Branch actual) {
        assertArrayEquals(Zonos3Fixtures.rows(expected.getAsJsonArray("rows")), actual.rows(), name + ": rows");
        assertEquals(expected.get("conditionStart").getAsInt(), actual.conditionStart(),
                name + ": condition start row");
        assertArrayEquals(expected.get("conditionIds").isJsonNull()
                        ? null : Zonos3Fixtures.ints(expected.getAsJsonArray("conditionIds")),
                actual.conditionIds(), name + ": condition buckets");
        JsonElement speaker = expected.get("speaker");
        if (speaker == null || speaker.isJsonNull()) {
            assertNull(actual.speakerVector(), name + ": no speaker vector");
        } else {
            assertArrayEquals(Zonos3Fixtures.floats(speaker.getAsJsonArray()), actual.speakerVector(),
                    name + ": speaker vector");
        }
    }

    /** The speaker vector the fixture fed in; it is only stored on the condition branch. */
    private static float[] speaker(JsonObject entry) {
        JsonElement vector = entry.getAsJsonObject("cond").get("speaker");
        return vector == null || vector.isJsonNull() ? null : Zonos3Fixtures.floats(vector.getAsJsonArray());
    }

}
