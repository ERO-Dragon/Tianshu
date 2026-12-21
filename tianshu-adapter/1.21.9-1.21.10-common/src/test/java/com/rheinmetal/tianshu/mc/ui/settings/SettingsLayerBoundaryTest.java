package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The layer window owns only what is above the page.
 *
 * <p>NeoForge's GUI layer stack draws the lower layers first and the current screen last, so a layer that
 * rendered the page underneath it would paint that page's text on top of its own panel — the defect this
 * test locks down. The page's dimming and the panel are drawn here; the page itself is not.
 */
final class SettingsLayerBoundaryTest {
    private static final String HOST = SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/SettingsLayerScreen.java");
    private static final String RENDERER =
            SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaSettingsLayerRenderer.java");

    /**
     * The page below is drawn here only when the loader has no layer stack to draw it.
     *
     * <p>Where the page sits relative to the panel is decided by the order of the two draws, because 1.21.6 collects
     * the GUI into ordered render states and draws them with no depth buffer: the page is submitted first, so the
     * panel covers it. A depth clear between the two would now do nothing at all.</p>
     */
    @Test
    void layerDrawsThePageBelowOnlyWhenThereIsNoLayerStack() throws Exception {
        String host = read(HOST);
        assertTrue(host.contains("if (drawParent)"), "the decision is a flag, not two render paths");
        assertTrue(methodBody(host, "public void render(GuiGraphics").contains("parent.render("),
                "the flag's branch is what draws the page");

        String render = methodBody(host, "public void render(GuiGraphics");
        assertTrue(render.contains("parent.render(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE"));
        assertTrue(render.indexOf("parent.render(") < render.indexOf("graphics.fill("),
                "the page is submitted before the dim and the panel, which is what puts them on top of it");
        assertTrue(render.indexOf("parent.render(") < render.indexOf("graphics.nextStratum()"),
                "the overlay starts after the replaced page's GUI states");
        assertTrue(render.indexOf("parent.render(") < render.indexOf("graphics.renderDeferredElements()"),
                "the replaced page's deferred outlines are resolved before the overlay");
        assertTrue(render.indexOf("graphics.renderDeferredElements()") < render.indexOf("graphics.nextStratum()"),
                "the deferred page outlines stay below the overlay stratum");
        assertTrue(render.indexOf("graphics.nextStratum()") < render.indexOf("graphics.fill("),
                "the dim, panel and controls share the overlay stratum");
        assertFalse(render.contains("GL_DEPTH_BUFFER_BIT"),
                "1.21.6 draws the GUI without a depth buffer, so clearing depth between the two draws is dead code");

        for (String path : List.of(RENDERER)) {
            String source = read(path);
            assertFalse(source.contains("parent.render("), () -> "page redrawn by " + path);
            assertFalse(source.contains(".renderWithTooltip("), () -> "page redrawn by " + path);
            assertFalse(source.contains("renderBackground("), () -> "page background redrawn by " + path);
        }
    }
    @Test
    void layerDrawsDimThenContentThenControls() throws Exception {
        String render = methodBody(read(HOST), "public void render(GuiGraphics");

        int refresh = render.indexOf("renderer.refresh(");
        int dim = render.indexOf("graphics.fill(");
        int content = render.indexOf("renderer.render(");
        int controls = render.indexOf("for (GuiEventListener child : children())");

        assertTrue(refresh >= 0, "the description is re-read before drawing");
        assertTrue(dim >= 0, "the page below is dimmed");
        assertTrue(content >= 0, "the panel is drawn");
        assertTrue(controls >= 0, "the controls are drawn");
        assertTrue(dim < content, "the dim goes under the panel, not over it");
        assertTrue(content < controls, "controls are drawn last, above the panel content");
        assertTrue(refresh < dim, "state is read before anything is drawn from it");
    }

    @Test
    void nestedSelectionPanelStartsAfterTheLayerOutlinesAreResolved() throws Exception {
        String render = methodBody(read(HOST), "public void render(GuiGraphics");

        int controls = render.indexOf("for (GuiEventListener child : children())");
        int lastControlDraw = render.indexOf("renderer.renderWidget(", controls);
        int outlineFlush = render.indexOf("graphics.renderDeferredElements()", lastControlDraw);
        int selectionPanel = render.indexOf("selectionPanel.render(", outlineFlush);

        assertTrue(controls >= 0, "the second-level controls are drawn before the nested panel");
        assertTrue(lastControlDraw > controls, "the controls loop draws the second-level widgets");
        assertTrue(outlineFlush > lastControlDraw,
                "second-level outlines are resolved after the controls have submitted their drawing");
        assertTrue(selectionPanel > outlineFlush,
                "the third-level panel begins only after the second-level outlines are resolved");

        String nestedPanelBlock = methodBody(render, "if (selectionPanel != null)");
        assertTrue(nestedPanelBlock.indexOf("graphics.renderDeferredElements()")
                        < nestedPanelBlock.indexOf("selectionPanel.render("),
                "when open, the nested panel flushes the underlying layer outlines before drawing");
    }

    /**
     * Exactly one of the two screens blurs, and the flag that says who draws the page also says who blurs it.
     *
     * <p>1.21.10 allows one blur per frame. Under a layer stack the page below renders its own background, so this
     * screen has to stay out of it; where this screen draws the page, {@code render} paints no background and this
     * screen is the only one that can blur. Getting the pair backwards is a crash either way — no blur, or two.</p>
     */
    @Test
    void selectionPanelsOwnThePointerWhileThePageAndLayerStillDraw() throws Exception {
        String page = read(SharedSources.layerString(
                "src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String pageRender = methodBody(page, "public void render(GuiGraphics");
        int pageBehind = pageRender.indexOf("clearPointerFocus(contentMouseX, contentMouseY)");
        assertTrue(pageBehind >= 0 && pageRender.indexOf("selectionPanel.render(") > pageBehind,
                "draw the underlying page without the pointer before drawing the active selection");

        String layerRender = methodBody(read(HOST), "public void render(GuiGraphics");
        int controlsBehind = layerRender.indexOf("int contentX = selectionPanel == null ? mouseX : Integer.MIN_VALUE");
        assertTrue(controlsBehind >= 0 && layerRender.indexOf("selectionPanel.render(") > controlsBehind,
                "the layer's option picker also owns the pointer");
    }

    @Test
    void exactlyOneOfTheTwoScreensBlurs() throws Exception {
        String host = read(HOST);
        assertTrue(host.contains("protected void renderBlurredBackground(GuiGraphics graphics)"),
                "the layer decides whether it blurs at all");
        String body = methodBody(host, "protected void renderBlurredBackground(GuiGraphics graphics)");
        assertTrue(body.contains("if (drawParent)"), "the same flag that draws the page decides the blur");
        assertTrue(body.contains("super.renderBlurredBackground(graphics)"), "the blur happens on the drawing side");
    }

    @Test
    void closingRestoresTheReplacedPageOrPopsTheLayerStack() throws Exception {
        String source = read(HOST);

        assertTrue(source.contains("super.onClose()"), "closing pops the layer instead of replacing screens");
        assertTrue(source.contains("minecraft.setScreen(parent)"), "Fabric must restore the settings page");
        assertTrue(source.contains("requestRebuildCurrentPage()"), "the page is rebuilt after the layer goes");
        assertTrue(source.contains("layer.onClosed().run()"), "the description's close hook runs");
    }

    @Test
    void closeHookRunsExactlyOnce() throws Exception {
        String finish = methodBody(read(HOST), "private void finishLayer()");

        assertTrue(finish.contains("if (closed)"), "a second close is ignored");
        assertTrue(finish.indexOf("closed = true") < finish.indexOf("layer.onClosed().run()"),
                "the guard is raised before the hook can run again");
    }

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        if (start < 0) {
            throw new AssertionError("Missing method: " + signature);
        }
        int opening = source.indexOf('{', start);
        int depth = 0;
        for (int index = opening; index < source.length(); index++) {
            char value = source.charAt(index);
            if (value == '{') {
                depth++;
            }
            if (value == '}' && --depth == 0) {
                return source.substring(opening + 1, index);
            }
        }
        throw new AssertionError("Unclosed method: " + signature);
    }
}
