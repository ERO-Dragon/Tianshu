package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Bounds;
import com.rheinmetal.tianshu.api.client.host.hud.HudLayoutEditor.Limits;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudDragTest {
    private final Bounds region = new Bounds(40, 50, 100, 80);
    private final Limits limits = new Limits(30, 160, 20, 120, false);

    @Test
    void movingKeepsClickOffsetAndAllEdgesWithinViewport() {
        var move = HudDrag.hit(region, 56, 62, true);
        assertEquals(new Bounds(50, 62, 100, 80), move.at(66, 74, limits, 400, 300));
        assertEquals(new Bounds(300, 0, 100, 80), move.at(800, -20, limits, 400, 300));
        assertNull(HudDrag.hit(region, 25, 50, true));
    }

    @Test
    void edgesAndCornersKeepOppositeEdgesFixedAndClampAtLimits() {
        var left = HudDrag.hit(region, 40, 90, true);
        assertEquals(new Bounds(60, 50, 80, 80), left.at(60, 10, limits, 400, 300));
        var top = HudDrag.hit(region, 90, 50, true);
        assertEquals(new Bounds(40, 70, 100, 60), top.at(15, 70, limits, 400, 300));
        var corner = HudDrag.hit(region, 140, 130, true);
        assertEquals(new Bounds(40, 50, 160, 20), corner.at(300, 0, limits, 400, 300));
    }

    @Test
    void squareStaysSquareAtEveryHandleAndAgainstTheScreenBoundary() {
        Bounds icon = new Bounds(50, 0, 28, 28);
        Limits square = new Limits(16, 96, 16, 96, true);
        for (double x : new double[]{50, 64, 78}) {
            for (double y : new double[]{0, 14, 28}) {
                if (x == 64 && y == 14) continue;
                var handle = HudDrag.hit(icon, x, y, true);
                Bounds result = handle.at(x + 12, y + 25, square, 400, 300);
                assertEquals(result.width(), result.height());
                assertTrue(result.top() >= 0 && result.left() >= 0);
                assertTrue(result.width() >= 16 && result.width() <= 96);
            }
        }
        assertEquals(new Bounds(50, 0, 48, 48),
                HudDrag.hit(icon, 78, 14, true).at(98, 14, square, 400, 300));
    }
}
