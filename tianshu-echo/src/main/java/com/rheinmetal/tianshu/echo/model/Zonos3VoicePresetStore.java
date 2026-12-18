package com.rheinmetal.tianshu.echo.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.model.ModelDownloadFileMover;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The player's own ZONOS3 presets: immutable snapshots of a customised voice.
 *
 * <p>A user preset is stored beside the voice library rather than inside the model directory, because it belongs
 * to the player's configuration, not to a downloaded model. One malformed entry never hides the others: the loader
 * keeps every valid preset and drops the rest.</p>
 */
public final class Zonos3VoicePresetStore {
    public static final int MAX_NAME_LENGTH = 24;
    private static final int FILE_VERSION = 1;
    private static final String FILE_NAME = "zonos3-presets.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** One saved voice, self-contained so a later preset-table change cannot rewrite it. */
    public record Preset(
            String id,
            String name,
            String basePreset,
            String voiceId,
            String referenceSample,
            Map<String, Float> controls
    ) {
        public Preset {
            id = clean(id);
            name = clean(name);
            basePreset = clean(basePreset);
            voiceId = clean(voiceId);
            referenceSample = clean(referenceSample);
            if (!referenceSample.isEmpty()) {
                // A clip is the identity; keeping a base voice beside it would make the snapshot ambiguous.
                basePreset = "";
                voiceId = "";
            }
            Map<String, Float> normalized = new LinkedHashMap<>();
            if (controls != null) {
                controls.forEach((key, value) -> {
                    if (key != null && !key.isBlank() && value != null && Float.isFinite(value) && value != 0f) {
                        normalized.put(key.trim(), value);
                    }
                });
            }
            controls = Collections.unmodifiableMap(normalized);
        }
    }

    private static final class StoredPreset {
        String id;
        String name;
        String basePreset;
        String voiceId;
        String referenceSample;
        Map<String, Float> controls;
    }

    private static final class StoredFile {
        int version;
        List<StoredPreset> presets;
    }

    private final Path file;

    public Zonos3VoicePresetStore(Path directory) {
        this.file = Objects.requireNonNull(directory, "directory").resolve(FILE_NAME);
    }

    /** @return every readable preset; an absent file is an empty list */
    public synchronized List<Preset> load() throws IOException {
        if (!Files.exists(file)) {
            return List.of();
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException malformed) {
            throw new IOException("invalid ZONOS3 preset file: " + file, malformed);
        }
        int version = readVersion(root);
        if (version != FILE_VERSION) {
            throw new IOException("unsupported ZONOS3 preset file version " + version + ": " + file);
        }
        StoredFile stored;
        try {
            stored = GSON.fromJson(root, StoredFile.class);
        } catch (RuntimeException malformed) {
            throw new IOException("invalid ZONOS3 preset file: " + file, malformed);
        }
        if (stored == null || stored.presets == null) {
            throw new IOException("incomplete ZONOS3 preset file: " + file);
        }
        List<Preset> presets = new ArrayList<>();
        for (StoredPreset entry : stored.presets) {
            Preset preset = valid(entry);
            if (preset == null) {
                continue;
            }
            if (presets.stream().anyMatch(existing -> existing.id().equalsIgnoreCase(preset.id())
                    || existing.name().equalsIgnoreCase(preset.name()))) {
                continue;
            }
            presets.add(preset);
        }
        return List.copyOf(presets);
    }

    /**
     * Saves a new snapshot under a fresh id.
     *
     * @throws IllegalArgumentException when the name is empty, too long or already taken, or the voice has no identity
     */
    public synchronized List<Preset> add(String name, String basePreset, String voiceId, String referenceSample,
                                         Map<String, Float> controls) throws IOException {
        String trimmed = clean(name);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("preset name is empty");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("preset name is too long");
        }
        if (clean(voiceId).isEmpty() && clean(referenceSample).isEmpty()) {
            throw new IllegalArgumentException("preset has neither a built-in voice nor a reference clip");
        }
        List<Preset> presets = new ArrayList<>(load());
        if (presets.stream().anyMatch(preset -> preset.name().equalsIgnoreCase(trimmed))) {
            throw new IllegalArgumentException("a preset with this name already exists");
        }
        presets.add(new Preset(UUID.randomUUID().toString(), trimmed, basePreset, voiceId, referenceSample, controls));
        write(presets);
        return List.copyOf(presets);
    }

    /** @return the remaining presets */
    public synchronized List<Preset> delete(String id) throws IOException {
        List<Preset> presets = new ArrayList<>(load());
        boolean removed = presets.removeIf(preset -> preset.id().equalsIgnoreCase(clean(id)));
        if (removed) {
            write(presets);
        }
        return List.copyOf(presets);
    }

    private void write(List<Preset> presets) throws IOException {
        Files.createDirectories(file.getParent());
        StoredFile stored = new StoredFile();
        stored.version = FILE_VERSION;
        stored.presets = new ArrayList<>();
        for (Preset preset : presets) {
            StoredPreset entry = new StoredPreset();
            entry.id = preset.id();
            entry.name = preset.name();
            entry.basePreset = preset.basePreset();
            entry.voiceId = preset.voiceId();
            entry.referenceSample = preset.referenceSample();
            entry.controls = preset.controls();
            stored.presets.add(entry);
        }
        Path staging = Files.createTempFile(file.getParent(), ".zonos3-presets-", ".tmp");
        try {
            Files.writeString(staging, GSON.toJson(stored), StandardCharsets.UTF_8);
            ModelDownloadFileMover.moveReplacing(staging, file);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static Preset valid(StoredPreset entry) {
        if (entry == null) {
            return null;
        }
        String id = clean(entry.id);
        String name = clean(entry.name);
        if (id.isEmpty() || name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            return null;
        }
        Preset preset = new Preset(id, name, entry.basePreset, entry.voiceId, entry.referenceSample, entry.controls);
        if (preset.voiceId().isEmpty() && preset.referenceSample().isEmpty()) {
            return null;
        }
        return preset;
    }

    /** Whether {@code name} is already used, ignoring case and surrounding whitespace. */
    public static boolean nameTaken(String name, List<Preset> presets) {
        String trimmed = clean(name);
        return presets.stream().anyMatch(preset -> preset.name().toLowerCase(Locale.ROOT)
                .equals(trimmed.toLowerCase(Locale.ROOT)));
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static int readVersion(JsonObject root) throws IOException {
        JsonElement element = root.get("version");
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IOException("missing or invalid ZONOS3 preset file version");
        }
        try {
            return new BigDecimal(element.getAsString()).intValueExact();
        } catch (NumberFormatException | ArithmeticException malformed) {
            throw new IOException("invalid ZONOS3 preset file version", malformed);
        }
    }
}
