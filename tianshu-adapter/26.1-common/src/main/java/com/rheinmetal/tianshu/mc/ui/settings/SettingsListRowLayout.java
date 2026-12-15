package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics;

/** Inline actions share the row with the card. When they no longer fit, they wrap below it. */
record SettingsListRowLayout(int bodyWidth, int buttonWidth, int buttonsPerLine, boolean stacked) {
    private static final int MIN_CARD_WIDTH = 80;
    private static final int ACTION_WIDTH = 54;

    static SettingsListRowLayout fit(int width, int actionCount) {
        int gap = SettingsLayoutMetrics.GAP;
        int buttonWidth = Math.min(ACTION_WIDTH, width);
        int remaining = width - actionCount * (buttonWidth + gap);
        if (actionCount == 0 || remaining >= MIN_CARD_WIDTH) {
            return new SettingsListRowLayout(remaining, buttonWidth, actionCount, false);
        }
        return new SettingsListRowLayout(width, buttonWidth, Math.max(1, (width + gap) / (buttonWidth + gap)), true);
    }
}
