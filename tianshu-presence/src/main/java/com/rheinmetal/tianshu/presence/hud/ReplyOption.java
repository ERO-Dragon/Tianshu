package com.rheinmetal.tianshu.presence.hud;

import java.util.Locale;

public enum ReplyOption {
    WIDTH(18, 45, 30), HEIGHT(15, 45, 28), SIZE(75, 150, 100),
    RIGHT(0, 100, 98), BOTTOM(0, 100, 72), FONT(75, 175, 100), OPACITY(0, 100, 65), HOLD(2, 30, 6);

    public final int min;
    public final int max;
    public final int initial;
    public final String key;

    ReplyOption(int min, int max, int initial) {
        this.min = min;
        this.max = max;
        this.initial = initial;
        this.key = name().toLowerCase(Locale.ROOT);
    }

    public double clamp(double value) {
        if (!Double.isFinite(value)) return initial;
        double bounded = Math.max(min, Math.min(max, value));
        return switch (this) {
            case RIGHT, BOTTOM, WIDTH, HEIGHT -> bounded;
            default -> Math.round(bounded);
        };
    }
}
