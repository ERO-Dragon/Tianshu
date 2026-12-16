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
        String background = methodBody(host, "public void extractBackground(GuiGraphicsExtractor");
        // 26.4 removed the coordinate arguments: the parent is drawn with no mouse instead, which is the same
        // statement — its controls are not under the pointer while the modal is open.
        assertTrue(background.contains("extractWithoutMouse(")
                        && background.contains("parent.extractRenderStateWithTooltipAndSubtitles(graphics)"),
                "the parent draws its background and controls with pointer focus on the modal");
        assertTrue(methodBody(host, "protected void init()").contains("parent.resize(width, height)"),
                "the parent follows window resizes while the modal is active");
        assertFalse(methodBody(host, "public void extractRenderState(GuiGraphicsExtractor").contains("parent.extractRenderState"),
                "the modal content must occupy a separate stratum");
    }

    @Test
    void selectionPanelOwnsThePointerWhileThePageStillDraws() throws Exception {
        String source = read(SharedSources.layerString(
                "src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String render = methodBody(source, "public void extractRenderState(GuiGraphicsExtractor");
        int page = render.indexOf("extractWithoutMouse(() -> extractPage(");
        assertTrue(page >= 0 && render.indexOf("selectionPanel.render(") > page,
                "draw the underlying page without the pointer before drawing the active selection");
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
    void rejectedOpenReleasesTheLayer() throws Exception {
        String open = methodBody(read(HOST), "public static void open(SettingsLayerModel");
        assertTrue(methodBody(open, "if (!(client.gui.screen() instanceof TianshuSettingsScreen").contains("layer.onClosed().run()"),
                "the settings page might already have closed");
        assertTrue(methodBody(open, "if (client.gui.screen() != modal)").contains("modal.finishLayer()"),
                "a cancelled screen transition has no removal callback");
    }

    @Test
    void closeHookRunsExactlyOnce() throws Exception {
        String finish = methodBody(read(HOST), "private void finishLayer()");

        assertTrue(finish.contains("if (closed)"), "a second close is ignored");
        assertTrue(finish.contains("closed = true"), "closing marks the layer as finished");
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
