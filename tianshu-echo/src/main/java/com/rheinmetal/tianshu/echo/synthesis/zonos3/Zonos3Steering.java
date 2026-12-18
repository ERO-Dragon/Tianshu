package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies the checkpoint's direction vectors to the speaker and the frame-dependent hidden delta. */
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
     * @param speakerVector the vector to condition on — the clip's own when no control moved it — or {@code null}
     *                      when the request brought no clip at all
     * @param delivery      the hidden-state delta, or {@code null} when no control touched the delivery
     * @param ignored       directions whose only destination is the speaker, dropped because the request had no clip
     */
    public record Result(float[] speakerVector, Delivery delivery, List<String> ignored) {
        public Result {
            ignored = ignored == null ? List.of() : List.copyOf(ignored);
        }
    }

    private record Release(int onset, int ramp, double hold, Set<String> exempt) {
    }

    private final Zonos3Controls controls;
    private final Map<String, float[]> vectors;
    private final Release release;
    private final int speakerDimension;
    private final int hiddenDimension;

    private Zonos3Steering(
            Zonos3Controls controls,
            Map<String, float[]> vectors,
            Release release,
            int speakerDimension,
            int hiddenDimension
    ) {
        this.controls = controls;
        this.vectors = vectors;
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
        Zonos3Controls controls = Zonos3Controls.load(controlsJson);
        Map<String, float[]> vectors = Zonos3Npz.open(directionsNpz).vectors();
        Set<String> speakerDirections = controls.speakerDirections();
        Set<String> hiddenDirections = controls.hiddenDirections();
        if (vectors.size() != speakerDirections.size() + hiddenDirections.size()
                || !vectors.keySet().containsAll(speakerDirections) || !vectors.keySet().containsAll(hiddenDirections)) {
            throw new IOException("directions.npz and controls.json disagree on the steering directions");
        }
        int speakerDimension = config.lm().speakerDimension();
        for (String name : speakerDirections) {
            if (vectors.get(name).length != speakerDimension) {
                throw new IOException("expected " + speakerDimension + " values for speaker direction '" + name + "'");
            }
        }
        int hiddenDimension = hiddenDirections.isEmpty() ? 0 : vectors.get(hiddenDirections.iterator().next()).length;
        for (String name : hiddenDirections) {
            if (hiddenDimension == 0 || vectors.get(name).length != hiddenDimension) {
                throw new IOException("invalid hidden dimension for steering direction '" + name + "'");
            }
        }

        Zonos3Controls.ReleaseSpec spec = controls.release();
        double onset = Math.rint(spec.onsetSeconds() * frameRate);
        double ramp = Math.rint(spec.rampSeconds() * frameRate);
        if (!Double.isFinite(frameRate) || frameRate <= 0 || onset + ramp > Integer.MAX_VALUE) {
            throw new IOException("invalid steering envelope length at " + frameRate + " frames per second");
        }
        Release release = new Release((int) onset, (int) ramp, spec.hold(), spec.exempt());
        return new Zonos3Steering(controls, vectors, release, speakerDimension, hiddenDimension);
    }

    /** The metadata shared by the panel and this steering implementation. */
    public Zonos3Controls controls() {
        return controls;
    }

    /** Sum directional contributions in checkpoint order so floating-point accumulation stays reproducible. */
    public Map<String, Double> doses(Map<String, Float> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        for (var entry : values.entrySet()) {
            controls.requireAxis(entry.getKey()).requireValue(entry.getValue());
        }
        Map<String, Double> doses = new LinkedHashMap<>();
        for (Zonos3Controls.Axis control : controls.axes()) {
            double value = values.getOrDefault(control.id(), 0f);
            if (value == 0) {
                continue;
            }
            Map<String, Double> mapping = value > 0 ? control.positive() : control.negative();
            for (Map.Entry<String, Double> entry : mapping.entrySet()) {
                doses.merge(entry.getKey(), Math.abs(value) * entry.getValue(), Double::sum);
            }
        }
        return doses;
    }

    /**
     * Applies the controls to whatever the request was filtered down to.
     *
     * @param speakerEmbedding the reference clip's embedding, or {@code null} when the request has no clip; an
     *                         identity direction is then ignored rather than rejected, because a control-only request
     *                         may legitimately carry one without having anything to move
     * @param values           the panel's slider values, keyed by control id
     */
    public Result apply(float[] speakerEmbedding, Map<String, Float> values) {
        if (speakerEmbedding != null && speakerEmbedding.length != speakerDimension) {
            throw new IllegalArgumentException("expected " + speakerDimension + " speaker values");
        }
        Map<String, Double> doses = doses(values);
        float[] moved = speakerEmbedding == null ? null : speakerEmbedding.clone();
        if (doses.isEmpty()) {
            return new Result(moved, null, List.of());
        }
        float[] constant = new float[hiddenDimension];
        float[] released = new float[hiddenDimension];
        boolean touchedSpeaker = false;
        boolean touchedHidden = false;
        List<String> ignored = new ArrayList<>();
        for (Map.Entry<String, Double> entry : doses.entrySet()) {
            String direction = entry.getKey();
            double dose = entry.getValue();
            float[] vector = vectors.get(direction);
            if (controls.speakerDirections().contains(direction)) {
                if (moved == null) {
                    ignored.add(direction);
                    continue;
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
        return new Result(moved, delivery, ignored);
    }

    private static double norm(float[] values) {
        double sum = 0.0;
        for (float value : values) {
            sum += (double) value * value;
        }
        return Math.sqrt(sum);
    }
}
