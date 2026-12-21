package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings page owns its background on both loaders. The modal owns the dim, panel and controls. */
final class SettingsLayerBoundaryTest {
    private static final String HOST = SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/SettingsLayerScreen.java");
    private static final String RENDERER =
            SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaSettingsLayerRenderer.java");

    @Test
    void replacementScreenDrawsTheWholeParentOnlyInTheBackgroundPhase() throws Exception {
        String host = read(HOST);
        String background = methodBody(host, "public void renderBackground(GuiGraphics");
        String replacement = methodBody(background, "if (drawParent)");
        assertTrue(replacement.contains("parent.renderWithTooltipAndSubtitles(graphics, Integer.MAX_VALUE, Integer.MAX_VALUE"),
                "Fabric needs both the parent background and its controls, with pointer focus on the modal");
        assertFalse(background.replace(replacement, "").contains("parent.render"),
                "NeoForge already rendered the page on the layer stack");
        assertFalse(methodBody(host, "public void render(GuiGraphics").contains("parent.render"),
                "the modal content must occupy a separate stratum");
    }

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
    void modalLeavesThePanoramaAndSingleBlurToTheParent() throws Exception {
        String host = read(HOST);
        assertFalse(host.contains("super.renderBackground("));
        assertFalse(host.contains("renderBlurredBackground("));
        String renderer = read(RENDERER);
        assertFalse(renderer.contains("parent.render"));
        assertFalse(renderer.contains("renderBackground("));
        assertFalse(renderer.contains("renderWithTooltipAndSubtitles("));
    }

    @Test
    void layerDrawsDimThenContentThenControls() throws Exception {
        String render = methodBody(read(HOST), "public void render(GuiGraphics");

        int refresh = render.indexOf("renderer.refresh(");
        int dim = render.indexOf("graphics.fill(");
        int content = render.indexOf("renderer.render(");
        int controls = render.indexOf("renderer.renderWidget(");

        assertTrue(refresh >= 0, "the description is re-read before drawing");
        assertTrue(dim >= 0, "the page below is dimmed");
        assertTrue(content >= 0, "the panel is drawn");
        assertTrue(controls >= 0, "the controls are drawn");
        assertTrue(dim < content, "the dim goes under the panel, not over it");
        assertTrue(content < controls, "controls are drawn last, above the panel content");
        assertTrue(refresh < dim, "state is read before anything is drawn from it");
    }

    @Test
    void formClippingAppliesToWidgetInputAndHover() throws Exception {
        String host = read(HOST);
        String renderer = read(RENDERER);
        String group = read(SharedSources.layerString(
                "src/main/java/com/rheinmetal/tianshu/mc/ui/settings/SettingsVerticalSliderGroup.java"));

        String hitTest = methodBody(host, "getChildAt(double");
        assertTrue(hitTest.contains("renderer.acceptsPointer(child, mouseX, mouseY)"));
        assertTrue(methodBody(renderer, "boolean acceptsPointer(").contains("formViewport.containsPoint("));
        assertTrue(methodBody(renderer, "void renderWidget(").contains("graphics.enableScissor(formViewport.left()"));

        String wheel = methodBody(host, "public boolean mouseScrolled(");
        int widget = wheel.indexOf("super.mouseScrolled(");
        int form = wheel.indexOf("renderer.mouseScrolled(");
        assertTrue(widget >= 0 && widget < form, "the visible widget gets the wheel before the enclosing form");
        assertFalse(methodBody(renderer, "boolean mouseScrolled(").contains("sliderGroup"),
                "a second slider dispatch would bypass the screen's hit test");
        assertTrue(methodBody(group, "private void updateTooltip(").contains("isHovered()"),
                "vanilla computes hover using the active scissor");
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

    @Test
    void replacedPageResolvesDeferredOutlinesBeforeTheOverlayStratum() throws Exception {
        String host = read(HOST);
        String background = methodBody(host, "public void renderBackground(GuiGraphics");
        int page = background.indexOf("parent.renderWithTooltipAndSubtitles(");
        int deferred = background.indexOf("graphics.renderDeferredElements()");
        int stratum = background.indexOf("graphics.nextStratum()");

        assertTrue(page >= 0, "the replaced page is drawn in the background phase");
        assertTrue(deferred > page, "the page's deferred outlines are resolved after it draws");
        assertTrue(stratum > deferred, "the overlay starts in a later stratum than the page's deferred outlines");
        assertTrue(host.indexOf("graphics.nextStratum()")
                        < host.indexOf("graphics.fill(0, 0, width, height, DIM_COLOR)"),
                "the dim, panel and controls share the overlay stratum");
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
