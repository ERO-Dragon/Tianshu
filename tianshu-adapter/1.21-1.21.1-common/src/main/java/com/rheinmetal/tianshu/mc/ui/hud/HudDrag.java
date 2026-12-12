package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;

/** Geometry at mouse-down stays fixed throughout a gesture, including its opposite edge. */
record HudDrag(Bounds start, double mouseX, double mouseY, int horizontal, int vertical) {
    static HudDrag hit(Bounds b, double x, double y, boolean resizable) {
        double reach = Math.min(4, Math.min(b.width(), b.height()) / 4);
        if (x < b.left() - reach || x > b.right() + reach || y < b.top() - reach || y > b.bottom() + reach) return null;
        return new HudDrag(b, x, y, resizable ? edge(x, b.left(), b.right(), reach) : 0,
                resizable ? edge(y, b.top(), b.bottom(), reach) : 0);
    }

    private static int edge(double p, double low, double high, double reach) {
        if (p <= low + reach) return -1;
        return p >= high - reach ? 1 : 0;
    }

    Bounds at(double x, double y, Limits limits, int screenWidth, int screenHeight) {
        double dx = x - mouseX;
        double dy = y - mouseY;
        if (horizontal == 0 && vertical == 0) {
            return new Bounds(clamp(start.left() + dx, 0, screenWidth - start.width()),
                    clamp(start.top() + dy, 0, screenHeight - start.height()), start.width(), start.height());
        }
        double maxW = Math.min(limits.maxWidth(), room(start.left(), start.width(), screenWidth, horizontal));
        double maxH = Math.min(limits.maxHeight(), room(start.top(), start.height(), screenHeight, vertical));
        double w = clamp(start.width() + horizontal * dx, limits.minWidth(), maxW);
        double h = clamp(start.height() + vertical * dy, limits.minHeight(), maxH);
        if (limits.square()) {
            double delta = horizontal == 0 ? vertical * dy : horizontal * dx;
            if (horizontal != 0 && vertical != 0) delta = (horizontal * dx + vertical * dy) / 2;
            w = h = clamp(start.width() + delta, Math.max(limits.minWidth(), limits.minHeight()), Math.min(maxW, maxH));
        }
        return new Bounds(clamp(origin(start.left(), start.width(), w, horizontal), 0, screenWidth - w),
                clamp(origin(start.top(), start.height(), h, vertical), 0, screenHeight - h), w, h);
    }

    private static double room(double start, double size, int screen, int edge) {
        if (edge < 0) return start + size;
        if (edge > 0) return screen - start;
        return screen;
    }

    private static double origin(double start, double oldSize, double size, int edge) {
        return start + (oldSize - size) * (1 - edge) / 2;
    }

    private static double clamp(double value, double min, double max) {
        return Math.min(max, Math.max(min, value));
    }
}
