package com.rheinmetal.tianshu.api.client.host.hud;

import java.util.List;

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
        void apply();
    }
}
