package com.rheinmetal.tianshu.api.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppearanceIdTest {

    @Test
    void parsesANamespacedIdAndRoundTrips() {
        AppearanceId id = AppearanceId.parse("example_radar:orb").orElseThrow();

        assertEquals("example_radar", id.namespace());
        assertEquals("orb", id.path());
        assertEquals("example_radar:orb", id.toString());
        assertEquals(id, AppearanceId.parse(id.toString()).orElseThrow());
    }

    @Test
    void refusesAnIdWithoutANamespaceRatherThanAssumingMinecraft() {
        assertTrue(AppearanceId.parse("orb").isEmpty());
        assertTrue(AppearanceId.parse("").isEmpty());
        assertTrue(AppearanceId.parse(null).isEmpty());
    }

    @Test
    void refusesAnIdThatIsNotALowercaseNamespacedPath() {
        assertTrue(AppearanceId.parse("Example:orb").isEmpty());
        assertTrue(AppearanceId.parse("example:").isEmpty());
        assertTrue(AppearanceId.parse(":orb").isEmpty());
        assertTrue(AppearanceId.parse("example:orb:extra").isEmpty());
        assertTrue(AppearanceId.parse("example:orb path").isEmpty());
    }

    @Test
    void aSegmentCannotExceedWhatTheDeclarationFilesAllow() {
        String tooLong = "a".repeat(65);

        assertThrows(IllegalArgumentException.class, () -> new AppearanceId("example", tooLong));
        assertThrows(IllegalArgumentException.class, () -> new AppearanceId(tooLong, "orb"));
    }
}