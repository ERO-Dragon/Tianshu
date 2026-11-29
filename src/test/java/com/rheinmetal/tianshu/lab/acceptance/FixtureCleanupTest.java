package com.rheinmetal.tianshu.lab.acceptance;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixtureCleanupTest {
    @Test
    void partialSetupReleasesEverythingEvenWhenOneRestorationFails() throws Exception {
        var order = new ArrayList<String>();
        var fixtures = new ToolExercises.Fixtures();
        var failure = assertThrows(IllegalArgumentException.class, () -> {
            try (fixtures) {
                fixtures.own(() -> order.add("body"));
                fixtures.own(() -> {
                    order.add("block");
                    throw new AssertionError("restore failed");
                });
                throw new IllegalArgumentException("setup failed");
            }
        });
        assertInstanceOf(AssertionError.class, failure.getSuppressed()[0].getCause());
        fixtures.close();
        assertEquals(List.of("block", "body"), order);
    }
}
