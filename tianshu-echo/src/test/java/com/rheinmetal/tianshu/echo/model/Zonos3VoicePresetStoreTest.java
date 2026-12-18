package com.rheinmetal.tianshu.echo.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Zonos3VoicePresetStoreTest {
    @TempDir
    Path directory;

    @Test
    void savedPresetsRoundTripAndKeepTheirSnapshot() throws IOException {
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);
        store.add("My voice", "teen_girl", "Meilin", "", Map.of("age", -1.5f, "calm", 2f, "pitch", 0f));

        Zonos3VoicePresetStore storeAgain = new Zonos3VoicePresetStore(directory);
        List<Zonos3VoicePresetStore.Preset> loaded = storeAgain.load();

        assertEquals(1, loaded.size());
        assertEquals("My voice", loaded.getFirst().name());
        assertEquals("teen_girl", loaded.getFirst().basePreset());
        assertEquals("Meilin", loaded.getFirst().voiceId());
        assertEquals("", loaded.getFirst().referenceSample());
        assertEquals(Map.of("age", -1.5f, "calm", 2f), loaded.getFirst().controls());
    }

    @Test
    void anAudioPresetDropsTheBuiltInVoiceItWasStartedFrom() throws IOException {
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);
        store.add("My clip", "teen_girl", "Meilin", "voice-zh-03.wav", Map.of("bright", 1f));

        Zonos3VoicePresetStore.Preset loaded = store.load().getFirst();

        assertEquals("", loaded.basePreset());
        assertEquals("", loaded.voiceId());
        assertEquals("voice-zh-03.wav", loaded.referenceSample());
    }

    @Test
    void namesMustBePresentShortAndUniqueIgnoringCase() throws IOException {
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);
        store.add("Warm", "warm_support", "Meilin", "", Map.of());

        assertThrows(IllegalArgumentException.class, () -> store.add("", "teen_girl", "Meilin", "", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> store.add("x".repeat(Zonos3VoicePresetStore.MAX_NAME_LENGTH + 1), "teen_girl", "Meilin", "", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> store.add("warm", "teen_girl", "Meilin", "", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> store.add("Nameless", "", "", "", Map.of()));
    }

    @Test
    void deletingKeepsTheOtherPresets() throws IOException {
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);
        List<Zonos3VoicePresetStore.Preset> added = store.add("One", "warm_support", "Meilin", "", Map.of());
        store.add("Two", "teen_girl", "Meilin", "", Map.of());
        String first = added.getFirst().id();

        List<Zonos3VoicePresetStore.Preset> remaining = store.delete(first);

        assertEquals(List.of("Two"), remaining.stream().map(Zonos3VoicePresetStore.Preset::name).toList());
        assertEquals(List.of("Two"), store.load().stream().map(Zonos3VoicePresetStore.Preset::name).toList());
    }

    @Test
    void aMalformedEntryIsSkippedWithoutHidingTheOthers() throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("zonos3-presets.json"), """
                {
                  "version": 1,
                  "presets": [
                    {"id": "good", "name": "Good", "basePreset": "teen_girl", "voiceId": "Meilin", "controls": {}},
                    {"id": "no-voice", "name": "No voice", "basePreset": "", "voiceId": "", "referenceSample": ""},
                    {"id": "too-long", "name": "%s", "voiceId": "Meilin"}
                  ]
                }
                """.formatted("x".repeat(Zonos3VoicePresetStore.MAX_NAME_LENGTH + 1)));

        List<Zonos3VoicePresetStore.Preset> loaded = new Zonos3VoicePresetStore(directory).load();

        assertEquals(List.of("Good"), loaded.stream().map(Zonos3VoicePresetStore.Preset::name).toList());
    }

    @Test
    void anUnreadableJsonFileIsReportedInsteadOfSilentlyBecomingEmpty() throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("zonos3-presets.json"), "{not json");

        assertThrows(IOException.class, () -> new Zonos3VoicePresetStore(directory).load());
    }

    @Test
    void anUnsupportedVersionCannotBeRewrittenByAddingAPreset() throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve("zonos3-presets.json");
        String contents = """
                {"version": 2, "presets": [], "futureField": "keep me"}
                """;
        Files.writeString(file, contents);
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);

        assertThrows(IOException.class, store::load);
        assertThrows(IOException.class, () -> store.add("My voice", "", "Meilin", "", Map.of()));
        assertEquals(contents, Files.readString(file));
    }

    @Test
    void aMissingVersionCannotBeMistakenForTheCurrentFormat() throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve("zonos3-presets.json");
        String contents = "{\"presets\": [], \"futureField\": \"keep me\"}";
        Files.writeString(file, contents);
        Zonos3VoicePresetStore store = new Zonos3VoicePresetStore(directory);

        assertThrows(IOException.class, store::load);
        assertThrows(IOException.class, () -> store.add("My voice", "", "Meilin", "", Map.of()));
        assertEquals(contents, Files.readString(file));
    }

    @Test
    void aFractionalVersionIsRejected() throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("zonos3-presets.json"),
                "{\"version\": 1.5, \"presets\": []}");

        assertThrows(IOException.class, () -> new Zonos3VoicePresetStore(directory).load());
    }

    @Test
    void aMissingPresetListIsTreatedAsCorruptInsteadOfAnEmptyStore() throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("zonos3-presets.json"), "{\"version\": 1}");

        assertThrows(IOException.class, () -> new Zonos3VoicePresetStore(directory).load());
    }

    @Test
    void anAbsentFileIsAnEmptyList() throws IOException {
        assertTrue(new Zonos3VoicePresetStore(directory.resolve("missing")).load().isEmpty());
    }
}
