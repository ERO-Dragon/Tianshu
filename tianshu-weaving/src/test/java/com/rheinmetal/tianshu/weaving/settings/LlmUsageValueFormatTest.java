package com.rheinmetal.tianshu.weaving.settings;

import com.rheinmetal.tianshu.client.api.text.UiText;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LlmUsageValueFormatTest {
    private static final String PREFIX = "tianshu.gui.llm.usage.value.";

    @Test
    void smallTokenCountsStayPlainAndLargeOnesAreAbbreviated() {
        assertEquals("999", LlmUsageValueFormat.tokens(999L).value());
        assertFalse(LlmUsageValueFormat.tokens(999L).translatable());

        assertKey(LlmUsageValueFormat.tokens(1_500L), "tokens_k", "1.5");
        assertKey(LlmUsageValueFormat.tokens(2_500_000L), "tokens_m", "2.5");
        assertEquals("0", LlmUsageValueFormat.tokens(-12L).value());
    }

    @Test
    void aNegativeHitRatioIsNoDataAndNeverZeroPercent() {
        assertKey(LlmUsageValueFormat.ratio(-1D), "no_data");
        assertKey(LlmUsageValueFormat.ratio(0.8732D), "percent", "87.3");
        assertKey(LlmUsageValueFormat.ratio(0D), "percent", "0.0");
    }

    private static void assertKey(UiText text, String suffix, Object... arguments) {
        assertEquals(PREFIX + suffix, text.value());
        assertTrue(text.translatable());
        assertEquals(arguments.length, text.arguments().size());
        for (int index = 0; index < arguments.length; index++) {
            assertEquals(arguments[index], text.arguments().get(index));
        }
    }
}
