package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;

import java.util.Locale;

final class LlmUsageValueFormat {
    private static final String KEY_PREFIX = "tianshu.gui.llm.usage.";
    private static final long KILO = 1_000L;
    private static final long MEGA = 1_000_000L;
    private static final String ONE_DECIMAL = "%.1f";

    private LlmUsageValueFormat() {
    }

    /** Token count as the column shows it: plain below one thousand, then {@code K}, then {@code M}. */
    static UiText tokens(long tokens) {
        long value = Math.max(0L, tokens);
        if (value >= MEGA) {
            return key("value.tokens_m", number(ONE_DECIMAL, value / (double) MEGA));
        }
        if (value >= KILO) {
            return key("value.tokens_k", number(ONE_DECIMAL, value / (double) KILO));
        }
        return UiText.literal(Long.toString(value));
    }

    /** Request counts, which are small enough that an abbreviation would only lose precision. */
    static UiText count(long count) {
        return UiText.literal(Long.toString(Math.max(0L, count)));
    }

    /**
     * Cache hit ratio in the range 0..1.
     *
     * @param ratio {@code -1} (or any negative / non-finite value) means "not measured" and renders
     *              as "no data", never as {@code 0%}
     */
    static UiText ratio(double ratio) {
        if (!Double.isFinite(ratio) || ratio < 0D) {
            return key("value.no_data");
        }
        double clamped = Math.min(1D, ratio);
        return key("value.percent", number(ONE_DECIMAL, clamped * 100D));
    }

    private static UiText key(String suffix, Object... arguments) {
        return UiText.key(KEY_PREFIX + suffix, arguments);
    }

    private static String number(String pattern, double value) {
        return String.format(Locale.ROOT, pattern, value);
    }
}
