package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import com.mojang.blaze3d.platform.InputConstants;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class SettingsScrollbarTest {
    // 26.3 counts mouse buttons from one (1 left, 2 middle, 3 right) where the handlers used to compare against zero.
    // The cases below say which button a drag belongs to, so they ask the platform rather than restating its numbers.
    private static final int LEFT = InputConstants.MOUSE_BUTTON_LEFT;
    private static final int RIGHT = InputConstants.MOUSE_BUTTON_RIGHT;

    @Test
    void rowsLeaveAnInactiveGapBeforeTheDraggableTrack() {
        var bar = new SettingsScrollbar(200, 0, 100, new ScrollState(0, 32, 8));
        assertEquals(190, bar.contentRight());
        var drag = new SettingsScrollbar.Drag();
        for (int x = bar.contentRight(); x < 194; x++) {
            assertFalse(drag.press(bar, x, 20, ignored -> {}));
        }
        assertTrue(drag.press(bar, 194, 20, ignored -> {}));
        assertEquals(200, new SettingsScrollbar(200, 0, 100, new ScrollState(0, 8, 8)).contentRight());
    }

    @Test
    void listActionsStayInsideTheContentAreaAtEveryWidth() {
        int gap = com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutMetrics.GAP;
        for (int width = 1; width <= 400; width++) {
            for (int actions = 0; actions <= 6; actions++) {
                var row = SettingsListRowLayout.fit(width, actions);
                assertTrue(row.bodyWidth() > 0 && row.bodyWidth() <= width);
                int rightmostButton = row.stacked()
                        ? row.buttonsPerLine() * (row.buttonWidth() + gap) - gap
                        : row.bodyWidth() + actions * (row.buttonWidth() + gap);
                assertTrue(rightmostButton <= width);
            }
        }
        assertFalse(SettingsListRowLayout.fit(138, 1).stacked());
        assertTrue(SettingsListRowLayout.fit(137, 1).stacked());
    }

    @Test
    void thumbKeepsItsGrabPointAndReleasesOutsideTheTrack() {
        var bar = new SettingsScrollbar(100, 10, 100, new ScrollState(400, 1100, 100));
        var drag = new SettingsScrollbar.Drag();
        var offset = new AtomicInteger(400);
        assertFalse(drag.press(bar, 93, 50, offset::set));
        assertTrue(drag.press(bar, 94, 50, offset::set));
        assertTrue(drag.drag(50, LEFT));
        assertEquals(400, offset.get());
        assertTrue(drag.drag(500, LEFT));
        assertEquals(1000, offset.get());
        assertFalse(drag.release(RIGHT));
        assertTrue(drag.drag(-5, LEFT));
        assertEquals(0, offset.get());
        assertTrue(drag.release(LEFT));
        assertFalse(drag.drag(80, LEFT));
    }

    @Test
    void clickingTrackWorksInRowUnitsAndAnUnscrollableListIgnoresIt() {
        var drag = new SettingsScrollbar.Drag();
        var offset = new AtomicInteger();
        assertFalse(drag.press(new SettingsScrollbar(80, 20, 80, new ScrollState(0, 4, 8)), 77, 70, offset::set));
        var bar = new SettingsScrollbar(80, 20, 80, new ScrollState(0, 32, 8));
        assertTrue(drag.press(bar, 77, 60, offset::set));
        assertEquals(12, offset.get());
        drag.drag(99, LEFT);
        assertEquals(24, offset.get());
    }
}
