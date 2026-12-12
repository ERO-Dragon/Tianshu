package com.rheinmetal.tianshu.weaving.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmRuntimeRetryPolicyTest {

    @Test
    void backsOffFromOneSecondToSixteenSeconds() {
        assertEquals(1_000L, LlmRuntimeRetryPolicy.delayMillisForAttempt(1));
        assertEquals(2_000L, LlmRuntimeRetryPolicy.delayMillisForAttempt(2));
        assertEquals(4_000L, LlmRuntimeRetryPolicy.delayMillisForAttempt(3));
        assertEquals(8_000L, LlmRuntimeRetryPolicy.delayMillisForAttempt(4));
        assertEquals(16_000L, LlmRuntimeRetryPolicy.delayMillisForAttempt(5));
    }

    /**
     * The whole budget is half a minute, not two.
     *
     * <p>The old schedule spent two minutes before admitting a failed start, and the common cause is a
     * setting the player has to fill in, not an outage that heals itself. A player who is told after half a
     * minute still has every retry that matters; a player who waits two minutes just reads "reconnecting"
     * for longer.</p>
     */
    @Test
    void theWholeBudgetIsHalfAMinute() {
        long total = 0L;
        for (int attempt = 1; attempt <= LlmRuntimeRetryPolicy.MAX_ATTEMPTS; attempt++) {
            total += LlmRuntimeRetryPolicy.delayMillisForAttempt(attempt);
        }
        assertEquals(31_000L, total);
    }

    @Test
    void theDelayNeverGrowsPastTheCeiling() {
        assertEquals(LlmRuntimeRetryPolicy.MAX_DELAY_MILLIS, LlmRuntimeRetryPolicy.delayMillisForAttempt(12));
        assertEquals(LlmRuntimeRetryPolicy.BASE_DELAY_MILLIS, LlmRuntimeRetryPolicy.delayMillisForAttempt(0));
        assertEquals(LlmRuntimeRetryPolicy.BASE_DELAY_MILLIS, LlmRuntimeRetryPolicy.delayMillisForAttempt(-3));
    }

    @Test
    void allowsExactlyTheAdvertisedNumberOfAttempts() {
        for (int completed = 0; completed < LlmRuntimeRetryPolicy.MAX_ATTEMPTS; completed++) {
            assertTrue(LlmRuntimeRetryPolicy.canRetry(completed), "attempt " + (completed + 1) + " must be allowed");
        }
        assertFalse(LlmRuntimeRetryPolicy.canRetry(LlmRuntimeRetryPolicy.MAX_ATTEMPTS));
        assertFalse(LlmRuntimeRetryPolicy.canRetry(LlmRuntimeRetryPolicy.MAX_ATTEMPTS + 4));
    }
}