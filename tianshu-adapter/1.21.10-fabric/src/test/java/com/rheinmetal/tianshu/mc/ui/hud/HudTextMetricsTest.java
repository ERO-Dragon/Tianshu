package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.ScalableTextSurface;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class HudTextMetricsTest {
    private final HudSurfaceRenderer renderer = new HudSurfaceRenderer(DiagnosticSink.NOOP);
    private float advance = 3.5F;
    // 21.10 replaced the (id -> glyph) function with a two-method provider. The constructor only stores it; every
    // measurement in these tests goes through the splitter below.
    private final Font font = new Font(new Font.Provider() {
        @Override
        public net.minecraft.client.gui.GlyphSource glyphs(net.minecraft.network.chat.FontDescription description) {
            throw new UnsupportedOperationException("the test measures through the splitter");
        }

        @Override
        public net.minecraft.client.gui.font.glyphs.EffectGlyph effect() {
            throw new UnsupportedOperationException("the test measures through the splitter");
        }
    }) {
        private final StringSplitter metrics = new StringSplitter((codePoint, style) -> advance);

        @Override
        public StringSplitter getSplitter() {
            return metrics;
        }
    };

    @Test
    void scalesTheFractionalFontAdvanceBeforeRoundingForLegacyLayouts() {
        renderer.bind(null, font, null, 2);
        ScalableTextSurface text = renderer;
        assertEquals(11, text.textWidth("abc"));
        for (float scale : new float[]{0.75F, 1F, 1.25F, 1.75F}) {
            assertEquals(10.5F * scale, text.textWidth("abc", scale));
            assertEquals(font.lineHeight * scale, text.lineHeight(scale));
        }
        for (float scale : new float[]{0F, -1F, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertEquals(10.5F, text.textWidth("abc", scale));
            assertEquals((float) font.lineHeight, text.lineHeight(scale));
        }
    }

    @Test
    void layoutsStayReusableUntilReloadFontReplacementOrGuiScaleChange() {
        renderer.bind(null, font, null, 2);
        long before = renderer.textMetricsRevision();
        assertEquals(7F, renderer.textWidth("ab", 1F));
        renderer.bind(null, font, null, 2);
        assertEquals(before, renderer.textMetricsRevision());

        advance = 5F;
        renderer.resetCaches();
        assertNotEquals(before, renderer.textMetricsRevision());
        assertEquals(10F, renderer.textWidth("ab", 1F));
        long reloaded = renderer.textMetricsRevision();
        renderer.bind(null, font, null, 3);
        assertNotEquals(reloaded, renderer.textMetricsRevision());
        long resized = renderer.textMetricsRevision();
        renderer.bind(null, null, null, 3);
        assertNotEquals(resized, renderer.textMetricsRevision());
        assertEquals(0F, renderer.textWidth("ab", 1F));
    }
}
