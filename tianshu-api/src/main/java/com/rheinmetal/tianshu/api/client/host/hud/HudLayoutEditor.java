package com.rheinmetal.tianshu.api.client.host.hud;

import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;

/** Platform editor for independent HUD elements. Edits belong to this screen until Apply. */
public interface HudLayoutEditor extends HudAnchorEditor {
    void openLayout(List<Element> elements);

    record Bounds(double left, double top, double width, double height) {
        public double right() { return left + width; }
        public double bottom() { return top + height; }
    }

    record Limits(double minWidth, double maxWidth, double minHeight, double maxHeight, boolean square) {}

    interface Element {
        String labelKey();
        default boolean resizable() { return true; }
        Bounds resolve(int screenWidth, int screenHeight);
        Limits limits(int screenWidth, int screenHeight);
        void update(Bounds bounds, int screenWidth, int screenHeight);
        /** Transfers this editor's draft to the parent settings page when the user chooses Save. */
        void apply();

        /**
         * Numbers that shape what the element looks like inside the box it already has.
         *
         * <p>A box is geometry: where it sits and how large it is. Everything that changes the element's contents
         * (the font, the bubble scale, the opacity, how long a bubble stays) is invisible from the settings list,
         * because the number means nothing without the thing it is drawing. Returning them here lets the editor show
         * them next to the preview, over the element they are changing.</p>
         *
         * <p>The suppliers read the editing session, so a value moved by dragging the box and a value moved here never
         * disagree. Empty (the default) means the box is the whole of the element, and no panel appears.</p>
         */
        default List<Adjustment> adjustments(int screenWidth, int screenHeight) {
            return List.of();
        }

        /**
         * Draws the element inside the box with its real renderer.
         *
         * <p>The editor must not guess what a feature looks like: a bubble drawn as an empty rectangle teaches the
         * player nothing about font size. Hosts call this with the same surface the HUD uses, so the preview is the
         * element, not an approximation of it. Called every frame while the editor is open; implementations draw and
         * keep no state.</p>
         */
        default void renderPreview(HudSurface surface, Bounds bounds, long wallMillis) {
        }
    }

    /**
     * One editable number, shown as a slider while its element is selected.
     *
     * @param labelKey translation key of the value's name
     * @param min      lowest accepted value
     * @param max      highest accepted value
     * @param integer  whether the value is a whole number
     * @param value    current value from the element's editor-local draft
     * @param setter   updates the draft used by the preview; only {@link Element#apply()} transfers it
     *                 to the parent page, so closing the editor discards slider and geometry edits together
     */
    record Adjustment(String labelKey, double min, double max, boolean integer,
                      DoubleSupplier value, DoubleConsumer setter) {
        public Adjustment {
            if (max <= min) throw new IllegalArgumentException("Empty adjustment range: " + labelKey);
            if (value == null || setter == null) throw new IllegalArgumentException("Missing adjustment channel: " + labelKey);
        }

        /** The current value clamped into this adjustment's own range. */
        public double current() {
            return clamp(value.getAsDouble());
        }

        /** Clamps and rounds into what the setting can actually hold. */
        public double clamp(double raw) {
            double bounded = Math.max(min, Math.min(max, raw));
            return integer ? Math.round(bounded) : bounded;
        }

        /** Position of {@code raw} on the slider, 0..1. */
        public double fraction(double raw) {
            return (clamp(raw) - min) / (max - min);
        }

        /** The value at a slider position, 0..1. */
        public double at(double fraction) {
            return clamp(min + (max - min) * Math.max(0.0, Math.min(1.0, fraction)));
        }
    }
}
