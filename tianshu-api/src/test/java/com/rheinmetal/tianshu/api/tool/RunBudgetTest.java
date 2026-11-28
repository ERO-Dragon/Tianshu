package com.rheinmetal.tianshu.api.tool;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bound a looping plan needs: one account per run, spent by every node at every level.
 *
 * <p>These are the four properties the executor relies on — spending is exact, nesting shares the counter, nesting is
 * capped, and time is checked rather than assumed.</p>
 */
class RunBudgetTest {

    @Test
    void stepsAreSpentExactlyAndStopAtZero() {
        RunBudget budget = RunBudget.of(2, null, "test");

        assertTrue(budget.spendStep());
        assertTrue(budget.spendStep());
        assertFalse(budget.spendStep(), "the third node has no step left");
        assertEquals(0, budget.stepsLeft(), "a refused step does not go negative");
    }

    @Test
    void aNestedRunSpendsTheSameCounter() {
        RunBudget parent = RunBudget.of(2, null, "test");
        RunBudget child = parent.enter();

        assertNotNull(child);
        assertEquals(1, child.depth());
        assertTrue(child.spendStep());
        assertEquals(1, parent.stepsLeft(), "the child spent the parent's step, not its own account");
        assertTrue(parent.spendStep());
        assertFalse(child.spendStep(), "the child sees the exhausted parent");
    }

    @Test
    void nestingIsCappedRatherThanLeftToRecurse() {
        RunBudget budget = RunBudget.of(100, null, "test");
        for (int level = 0; level < RunBudget.MAX_DEPTH; level++) {
            budget = budget.enter();
            assertNotNull(budget, "level " + level + " is allowed");
        }

        assertNull(budget.enter(), "one level past the cap is refused, so the caller can say why");
    }

    @Test
    void timeIsCheckedAndAPastDeadlineReportsAsExhausted() {
        RunBudget generous = RunBudget.of(4, Duration.ofSeconds(30), "test");
        assertFalse(generous.expired());

        RunBudget alreadyLapsed = RunBudget.of(4, Duration.ofMillis(1), "test");
        try {
            Thread.sleep(20);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        assertTrue(alreadyLapsed.expired());
        assertTrue(alreadyLapsed.describeExhaustion().contains("time"), alreadyLapsed.describeExhaustion());
    }

    @Test
    void anUnlimitedBudgetBoundsNothing() {
        RunBudget budget = RunBudget.unlimited();

        assertTrue(budget.isUnlimited());
        for (int step = 0; step < 1_000; step++) {
            assertTrue(budget.spendStep());
        }
        assertFalse(budget.expired());
    }

    @Test
    void aBudgetWithNoTimeMeansNoDeadline() {
        RunBudget budget = RunBudget.of(1, Duration.ZERO, "test");

        assertFalse(budget.expired(), "zero time means the plan declared no deadline, not an impossible one");
    }
}