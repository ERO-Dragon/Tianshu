package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.echo.runtime.ZonosVoiceMode;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The panel and the inference backend share the checkpoint's axis order, ranges and mode rules. */
public final class Zonos3Controls {
    private static final String PRESETS = "/com/rheinmetal/tianshu/echo/synthesis/zonos3/controls-presets.json";
    private static final Set<String> REQUEST_OVERRIDE_GROUPS = Set.of("delivery", "mood");

    public record Axis(
            String id, String group, String label,
            float minimum, float maximum, float safeMinimum, float safeMaximum,
            boolean affectsIdentity,
            Map<String, Double> positive, Map<String, Double> negative
    ) {
        public Axis {
            positive = Map.copyOf(positive);
            negative = Map.copyOf(negative);
        }

        public boolean bipolar() {
            return minimum < 0;
        }

        public boolean inRange(double value) {
            return value >= minimum && value <= maximum;
        }

        public boolean inSafeRange(double value) {
            return value >= safeMinimum && value <= safeMaximum;
        }

        /** Zero stays at the centre of a bipolar slider even when its two sides have different spans. */
        public float normalized(float value) {
            requireValue(value);
            return value / (value < 0 ? -minimum : maximum) * 100;
        }

        public float fromNormalized(float percent) {
            if (!Float.isFinite(percent) || percent < (bipolar() ? -100 : 0) || percent > 100) {
                throw new IllegalArgumentException("invalid slider position for '" + id + "': " + percent);
            }
            return percent / 100 * (percent < 0 ? -minimum : maximum);
        }

        public float safeMinimumNormalized() {
            return normalized(safeMinimum);
        }

        public float safeMaximumNormalized() {
            return normalized(safeMaximum);
        }

        boolean enabled(ZonosVoiceMode mode) {
            return mode.usesControls();
        }

        void requireValue(Float value) {
            if (value == null || !inRange(value)) {
                throw new IllegalArgumentException("voice control '" + id + "' must be in ["
                        + minimum + ", " + maximum + "]: " + value);
            }
        }
    }

    /** A ready-made voice: exactly one identity source (model voice or reference clip) and its controls. */
    public record Preset(String id, String voice, String referenceSample, Map<String, Float> values) {
        public Preset {
            id = id == null ? "" : id.trim();
            voice = voice == null ? "" : voice.trim();
            referenceSample = referenceSample == null ? "" : referenceSample.trim();
            if (id.isEmpty()) {
                throw new IllegalArgumentException("preset must name its id");
            }
            if (voice.isEmpty() == referenceSample.isEmpty()) {
                throw new IllegalArgumentException("preset '" + id
                        + "' must name exactly one of a built-in voice or a reference sample");
            }
            values = values == null ? Map.of() : Map.copyOf(values);
        }
    }

    record ReleaseSpec(double onsetSeconds, double rampSeconds, double hold, Set<String> exempt) {
    }

    private final List<Axis> axes;
    private final Map<String, Axis> byId;
    private final Set<String> speakerDirections;
    private final Set<String> hiddenDirections;
    private final ReleaseSpec release;
    private final List<Preset> presets;

    private Zonos3Controls(JsonObject root, boolean forPanel) throws IOException {
        JsonObject sources = object(root, "sources");
        Set<String> speaker = new LinkedHashSet<>();
        Set<String> hidden = new LinkedHashSet<>();
        for (var entry : sources.entrySet()) {
            String direction = entry.getKey();
            if (entry.getValue().isJsonNull()) {
                speaker.add(direction);
            } else {
                double layer = number(entry.getValue(), direction);
                if (layer < 0 || layer != Math.rint(layer)) {
                    throw new IOException("invalid hidden layer for direction '" + direction + "'");
                }
                hidden.add(direction);
            }
        }
        speakerDirections = Set.copyOf(speaker);
        hiddenDirections = Set.copyOf(hidden);
        release = readRelease(object(root, "release"));

        Map<String, Axis> parsed = new LinkedHashMap<>();
        for (JsonElement element : array(root, "controls")) {
            Axis axis = readAxis(element.getAsJsonObject());
            if (parsed.putIfAbsent(axis.id(), axis) != null) {
                throw new IOException("duplicate voice control '" + axis.id() + "'");
            }
        }
        if (parsed.isEmpty()) {
            throw new IOException("empty steering control list");
        }
        axes = List.copyOf(parsed.values());
        byId = Map.copyOf(parsed);
        presets = forPanel ? readPresets() : List.of();
    }

    public static Zonos3Controls load(Path controlsJson) throws IOException {
        return load(controlsJson, false);
    }

    public static Zonos3Controls loadForPanel(Path controlsJson) throws IOException {
        return load(controlsJson, true);
    }

    private static Zonos3Controls load(Path file, boolean forPanel) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return new Zonos3Controls(JsonParser.parseReader(reader).getAsJsonObject(), forPanel);
        } catch (RuntimeException malformed) {
            throw new IOException("invalid control metadata: " + file, malformed);
        }
    }

    public List<Axis> axes() {
        return axes;
    }

    public Axis axis(String id) {
        return byId.get(id);
    }

    public List<Preset> presets() {
        return presets;
    }

    public Preset preset(String id) {
        return presets.stream().filter(preset -> preset.id().equals(id)).findFirst().orElse(null);
    }

    public Preset presetForVoice(String voiceId) {
        if (voiceId == null || voiceId.isBlank()) {
            return null;
        }
        return presets.stream().filter(preset -> preset.voice().equalsIgnoreCase(voiceId.trim()))
                .findFirst().orElse(null);
    }

    /** Drop controls saved for an older schema before exposing them to editors for this model. */
    public Map<String, Float> compatibleValues(Map<String, Float> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> compatible = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            Axis axis = entry.getKey() == null ? null : byId.get(entry.getKey());
            Float value = entry.getValue();
            if (axis != null && value != null && Float.isFinite(value) && axis.inRange(value)) {
                compatible.put(axis.id(), value);
            }
        }
        return Collections.unmodifiableMap(compatible);
    }

    /** Keep inactive settings in the draft. Only the returned copy is sent to inference. */
    public Map<String, Float> effective(ZonosVoiceMode mode, Map<String, Float> values) {
        if (mode == null) {
            throw new IllegalArgumentException("voice mode must not be null");
        }
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> kept = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            Axis axis = requireAxis(entry.getKey());
            axis.requireValue(entry.getValue());
            if (axis.enabled(mode)) {
                kept.put(axis.id(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(kept);
    }

    /** Filter stale persisted values at the inference boundary, then apply the selected request mode. */
    public Map<String, Float> effectiveForRequest(ZonosVoiceMode mode, Map<String, Float> values) {
        return effective(mode, compatibleValues(values));
    }

    /**
     * Validates normalized controls supplied by a caller and converts them to the model's raw axis values.
     *
     * <p>Persisted settings can be sanitized for compatibility. A caller-provided value is a contract, so unknown,
     * identity, texture, non-finite and out-of-range axes are rejected before the request is queued. Values use the
     * panel's normalized scale: bipolar axes -100..100 and unipolar axes 0..100. Delivery and mood groups are the
     * model's expression controls and are the only groups available to callers.</p>
     */
    public Map<String, Float> resolveRequestOverrides(Map<String, Float> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        Map<String, Float> resolved = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            Axis axis = requireAxis(entry.getKey());
            if (!REQUEST_OVERRIDE_GROUPS.contains(axis.group())) {
                throw new IllegalArgumentException("voice control '" + axis.id()
                        + "' is reserved for the selected voice preset");
            }
            Float normalized = entry.getValue();
            if (normalized == null || !Float.isFinite(normalized)) {
                throw new IllegalArgumentException("voice control '" + axis.id()
                        + "' requires a finite normalized value");
            }
            if (normalized < (axis.bipolar() ? -100f : 0f) || normalized > 100f) {
                throw new IllegalArgumentException("voice control '" + axis.id()
                        + "' must be a normalized percentage in [" + (axis.bipolar() ? -100 : 0) + ", 100]: "
                        + normalized);
            }
            resolved.put(axis.id(), axis.fromNormalized(normalized));
        }
        return Collections.unmodifiableMap(resolved);
    }

    Axis requireAxis(String id) {
        Axis axis = id == null ? null : byId.get(id);
        if (axis == null) {
            throw new IllegalArgumentException("unknown voice control '" + id + "'");
        }
        return axis;
    }

    Set<String> speakerDirections() {
        return speakerDirections;
    }

    Set<String> hiddenDirections() {
        return hiddenDirections;
    }

    ReleaseSpec release() {
        return release;
    }

    private Axis readAxis(JsonObject control) throws IOException {
        String id = string(control, "id");
        String group = string(control, "group");
        String type = string(control, "type");
        float[] range = span(control, "range");
        float[] safe = span(control, "safe");
        boolean bipolar = switch (type) {
            case "bipolar" -> true;
            case "unipolar" -> false;
            default -> throw new IOException("unknown type '" + type + "' for " + id);
        };
        if ((bipolar ? range[0] >= 0 : range[0] != 0) || range[1] <= 0
                || safe[0] < range[0] || safe[0] > 0 || safe[1] < 0 || safe[1] > range[1]) {
            throw new IOException("invalid range or safe span for control '" + id + "'");
        }
        JsonObject mapping = object(control, "map");
        Map<String, Double> positive = weights(object(mapping, "+"));
        Map<String, Double> negative = bipolar ? weights(object(mapping, "-")) : Map.of();
        boolean affectsIdentity = positive.keySet().stream().anyMatch(speakerDirections::contains)
                || negative.keySet().stream().anyMatch(speakerDirections::contains);
        return new Axis(id, group, string(control, "label"), range[0], range[1], safe[0], safe[1],
                affectsIdentity, positive, negative);
    }

    private Map<String, Double> weights(JsonObject mapping) throws IOException {
        Map<String, Double> weights = new LinkedHashMap<>();
        for (var entry : mapping.entrySet()) {
            String name = entry.getKey();
            if (!speakerDirections.contains(name) && !hiddenDirections.contains(name)) {
                throw new IOException("undeclared steering direction '" + name + "'");
            }
            weights.put(name, number(entry.getValue(), name));
        }
        if (weights.isEmpty()) {
            throw new IOException("empty steering direction mapping");
        }
        return weights;
    }

    private ReleaseSpec readRelease(JsonObject release) throws IOException {
        double onset = number(release.get("onset_seconds"), "onset_seconds");
        double ramp = number(release.get("ramp_seconds"), "ramp_seconds");
        double hold = number(release.get("hold"), "hold");
        if (onset < 0 || ramp < 0) {
            throw new IOException("negative steering release time");
        }
        Set<String> exempt = new LinkedHashSet<>();
        if (release.has("exempt")) {
            for (JsonElement item : array(release, "exempt")) {
                String name = item.getAsString();
                if (!hiddenDirections.contains(name)) {
                    throw new IOException("release exempts a non-hidden direction '" + name + "'");
                }
                exempt.add(name);
            }
        }
        return new ReleaseSpec(onset, ramp, hold, Set.copyOf(exempt));
    }

    private List<Preset> readPresets() throws IOException {
        try (InputStream stream = Zonos3Controls.class.getResourceAsStream(PRESETS)) {
            if (stream == null) {
                throw new IOException("missing voice presets: " + PRESETS);
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                List<Preset> result = new ArrayList<>();
                Set<String> ids = new LinkedHashSet<>();
                for (JsonElement element : array(root, "presets")) {
                    JsonObject preset = element.getAsJsonObject();
                    String id = string(preset, "id");
                    String voice = optionalString(preset, "voice");
                    String referenceSample = optionalString(preset, "referenceSample");
                    Map<String, Float> values = new LinkedHashMap<>();
                    for (var entry : object(preset, "values").entrySet()) {
                        String key = entry.getKey();
                        float value = (float) number(entry.getValue(), key);
                        Axis axis = byId.get(key);
                        if (axis == null || !axis.inSafeRange(value)) {
                            throw new IOException("preset '" + id + "' has an invalid control '" + key + "'");
                        }
                        values.put(key, value);
                    }
                    if (!ids.add(id)) {
                        throw new IOException("duplicate voice preset '" + id + "'");
                    }
                    result.add(new Preset(id, voice, referenceSample, values));
                }
                return List.copyOf(result);
            }
        } catch (RuntimeException malformed) {
            throw new IOException("invalid voice preset resource: " + PRESETS, malformed);
        }
    }

    private static JsonObject object(JsonObject parent, String name) throws IOException {
        JsonElement value = parent.get(name);
        if (value == null || !value.isJsonObject()) {
            throw new IOException("missing object '" + name + "'");
        }
        return value.getAsJsonObject();
    }

    private static JsonArray array(JsonObject parent, String name) throws IOException {
        JsonElement value = parent.get(name);
        if (value == null || !value.isJsonArray()) {
            throw new IOException("missing array '" + name + "'");
        }
        return value.getAsJsonArray();
    }

    private static String string(JsonObject parent, String name) throws IOException {
        JsonElement value = parent.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) {
            throw new IOException("missing non-empty string '" + name + "'");
        }
        return value.getAsString();
    }

    private static String optionalString(JsonObject parent, String name) throws IOException {
        JsonElement value = parent.get(name);
        if (value == null || value.isJsonNull()) {
            return "";
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("field '" + name + "' must be a string");
        }
        return value.getAsString().trim();
    }

    private static float[] span(JsonObject parent, String name) throws IOException {
        JsonArray values = array(parent, name);
        if (values.size() != 2) {
            throw new IOException("expected two endpoints in '" + name + "'");
        }
        float low = (float) number(values.get(0), name);
        float high = (float) number(values.get(1), name);
        if (!Float.isFinite(low) || !Float.isFinite(high)) {
            throw new IOException("invalid endpoints in '" + name + "'");
        }
        return new float[]{low, high};
    }

    private static double number(JsonElement value, String name) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !Double.isFinite(value.getAsDouble())) {
            throw new IOException("missing finite number '" + name + "'");
        }
        return value.getAsDouble();
    }
}
