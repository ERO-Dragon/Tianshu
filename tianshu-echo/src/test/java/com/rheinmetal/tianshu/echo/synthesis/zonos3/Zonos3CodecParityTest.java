package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks the Java codec path against a waveform the Python reference produced from the same codes.
 *
 * <p>The fixture is {@code codes.json} plus {@code reference.f32} (mono float32 at 44.1 kHz). The vocoder is fp32 and
 * deterministic, so decoding the same codes must reproduce that waveform; any difference is a porting bug, not
 * numerical noise.</p>
 */
class Zonos3CodecParityTest {
    private static final float MAX_ABSOLUTE_DIFFERENCE = 1.0e-6f;

    @Test
    void decodesPublishedCodesToThePublishedWaveform() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to run the parity check");

        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        if (Boolean.getBoolean("zonos3.verifyDigests")) {
            files.verifyDigests();
        }
        Zonos3Config config = Zonos3Fixtures.config(files);

        JsonObject codesJson = Zonos3Fixtures.json("codes.json");
        int[][] codes = Zonos3Fixtures.rows(codesJson.getAsJsonArray("codes"));
        float[] expected = Zonos3Fixtures.floats("reference.f32");

        try (Zonos3ModelRuntime runtime = Zonos3ModelRuntime.open(files, 4)) {
            float[] actual = new Zonos3Codec(runtime, config).decode(codes);
            assertEquals(expected.length, actual.length, "sample count differs from the reference");
            Zonos3Fixtures.Worst worst = Zonos3Fixtures.worst(expected, actual);
            assertTrue(worst.difference() <= MAX_ABSOLUTE_DIFFERENCE,
                    "the waveform differs from the reference: " + worst);
        }
    }
}
