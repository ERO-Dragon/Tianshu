package com.rheinmetal.tianshu.client.settings;

import com.rheinmetal.tianshu.client.settings.layout.ScrollState;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayout;
import com.rheinmetal.tianshu.client.settings.layout.SettingsLayoutItem;
import com.rheinmetal.tianshu.client.settings.layout.SettingsViewport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SettingsLayoutTest {
    @Test
    void scrollOffsetIsClampedWhenContentOrViewportChanges() {
        ScrollState scroll = new ScrollState(80, 200, 100);

        assertEquals(100, scroll.withOffset(500).offset());
        assertEquals(0, scroll.withOffset(-20).offset());
        assertEquals(20, scroll.withMetrics(120, 100).offset());
        assertFalse(scroll.withMetrics(80, 100).canScroll());
    }

    @Test
    void scrollingPastACatalogDoesNotExtendThePage() {
        // A catalog below the fold, with controls both above and below it.
        for (int offset : new int[] {0, 200, 360, 500}) {
            SettingsLayout page = new SettingsLayout(20, new SettingsViewport(20, 220, offset));
            page.next(300);
            int sectionTop = page.cursorY();
            page.next(44);
            SettingsLayoutItem slot = page.catalogSlot(sectionTop, -1);
            page.next(70);
            assertEquals(150, slot.height());
            assertEquals(364 - offset, slot.screenY());
            assertEquals(564, page.contentHeight());
            assertEquals(364, new ScrollState(offset, page.contentHeight(), 200).maxOffset());
        }
    }

    @Test
    void columnAlignmentCapsTheCatalogAtItsSiblingBottom() {
        SettingsLayout page = new SettingsLayout(100, new SettingsViewport(20, 220, 80));
        page.next(44);
        assertEquals(50, page.catalogSlot(100, 200).height());
    }

    @Test
    void layoutKeepsContentCoordinatesStableWhileTranslatingVisibleRows() {
        SettingsViewport viewport = new SettingsViewport(20, 80, 30);
        SettingsLayout layout = new SettingsLayout(20, viewport);

        SettingsLayoutItem first = layout.nextIntersecting(20);
        layout.gap();
        SettingsLayoutItem second = layout.nextIntersecting(20);

        assertEquals(20, first.contentY());
        assertEquals(-10, first.screenY());
        assertFalse(first.visible());
        assertEquals(42, second.contentY());
        assertEquals(12, second.screenY());
        assertTrue(second.visible());
        assertEquals(42, layout.contentHeight());
    }

    @Test
    void intersectionExcludesItemsThatOnlyTouchViewportEdges() {
        SettingsViewport viewport = new SettingsViewport(20, 80, 0);

        assertFalse(viewport.intersects(0, 20));
        assertFalse(viewport.intersects(80, 20));
        assertTrue(viewport.intersects(19, 2));
        assertTrue(viewport.intersects(79, 2));
    }

    @Test
    void rowsRemainVisibleWhenOnlyPartOfThemIntersectsTheViewport() {
        SettingsLayout layout = new SettingsLayout(20, new SettingsViewport(20, 80, 10));

        SettingsLayoutItem row = layout.row();

        assertEquals(10, row.screenY());
        assertTrue(row.visible());
    }
}
