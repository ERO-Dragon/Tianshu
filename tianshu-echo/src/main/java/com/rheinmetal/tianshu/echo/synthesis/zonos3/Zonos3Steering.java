package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns the voice panel's slider values into the two things generation reads: a moved speaker vector and a hidden-state
 * delta that fades in after the first few seconds.
 *
 * <p>The tables this needs are the checkpoint's, not the panel's: {@code controls.json} declares every control, its
 * safe range and which steering directions a value moves, and {@code directions.npz} holds those directions. A control
 * whose direction is a 192-value vector edits the speaker; a 1024-value one edits the hidden state, and the release
 * splits the latter into a part that applies from the first frame (tempo, whisper) and a part that is released later
 * and then held back, so the beginning of an utterance still sounds like the reference clip.</p>
 */
public final class Zonos3Steering {
    private static final double EPSILON = 1.0e-8;

    /** A hidden-state delta over time: full strength, scaled down to {@code hold} after the ramp. */
    public record Delivery(float[] constant, float[] released, int onset, int ramp, double hold) {
        public Delivery {
            if (constant.length != released.length) {
                throw new IllegalArgumentException("the constant and released deltas differ in length");
            }
            if (ramp < 0 || onset < 0) {
                throw new IllegalArgumentException("the delivery window must be nonnegative");
            }
        }

        public float[] at(int frame) {
            double scale;
            if (frame < onset) {
                scale = 1.0;
            } else if (frame >= onset + ramp) {
                scale = hold;
            } else {
                scale = 1.0 + (hold - 1.0) * (frame - onset) / ramp;
            }
            float[] delta = new float[constant.length];
            for (int index = 0; index < delta.length; index++) {
                delta[index] = (float) (constant[index] + scale * released[index]);
            }
            return delta;
        }
    }

    /**
     * @param speakerVector the moved speaker vector, or {@code null} when no control touched the voice
     * @param delivery      the hidden-state delta, or {@code null} when no control touched the delivery
     */
    public record Result(float[] speakerVector, Delivery delivery) {
    }

    private record Control(String id, double low, double high, Map<String, Double> toward, Map<String, Double> away) {
    }

    private record Release(int onset, int ramp, double hold, Set<String> exempt) {
    }

    private final List<Control> controls;
    private final Map<String, float[]> vectors;
    private final Set<String> speakerDirections;
    private final Set<String> hiddenDirections;
    private final Release release;
    private final int speakerDimension;
    private final int hiddenDimension;

    private Zonos3Steering(
            List<Control> controls,
            Map<String, float[]> vectors,
            Set<String> speakerDirections,
            Set<String> hiddenDirections,
            Release release,
            int speakerDimension,
            int hiddenDimension
    ) {
        this.controls = controls;
        this.vectors = vectors;
        this.speakerDirections = speakerDirections;
        this.hiddenDirections = hiddenDirections;
        this.release = release;
        this.speakerDimension = speakerDimension;
        this.hiddenDimension = hiddenDimension;
    }

    /**
     * Loads the checkpoint's steering tables.
     *
     * @param frameRate the rate the delivery windows are measured in: one codec frame is
     *                  {@code samplingRate / codec.hop} per second
     */
    public static Zonos3Steering load(
            Zonos3Config config,
            Path controlsJson,
            Path directionsNpz,
            double frameRate
    ) throws IOException {
        JsonObject root;
        try (Reader reader = Files.newBufferedReader(controlsJson, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader).getAsJsonObject();
        }
        JsonObject sources = section(root, "sources", controlsJson);
        Zonos3Npz archive = Zonos3Npz.open(directionsNpz);
        Map<String, float[]> vectors = new LinkedHashMap<>(archive.vectors());

        int speakerDimension = config.lm().speakerDimension();
        Set<String> speakerDirections = new LinkedHashSet<>();
        Set<String> hiddenDirections = new LinkedHashSet<>();
        for (String name : sources.keySet()) {
            float[] vector = vectors.get(name);
            if (vector == null) {
                throw new IOException("directions.npz has no vector for the steering direction '" + name + "'");
            }
            if (sources.get(name).isJsonNull()) {
                if (vector.length != speakerDimension) {
                    throw new IOException("the speaker direction '" + name + "' has " + vector.length
                            + " values, expected " + speakerDimension);
                }
                speakerDirections.add(name);
            } else {
                hiddenDirections.add(name);
            }
        }
        if (vectors.size() != speakerDirections.size() + hiddenDirections.size()) {
            throw new IOException("directions.npz holds vectors that controls.json does not declare");
        }
        int hiddenDimension = hiddenDirections.isEmpty()
                ? 0 : vectors.get(hiddenDirections.iterator().next()).length;
        for (String name : hiddenDirections) {
            if (vectors.get(name).length != hiddenDimension) {
                throw new IOException("the hidden directions disagree on their length");
            }
        }

        List<Control> controls = new ArrayList<>();
        if (!root.has("controls") || !root.get("controls").isJsonArray()) {
            throw new IOException("controls.json has no 'controls' array: " + controlsJson);
        }
        for (JsonElement element : root.getAsJsonArray("controls")) {
            JsonObject control = element.getAsJsonObject();
            String id = control.get("id").getAsString();
            JsonArray safe = control.getAsJsonArray("safe");
            JsonObject map = control.getAsJsonObject("map");
            controls.add(new Control(id, safe.get(0).getAsDouble(), safe.get(1).getAsDouble(),
                    weights(map.getAsJsonObject("+"), controlsJson), weights(map.getAsJsonObject("-"), controlsJson)));
        }

        JsonObject releaseJson = section(root, "release", controlsJson);
        Set<String> exempt = new LinkedHashSet<>();
        if (releaseJson.has("exempt")) {
            for (JsonElement element : releaseJson.getAsJsonArray("exempt")) {
                exempt.add(element.getAsString());
            }
        }
        Release release = new Release(
                (int) Math.rint(releaseJson.get("onset_seconds").getAsDouble() * frameRate),
                (int) Math.rint(releaseJson.get("ramp_seconds").getAsDouble() * frameRate),
                releaseJson.get("hold").getAsDouble(),
                exempt
        );
        for (String name : exempt) {
            if (!hiddenDirections.contains(name)) {
                throw new IOException("the release exempts '" + name + "', which is not a hidden direction");
            }
        }
        return new Zonos3Steering(controls, vectors, speakerDirections, hiddenDirections, release,
                speakerDimension, hiddenDimension);
    }

    /** The control ids this checkpoint declares, in the panel's order. */
    public List<String> controlIds() {
        List<String> ids = new ArrayList<>(controls.size());
        for (Control control : controls) {
            ids.add(control.id());
        }
        return ids;
    }

    /** The directions a control value of {@code value} moves, summed: {@code |value| * weight} per direction. */
    public Map<String, Double> doses(Map<String, Float> values) {
        for (String id : values.keySet()) {
            if (controls.stream().noneMatch(control -> control.id().equals(id))) {
                throw new IllegalArgumentException("unknown voice control '" + id + "'; this checkpoint declares "
                        + controlIds());
            }
        }
        Map<String, Double> doses = new LinkedHashMap<>();
        for (Control control : controls) {
            Float requested = values.get(control.id());
            if (requested == null) {
                continue;
            }
            double value = requested;
            if (value == 0.0) {
                continue;
            }
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("voice control '" + control.id() + "' must be finite");
            }
            if (value < control.low() || value > control.high()) {
                throw new IllegalArgumentException("voice control '" + control.id() + "' must be in ["
                        + control.low() + ", " + control.high() + "]: " + value);
            }
            Map<String, Double> mapping = value > 0.0 ? control.toward() : control.away();
            if (mapping == null) {
                throw new IllegalArgumentException("voice control '" + control.id() + "' has no "
                        + (value > 0.0 ? "positive" : "negative") + " direction");
            }
            for (Map.Entry<String, Double> entry : mapping.entrySet()) {
                doses.merge(entry.getKey(), Math.abs(value) * entry.getValue(), Double::sum);
            }
        }
        return doses;
    }

    /**
     * @param speakerEmbedding the reference clip's embedding, or {@code null} when the request has no clip
     * @param values           the panel's slider values, keyed by control id
     */
    public Result apply(float[] speakerEmbedding, Map<String, Float> values) {
        Map<String, Double> doses = doses(values == null ? Map.of() : values);
        float[] moved = speakerEmbedding == null ? null : java.util.Arrays.copyOf(
                speakerEmbedding, speakerEmbedding.length);
        float[] constant = new float[hiddenDimension];
        float[] released = new float[hiddenDimension];
        boolean touchedSpeaker = false;
        boolean touchedHidden = false;
        for (Map.Entry<String, Double> entry : doses.entrySet()) {
            String direction = entry.getKey();
            double dose = entry.getValue();
            float[] vector = vectors.get(direction);
            if (speakerDirections.contains(direction)) {
                if (moved == null) {
                    throw new IllegalArgumentException("editing '" + direction
                            + "' needs a speaker: this request has no reference audio");
                }
                for (int index = 0; index < moved.length; index++) {
                    moved[index] = (float) (moved[index] + dose * vector[index]);
                }
                touchedSpeaker = true;
            } else if (release.exempt().contains(direction)) {
                for (int index = 0; index < hiddenDimension; index++) {
                    constant[index] = (float) (constant[index] + dose * vector[index]);
                }
                touchedHidden = true;
            } else {
                for (int index = 0; index < hiddenDimension; index++) {
                    released[index] = (float) (released[index] + dose * vector[index]);
                }
                touchedHidden = true;
            }
        }
        if (touchedSpeaker) {
            // The release keeps the voice's length: only its direction moves, so identity survives a large edit.
            double before = norm(speakerEmbedding);
            double after = norm(moved);
            if (after > EPSILON) {
                double factor = before / after;
                for (int index = 0; index < moved.length; index++) {
                    moved[index] = (float) (moved[index] * factor);
                }
            }
        }
        Delivery delivery = touchedHidden
                ? new Delivery(constant, released, release.onset(), release.ramp(), release.hold())
                : null;
        return new Result(touchedSpeaker ? moved : null, delivery);
    }

    private static double norm(float[] values) {
        if (values == null) {
            return 0.0;
        }
        double sum = 0.0;
        for (float value : values) {
            sum += (double) value * value;
        }
        return Math.sqrt(sum);
    }

    private static Map<String, Double> weights(JsonObject object, Path source) throws IOException {
        if (object == null) {
            return null;
        }
        Map<String, Double> weights = new LinkedHashMap<>();
        for (String name : object.keySet()) {
            weights.put(name, object.get(name).getAsDouble());
        }
        return weights;
    }

    private static JsonObject section(JsonObject root, String name, Path source) throws IOException {
        if (!root.has(name) || !root.get(name).isJsonObject()) {
            throw new IOException("controls.json has no '" + name + "' object: " + source);
        }
        return root.getAsJsonObject(name);
    }
}
