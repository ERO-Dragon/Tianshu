package com.rheinmetal.tianshu.client.settings.layout;

public record SettingsViewport(int top, int bottom, int scrollOffset) {
    public int translateY(int y) {
        return y - scrollOffset;
    }

    public boolean intersects(int y, int height) {
        if (height <= 0 || bottom <= top) {
            return false;
        }
        int translated = translateY(y);
        return translated < bottom && translated + height > top;
    }

    public boolean contains(int y, int height) {
        int translated = translateY(y);
        return translated >= top && translated + height <= bottom;
    }

    public int height() {
        return Math.max(0, bottom - top);
    }

}


