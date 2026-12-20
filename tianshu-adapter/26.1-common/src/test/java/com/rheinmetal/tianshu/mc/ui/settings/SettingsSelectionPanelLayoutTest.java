package com.rheinmetal.tianshu.mc.ui.settings;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SettingsSelectionPanelLayoutTest {
    @Test
    void panelAndRowsStayInsideConstrainedViewports() {
        for (int[] viewport : new int[][]{{160, 120}, {100, 70}, {6, 6}}) {
            var layout = SettingsSelectionPanel.layout(9, viewport[0], viewport[1], 20);

            assertTrue(layout.x() >= 0);
            assertTrue(layout.y() >= 0);
            assertTrue(layout.x() + layout.width() <= viewport[0]);
            assertTrue(layout.y() + layout.height() <= viewport[1]);
            assertTrue(layout.visibleCount() >= 0 && layout.visibleCount() <= 10);
        }

        assertEquals(4, SettingsSelectionPanel.layout(9, 160, 120, 20).visibleCount());
        assertEquals(0, SettingsSelectionPanel.layout(9, 6, 6, 20).visibleCount());
    }
}
