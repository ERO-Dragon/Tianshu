package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks the voice-cloning front end against the reference's intermediate results.
 *
 * <p>The fixture carries the clip, its resampled form, its mel features and the embedding, so a failure points at the
 * resampler, the filterbank or the graph instead of "the voice sounds different". All three are checked in one pass so
 * a run reports every stage that drifted, and the tolerances are stated as what the port's own arithmetic leaves on the
 * table rather than as a guess.</p>
 */
class Zonos3SpeakerEncoderTest {
    /** Float32 rounding between two orders of accumulation: measured 1.8e-7 on the fixture clip. */
    private static final float RESAMPLE_TOLERANCE = 1.0e-6f;
    /** The features are the resampled clip times the checkpoint's scale, so they inherit that difference: measured 2.2e-4. */
    private static final float FEATURE_TOLERANCE = 1.0e-3f;
    /** The graph's own float32 accumulation on features that already agree: measured 9.9e-6. */
    private static final float EMBEDDING_TOLERANCE = 1.0e-4f;

    @Test
    void reproducesTheReferenceClipPath() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check the speaker encoder");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        Zonos3Config config = Zonos3Fixtures.config(files);
        JsonObject fixture = Zonos3Fixtures.json("speaker-fixture.json");
        int sourceRate = fixture.get("sourceRate").getAsInt();

        float[] clip = Zonos3Fixtures.floats("speaker-wave-24k.f32");
        float[] expectedResampled = Zonos3Fixtures.floats("speaker-resampled-16k.f32");
        float[] actualResampled = Zonos3Resampler.resample(clip, sourceRate, config.speaker().sampleRate());
        assertEquals(expectedResampled.length, actualResampled.length, "resampled length");
        Zonos3Fixtures.Worst resampled = Zonos3Fixtures.worst(expectedResampled, actualResampled);

        float[] scaled = new float[actualResampled.length];
        for (int index = 0; index < scaled.length; index++) {
            scaled[index] = (float) (actualResampled[index] * config.speaker().waveformScale());
        }
        float[][] features = Zonos3Fbank.mel(scaled, config.speaker().sampleRate(), config.speaker().melBins(),
                config.speaker().frameLengthMs(), config.speaker().frameShiftMs());
        int expectedFrames = fixture.get("frames").getAsInt();
        assertEquals(expectedFrames, features.length, "mel frame count");
        float[][] expectedFeatures = Zonos3Fixtures.floatMatrix(
                "speaker-feats.f32", expectedFrames, config.speaker().melBins());
        Zonos3Fixtures.Worst worstFeature = worstFrame(expectedFeatures, features);

        Zonos3Fixtures.Worst embedding;
        try (Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, 2)) {
            Zonos3SpeakerEncoder encoder = new Zonos3SpeakerEncoder(runtime, config);
            float[] actual = encoder.embed(clip, sourceRate);
            float[] expected = Zonos3Fixtures.floats("speaker-embedding.f32");
            assertEquals(expected.length, actual.length, "embedding length");
            embedding = Zonos3Fixtures.worst(expected, actual);
        }

        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertTrue(resampled.difference() <= RESAMPLE_TOLERANCE,
                        "the resampler differs from the reference: " + resampled),
                () -> assertTrue(worstFeature.difference() <= FEATURE_TOLERANCE,
                        "the mel features differ from the reference: " + worstFeature),
                () -> assertTrue(embedding.difference() <= EMBEDDING_TOLERANCE,
                        "the embedding differs from the reference: " + embedding)
        );
    }

    /** The frame whose features drifted most, so the failure names a place in the clip. */
    private static Zonos3Fixtures.Worst worstFrame(float[][] expected, float[][] actual) {
        Zonos3Fixtures.Worst worst = new Zonos3Fixtures.Worst(0.0f, -1);
        for (int frame = 0; frame < expected.length; frame++) {
            Zonos3Fixtures.Worst difference = Zonos3Fixtures.worst(expected[frame], actual[frame]);
            if (difference.difference() > worst.difference()) {
                worst = new Zonos3Fixtures.Worst(difference.difference(), frame);
            }
        }
        return worst;
    }
}
