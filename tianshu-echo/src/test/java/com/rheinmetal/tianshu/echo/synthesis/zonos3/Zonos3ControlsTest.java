package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Zonos3ControlsTest {
    @TempDir
    Path directory;
    private Path controlsPath;

    @BeforeEach
    void copyModelMetadata() throws IOException {
        controlsPath = directory.resolve("controls.json");
        try (var stream = Zonos3Fixtures.resource("controls-fixture.json")) {
            Files.copy(stream, controlsPath);
        }
    }

    @Test
    void exposesEveryAxisAndPresetAndClassifiesAxesByWhatTheySteer() throws IOException {
        Zonos3Controls controls = Zonos3Controls.loadForPanel(controlsPath);
        assertEquals(23, controls.axes().size());
        long identity = controls.axes().stream().filter(Zonos3Controls.Axis::affectsIdentity).count();
        assertEquals(10, identity, "who and texture steer the speaker vector");
        assertEquals(13, controls.axes().size() - identity, "delivery and mood steer the hidden state");
        for (var preset : controls.presets()) {
            assertFalse(preset.voice().isBlank() && preset.referenceSample().isBlank(),
                    preset.id() + " must name its voice source");
            assertEquals(preset.values(), controls.effective(ZonosVoiceMode.TEXT_ONLY, preset.values()));
        }
        assertNull(controls.presetForVoice("unknown"));
    }

    @Test
    void aPresetUsesExactlyOneIdentitySource() {
        var voice = new Zonos3Controls.Preset("voice_preset", "Meilin", "", Map.of("age", -1f));
        assertEquals("Meilin", voice.voice());
        assertEquals("", voice.referenceSample());

        var audio = new Zonos3Controls.Preset("audio_preset", "", "voice-en-01.wav", Map.of());
        assertEquals("", audio.voice());
        assertEquals("voice-en-01.wav", audio.referenceSample());

        assertThrows(IllegalArgumentException.class,
                () -> new Zonos3Controls.Preset("empty", "", "", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Zonos3Controls.Preset("both", "Meilin", "voice-en-01.wav", Map.of()));
    }

    @Test
    void mapsBothSidesIndependentlyAndKeepsSafeMarkersAdvisory() throws IOException {
        Zonos3Controls controls = Zonos3Controls.load(controlsPath);
        var projection = controls.axis("projection");
        assertEquals(-50f, projection.safeMinimumNormalized());
        assertEquals(50f, projection.safeMaximumNormalized());
        assertEquals(-1.5f, projection.fromNormalized(-50));
        assertEquals(2f, projection.fromNormalized(50));
        var hesitant = controls.axis("hesitant");
        assertEquals(-100f, hesitant.safeMinimumNormalized());
        assertEquals(40f, hesitant.safeMaximumNormalized());
        assertFalse(hesitant.inSafeRange(10));
        assertEquals(10f, hesitant.fromNormalized(50));
        for (var axis : controls.axes()) {
            assertEquals(axis.minimum(), axis.fromNormalized(axis.bipolar() ? -100 : 0));
            assertEquals(axis.maximum(), axis.fromNormalized(100));
            assertEquals(0f, axis.normalized(0));
            assertEquals(axis.safeMaximum(), axis.fromNormalized(axis.safeMaximumNormalized()), 1e-5f);
        }
        assertThrows(IllegalArgumentException.class, () -> controls.axis("calm").fromNormalized(-1));
        assertThrows(IllegalArgumentException.class, () -> projection.fromNormalized(Float.NaN));
    }

    @Test
    void inactiveValuesSurviveATemporarilyIgnoredSetAndActiveValuesMustBeValid() throws IOException {
        Zonos3Controls controls = Zonos3Controls.load(controlsPath);
        var draft = Map.of("gender", 2.5f, "pace", 1f, "hesitant", 10f);
        assertEquals(draft, controls.effective(ZonosVoiceMode.AUDIO_TEXT, draft));
        assertTrue(controls.effective(ZonosVoiceMode.AUDIO_ONLY, draft).isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> controls.effective(ZonosVoiceMode.AUDIO_ONLY, Map.of("unknown", 1f)));
        assertEquals(draft, controls.effective(ZonosVoiceMode.TEXT_ONLY, draft));
        assertThrows(IllegalArgumentException.class,
                () -> controls.effective(ZonosVoiceMode.TEXT_ONLY, Map.of("unknown", 1f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.effective(ZonosVoiceMode.TEXT_ONLY, Map.of("gender", 4f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.effective(ZonosVoiceMode.AUDIO_TEXT, Map.of("pace", Float.NaN)));
    }

    @Test
    void requestOverridesUsePanelPercentagesAndStayWithinDeliveryAndMoodAxes() throws IOException {
        Zonos3Controls controls = Zonos3Controls.load(controlsPath);
        long availableAxes = controls.axes().stream()
                .filter(axis -> axis.group().equals("delivery") || axis.group().equals("mood"))
                .count();

        assertEquals(13, availableAxes);
        assertEquals(Map.of(), controls.resolveRequestOverrides(Map.of()));
        assertEquals(Map.of("pace", 1.5f, "happy", 0f),
                controls.resolveRequestOverrides(Map.of("pace", 50f, "happy", 0f)));
        assertEquals(Map.of("pace", -1.5f),
                controls.resolveRequestOverrides(Map.of("pace", -50f)));

        assertThrows(IllegalArgumentException.class,
                () -> controls.resolveRequestOverrides(Map.of("gender", 50f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.resolveRequestOverrides(Map.of("deep", 50f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.resolveRequestOverrides(Map.of("unknown", 50f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.resolveRequestOverrides(Map.of("pace", 101f)));
        assertThrows(IllegalArgumentException.class,
                () -> controls.resolveRequestOverrides(Map.of("happy", -1f)));
    }

    @Test
    void compatibleValuesDropUnknownAndOutOfRangeSavedControls() throws IOException {
        Zonos3Controls controls = Zonos3Controls.loadForPanel(controlsPath);
        var saved = Map.of("gender", 2.5f, "pace", 1f, "removed_axis", 1f, "pitch", 100f);

        assertEquals(Map.of("gender", 2.5f, "pace", 1f), controls.compatibleValues(saved));
        assertEquals(Map.of("gender", 2.5f, "pace", 1f),
                controls.effectiveForRequest(ZonosVoiceMode.TEXT_ONLY, saved));
    }

    @Test
    void rejectsDuplicateIdsAndMissingDirectionsOnLoad() throws IOException {
        JsonObject model = Zonos3Fixtures.json("controls-fixture.json");
        JsonArray axes = model.getAsJsonArray("controls");
        axes.add(axes.get(0));
        Files.writeString(controlsPath, model.toString(), StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Zonos3Controls.load(controlsPath));
        axes.remove(axes.size() - 1);
        model.getAsJsonObject("sources").remove("identity.gender");
        Files.writeString(controlsPath, model.toString(), StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Zonos3Controls.load(controlsPath));
    }
}
