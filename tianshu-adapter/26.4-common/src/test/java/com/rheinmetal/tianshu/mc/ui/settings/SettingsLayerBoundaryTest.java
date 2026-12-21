package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings page owns its background on both loaders. The layer owns the dim, panel and controls. */
final class SettingsLayerBoundaryTest {
    private static final String HOST = SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/SettingsLayerScreen.java");
    private static final String RENDERER =
            SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaSettingsLayerRenderer.java");

    @Test
    void replacementScreenDrawsTheWholeParentOnlyInTheBackgroundPhase() throws Exception {
        String host = read(HOST);
        String background = methodBody(host, "public void extractBackground(GuiGraphicsExtractor");
        assertTrue(background.contains("graphics.extractWithoutMouse("),
                "the parent is extracted without the pointer, so its controls stay unfocused behind the layer");
        assertTrue(background.contains("parent.extractRenderStateWithTooltipAndSubtitles(graphics)"),
                "the parent draws its background and controls in the background phase");
        assertTrue(methodBody(host, "protected void init()").contains("parent.resize(width, height)"),
                "the parent follows window resizes while the modal is active");
        assertFalse(methodBody(host, "public void extractRenderState(GuiGraphicsExtractor").contains("parent.extractRenderState"),
                "the modal content must occupy a separate stratum");
    }

    @Test
    void selectionPanelsOwnThePointerWhileThePageAndLayerStillDraw() throws Exception {
        String page = read(SharedSources.layerString(
                "src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String pageRender = methodBody(page, "public void extractRenderState(GuiGraphicsExtractor");
        int pageBehind = pageRender.indexOf("extractWithoutMouse(() -> extractPage(");
        assertTrue(pageBehind >= 0 && pageRender.indexOf("selectionPanel.render(") > pageBehind,
                "draw the underlying page without the pointer before drawing the active selection");

        String layerRender = methodBody(read(HOST), "public void extractRenderState(GuiGraphicsExtractor");
        int controlsBehind = layerRender.indexOf("graphics.extractWithoutMouse(controls)");
        assertTrue(controlsBehind >= 0 && layerRender.indexOf("selectionPanel.render(") > controlsBehind,
                "the layer's option picker also owns the pointer");
    }

    @Test
    void modalLeavesThePanoramaAndSingleBlurToTheParent() throws Exception {
        String host = read(HOST);
        assertFalse(host.contains("super.extractBackground("));
        assertFalse(host.contains("extractBlurredBackground("));
        String renderer = read(RENDERER);
        assertFalse(renderer.contains("parent.extractRenderState"));
        assertFalse(renderer.contains("extractBackground("));
        assertFalse(renderer.contains("extractRenderStateWithTooltipAndSubtitles("));
    }

    @Test
    void layerDrawsDimThenContentThenControls() throws Exception {
        String render = methodBody(read(HOST), "public void extractRenderState(GuiGraphicsExtractor");

        int refresh = render.indexOf("renderer.refresh(");
        int dim = render.indexOf("graphics.fill(");
        int content = render.indexOf("renderer.render(");
        int controls = render.indexOf("super.extractRenderState(");

        assertTrue(refresh >= 0, "the description is re-read before drawing");
        assertTrue(dim >= 0, "the page below is dimmed");
        assertTrue(content >= 0, "the panel is drawn");
        assertTrue(controls >= 0, "the controls are drawn");
        assertTrue(dim < content, "the dim goes under the panel, not over it");
        assertTrue(content < controls, "controls are drawn last, above the panel content");
        assertTrue(refresh < dim, "state is read before anything is drawn from it");
    }

    @Test
    void closingRestoresTheSamePageOnlyIfTheModalIsStillActive() throws Exception {
        String source = read(HOST);
        String close = methodBody(source, "public void onClose()");
        String restore = methodBody(close, "if (minecraft.gui.screen() == this)");
        assertTrue(restore.contains("minecraft.gui.setScreen(parent)"), "return to the original settings session");
        assertTrue(close.contains("finishLayer()") && close.indexOf("finishLayer()") < close.indexOf("minecraft.gui.screen()"),
                "the close hook can open a different screen");
        assertTrue(methodBody(source, "public void removed()").contains("finishLayer()"),
                "replacing the modal externally must also finish it");
    }

    @Test
    void closingALayerRestoresThePageBelow() throws Exception {
        String restore = methodBody(methodBody(read(HOST), "public void onClose()"),
                "if (minecraft.gui.screen() == this)");
        assertTrue(restore.contains("super.onClose()"),
                "a stacked layer pops back to the page instead of replacing it");
        assertTrue(restore.contains("if (pushLayer == null)") && restore.contains("minecraft.gui.setScreen(parent)"),
                "a loader without a screen stack draws the page underneath and restores it on close");
    }

    @Test
    void browsingFilesSuspendsTheLayerUntilTheBrowserReturnsOrIsDisplaced() throws Exception {
        String host = read(HOST);
        String open = methodBody(host, "public void openFileBrowser(");
        assertTrue(methodBody(open, "if (pushLayer != null)").contains("browser.openOnStack(pushLayer)"),
                "setScreen would clear the entire NeoForge stack");
        int suspend = open.indexOf("openingChild = true");
        int replace = open.indexOf("browser.openReplacing(this::finishLayer)");
        assertTrue(suspend >= 0 && suspend < replace && replace < open.indexOf("openingChild = false"),
                "the replacement browser owns the close hook during the transition");
        assertTrue(methodBody(methodBody(host, "public void removed()"), "if (!openingChild)").contains("finishLayer()"),
                "opening a file browser must keep the form and its import controller alive");

        String browser = read(SharedSources.layerString(
                "src/main/java/com/rheinmetal/tianshu/mc/ui/FileBrowserScreen.java"));
        String finish = methodBody(browser, "private void finish(");
        assertTrue(methodBody(finish, "if (stacked)").contains("super.onClose()"));
        int restore = finish.indexOf("minecraft.gui.setScreen(previous)");
        assertTrue(restore >= 0 && restore < finish.indexOf("onResult.accept(answer)"),
                "return to the original form before delivering a choice or cancellation");
        String removed = methodBody(browser, "public void removed()");
        assertTrue(methodBody(removed, "if (!finished)").contains("abandon()")
                        && methodBody(browser, "private void abandon()").contains("onAbandoned.run()"),
                "a third screen displacing the browser must release a suspended form");
        assertFalse(removed.contains("setScreen("), "an external transition owns its destination");
    }

    @Test
    void closeHookRunsExactlyOnce() throws Exception {
        String finish = methodBody(read(HOST), "private void finishLayer()");

        assertTrue(finish.contains("if (closed)"), "a second close is ignored");
        assertTrue(finish.contains("closed = true"), "closing marks the layer as finished");
        assertTrue(finish.indexOf("closed = true") < finish.indexOf("layer.onClosed().run()"),
                "the guard is raised before the hook can run again");
    }

    @Test
    void replacedPageExtractsDeferredOutlinesBeforeTheOverlayStratum() throws Exception {
        String host = read(HOST);
        String background = methodBody(host, "public void extractBackground(GuiGraphicsExtractor");
        int page = background.indexOf("parent.extractRenderStateWithTooltipAndSubtitles(");
        int deferred = background.indexOf("graphics.extractDeferredElements()");
        int stratum = background.indexOf("graphics.nextStratum()");

        assertTrue(page >= 0, "the replaced page is extracted in the background phase");
        assertTrue(deferred > page, "the page's deferred outlines are resolved after it extracts");
        assertTrue(stratum > deferred, "the overlay starts in a later stratum than the page's deferred outlines");
        assertTrue(host.indexOf("graphics.nextStratum()")
                        < host.indexOf("graphics.fill(0, 0, width, height, DIM_COLOR)"),
                "the dim, panel and controls share the overlay stratum");
    }

    @Test
    void nestedSelectionPanelStartsAfterTheLayerOutlinesAreResolved() throws Exception {
        String render = methodBody(read(HOST), "public void extractRenderState(GuiGraphicsExtractor");

        int controls = render.indexOf("for (GuiEventListener child : children())");
        int lastControlDraw = render.indexOf("renderer.extractWidgetState(", controls);
        int outlineFlush = render.indexOf("graphics.extractDeferredElements()", lastControlDraw);
        int selectionPanel = render.indexOf("selectionPanel.render(", outlineFlush);

        assertTrue(controls >= 0, "the second-level controls are extracted before the nested panel");
        assertTrue(lastControlDraw > controls, "the controls loop extracts the second-level widgets");
        assertTrue(outlineFlush > lastControlDraw,
                "second-level outlines are resolved after the controls have submitted their drawing");
        assertTrue(selectionPanel > outlineFlush,
                "the third-level panel begins only after the second-level outlines are resolved");

        int flush = render.indexOf("graphics.extractDeferredElements()");
        int panel = render.indexOf("selectionPanel.render(", flush);
        assertTrue(flush > 0 && panel > flush,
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
