package com.rheinmetal.tianshu.api.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyInputTest {

    @Test
    void theNeutralInputHoldsNothing() {
        assertTrue(BodyInput.NEUTRAL.isNeutral());
    }

    @Test
    void anyHeldKeyMakesTheInputNonNeutral() {
        assertFalse(new BodyInput(1.0F, 0.0F, 0.0F, false, false, false).isNeutral());
        assertFalse(new BodyInput(0.0F, 0.0F, -1.0F, false, false, false).isNeutral());
        assertFalse(new BodyInput(0.0F, 0.0F, 0.0F, true, false, false).isNeutral());
        assertFalse(new BodyInput(0.0F, 0.0F, 0.0F, false, true, false).isNeutral());
        assertFalse(new BodyInput(0.0F, 0.0F, 0.0F, false, false, true).isNeutral());
    }

    @Test
    void anAxisOutsideTheUnitRangeIsRejectedInsteadOfClamped() {
        assertThrows(IllegalArgumentException.class, () -> new BodyInput(1.5F, 0.0F, 0.0F, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new BodyInput(0.0F, -2.0F, 0.0F, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new BodyInput(0.0F, 0.0F, Float.NaN, false, false, false));
    }
}