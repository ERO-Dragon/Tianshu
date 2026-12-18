package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks the voice-control tables against the reference's own arithmetic.
 *
 * <p>Two things are compared: the doses a set of slider values produces (which direction each value moves and by how
 * much), and what those doses turn into — a speaker vector of the same length as the reference clip's, and a
 * hidden-state delta that is full strength at first, ramps down and then holds. The exempt directions are the
 * interesting case: tempo and projection must act from the first frame instead of being held back.</p>
 */
class Zonos3SteeringTest {
    private static final float TOLERANCE = 1.0e-6f;

    @Test
    void reproducesTheReferenceDosesAndVectors() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check voice control");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assumeTrue(Files.isRegularFile(files.steering("controls.json"))
                        && Files.isRegularFile(files.steering("directions.npz")),
                "this model ships no steering tables");

        Zonos3Config config = Zonos3Fixtures.config(files);
        JsonObject fixture = Zonos3Fixtures.json("steering-fixture.json");
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        Map<String, Float> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : fixture.getAsJsonObject("values").entrySet()) {
            values.put(entry.getKey(), entry.getValue().getAsFloat());
        }

        Map<String, Double> expectedDoses = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : fixture.getAsJsonObject("doses").entrySet()) {
            expectedDoses.put(entry.getKey(), entry.getValue().getAsDouble());
        }
        // The slider values travel as float32, so a dose can only agree to that precision.
        Map<String, Double> actualDoses = steering.doses(values);
        assertEquals(expectedDoses.keySet(), actualDoses.keySet(), "the directions a set of slider values maps to");
        for (String direction : expectedDoses.keySet()) {
            assertEquals(expectedDoses.get(direction), actualDoses.get(direction), 1.0e-6,
                    "dose of '" + direction + "'");
        }

        float[] base = Zonos3Fixtures.floats("steering-speaker-base.f32");
        Zonos3Steering.Result result = steering.apply(base, values);

        assertNotNull(result.speakerVector(), "the speaker controls moved the voice");
        Zonos3Fixtures.Worst speaker = Zonos3Fixtures.worst(
                Zonos3Fixtures.floats("steering-speaker.f32"), result.speakerVector());
        assertTrue(speaker.difference() <= TOLERANCE, "the moved speaker vector differs: " + speaker);

        assertNotNull(result.delivery(), "the delivery controls produced a delta");
        assertEquals(fixture.get("onset").getAsInt(), result.delivery().onset(), "onset frame");
        assertEquals(fixture.get("ramp").getAsInt(), result.delivery().ramp(), "ramp frames");
        assertEquals(fixture.get("hold").getAsDouble(),
                result.delivery().hold(), 1.0e-9, "hold fraction");

        Zonos3Fixtures.Worst constant = Zonos3Fixtures.worst(
                Zonos3Fixtures.floats("steering-constant.f32"), result.delivery().constant());
        assertTrue(constant.difference() <= TOLERANCE, "the always-on delta differs: " + constant);
        Zonos3Fixtures.Worst released = Zonos3Fixtures.worst(
                Zonos3Fixtures.floats("steering-released.f32"), result.delivery().released());
        assertTrue(released.difference() <= TOLERANCE, "the released delta differs: " + released);

        var frames = fixture.getAsJsonArray("frames");
        float[][] expected = Zonos3Fixtures.floatMatrix("steering-delta.f32", frames.size(),
                result.delivery().constant().length);
        for (int index = 0; index < frames.size(); index++) {
            int frame = frames.get(index).getAsInt();
            Zonos3Fixtures.Worst delta = Zonos3Fixtures.worst(expected[index], result.delivery().at(frame));
            assertTrue(delta.difference() <= TOLERANCE, "the delta at frame " + frame + " differs: " + delta);
        }
    }

    @Test
    void anIdentityControlWithoutAClipIsReportedRatherThanThrown() throws Exception {
        // A control-only request may carry identity axes it has nothing to apply them to; speaking is still correct,
        // and the caller needs to know which of them did nothing.
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check voice control");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assumeTrue(Files.isRegularFile(files.steering("controls.json")), "this model ships no steering tables");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        Zonos3Steering.Result result = steering.apply(null, Map.of("gender", 1.0f));
        assertNull(result.speakerVector(), "nothing moved the speaker");
        assertEquals(List.of("identity.gender"), result.ignored(), "the direction that had nowhere to go is named");
    }

    @Test
    void permitsExplorationBeyondSafeMarkersAndRejectsValuesOutsideTheModelRange() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check voice control");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assumeTrue(Files.isRegularFile(files.steering("controls.json")), "this model ships no steering tables");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        assertEquals(Map.of("identity.gender", 2.5), steering.doses(Map.of("gender", 2.5f)));
        var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> steering.doses(Map.of("gender", 99.0f)));
        assertTrue(failure.getMessage().contains("must be in"), failure.getMessage());

        var unknown = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> steering.doses(Map.of("brightness", 1.0f)));
        assertTrue(unknown.getMessage().contains("unknown voice control"), unknown.getMessage());
    }

    @Test
    void anAudioTextVoiceAcceptsEveryControlIncludingSpeakerChanges() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check voice control");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assumeTrue(Files.isRegularFile(files.steering("controls.json")), "this model ships no steering tables");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        // Two axes that move the speaker (gender, pitch) and two that only move the delivery or the mood.
        Map<String, Float> requested = new LinkedHashMap<>();
        requested.put("gender", 1.0f);
        requested.put("pitch", -0.5f);
        requested.put("pace", 1.0f);
        requested.put("angry", 1.0f);

        Map<String, Float> kept = steering.controls().effective(ZonosVoiceMode.AUDIO_TEXT, requested);
        assertEquals(requested, kept, "both control modes keep every axis the panel exposes");
        assertEquals(23, steering.controls().axes().size());

        float[] base = Zonos3Fixtures.floats("steering-speaker-base.f32");
        Zonos3Steering.Result result = steering.apply(base, kept);
        assertNotNull(result.speakerVector());
        assertFalse(java.util.Arrays.equals(base, result.speakerVector()),
                "the identity axes move the reference speaker");
        assertNotNull(result.delivery(), "the requested delivery and mood affect the hidden state");
    }

    @Test
    void aRequestWithoutControlsChangesNothing() throws Exception {
        Path modelDir = Zonos3Fixtures.modelDirectory();
        assumeTrue(modelDir != null, "set -Dzonos3.model to the release directory to check voice control");
        Zonos3ModelFiles files = Zonos3ModelFiles.resolve(modelDir);
        assumeTrue(Files.isRegularFile(files.steering("controls.json")), "this model ships no steering tables");
        Zonos3Config config = Zonos3Fixtures.config(files);
        Zonos3Steering steering = Zonos3Steering.load(config,
                files.steering("controls.json"), files.steering("directions.npz"),
                config.samplingRate() / (double) config.codec().hop());

        float[] base = Zonos3Fixtures.floats("steering-speaker-base.f32");
        float[] original = base.clone();
        Zonos3Steering.Result result = steering.apply(base, Map.of());
        assertNotNull(result.speakerVector(), "the base speaker survives when no control touched the voice");
        assertArrayEquals(original, result.speakerVector(), "the embedding is unchanged when no control is selected");
        assertNull(result.delivery(), "no control touched the delivery");
        assertArrayEquals(original, base, "the caller's embedding is left alone");
    }
}
