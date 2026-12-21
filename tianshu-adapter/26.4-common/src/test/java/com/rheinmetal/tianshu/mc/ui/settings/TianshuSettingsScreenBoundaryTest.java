package com.rheinmetal.tianshu.mc.ui.settings;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TianshuSettingsScreenBoundaryTest {
    @Test
    void everyScreenOwnsFreshSettingsSessions() throws Exception {
        String module = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsModule.java"));
        String createScreen = methodBody(module, "public Screen createScreen(Screen returnScreen)");

        assertTrue(createScreen.contains("new SettingsSessionRegistry(logs)"));
        assertTrue(createScreen.contains("new SettingsCoordinator("));
        assertTrue(createScreen.contains("new GlobalDebugSettingsSession(globalDebugSettings)"));
        assertTrue(createScreen.contains("sessions.register(debugSession)"));
        assertFalse(module.contains("private final SettingsCoordinator coordinator"));
    }

    @Test
    void globalDebugToggleLivesInTheFixedBottomActionArea() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String actions = methodBody(screen, "private void addBottomActions");

        assertTrue(actions.contains("debugSession.toggle()"));
        assertTrue(actions.contains("debugLabel()"));
        assertTrue(actions.contains("width - margin - debugWidth"));
        assertFalse(actions.contains("diagnosticsEnabled"));
    }

    @Test
    void asynchronousRefreshReturnsThroughMinecraftSchedulerAndCoalesces() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String refresh = methodBody(screen, "public void requestRebuildCurrentPage()");

        assertTrue(refresh.contains("if (rebuildQueued)"));
        assertTrue(refresh.contains("Minecraft.getInstance().execute("));
        assertTrue(refresh.contains("Minecraft.getInstance().gui.screen() == this"));
        assertFalse(refresh.contains(".join()"));
        assertFalse(refresh.contains("Thread.sleep"));
    }

    @Test
    void selectionPanelConsumesBackgroundKeyboardInput() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String keyPressed = methodBody(screen, "public boolean keyPressed");
        String charTyped = methodBody(screen, "public boolean charTyped");

        assertTrue(keyPressed.contains("if (selectionPanel != null)"));
        assertTrue(keyPressed.contains("return true"));
        assertTrue(charTyped.contains("if (selectionPanel != null)"));
        assertTrue(charTyped.contains("return true"));
    }

    @Test
    void selectionPanelAndNestedScrollRegionsOwnPointerInput() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String mouseClicked = methodBody(screen, "public boolean mouseClicked");
        String mouseScrolled = methodBody(screen, "public boolean mouseScrolled");

        // 26.4 has no GLFW on the class path, and its buttons count from one: the handler asks the shared helper
        // instead of spelling out a numbering that changed under it.
        assertTrue(mouseClicked.contains("UiMouse.isLeft(button)"));
        assertTrue(mouseClicked.indexOf("selectionPanel.mouseClicked") < mouseClicked.indexOf("super.mouseClicked"));
        assertTrue(mouseScrolled.contains("if (selectionPanel != null)"));
        assertTrue(mouseScrolled.contains("rightPanelScrollRegions"));
        assertTrue(mouseScrolled.indexOf("rightPanelScrollRegions") < mouseScrolled.indexOf("rightPanelScroll.canScroll()"));
        // Scrolling must coalesce through the existing queue: a high-resolution wheel delivers several
        // events per frame, and rebuilding the whole page per notch was the one place the screen dropped frames.
        assertTrue(mouseScrolled.contains("requestRebuildCurrentPage()"));
        assertFalse(mouseScrolled.contains("rebuildCurrentPage();"));
    }

    @Test
    void outerPanelExcludesHeaderFooterAndScrollbarAtDifferentSizes() {
        var chrome = new SettingsScreenChrome();
        for (int width : new int[]{320, 427, 854}) {
            var layout = chrome.layout(width, 240);
            var panel = SettingsPanelClip.panel(layout);
            int x = layout.rightX() + layout.rightWidth() / 2;
            int top = layout.viewportTop();
            int bottom = layout.viewportBottom();
            int track = layout.rightX() + layout.rightWidth() - 1 - SettingsScrollbar.WIDTH;

            assertFalse(panel.containsContent(x, top - 0.5));
            assertTrue(panel.containsContent(x, top));
            assertTrue(panel.containsContent(x, bottom - 0.5));
            assertFalse(panel.containsContent(x, bottom));
            assertFalse(panel.containsContent(x, layout.actionsY()));
            assertFalse(panel.containsContent(layout.rightX(), top));
            assertTrue(panel.containsContent(panel.contentRight() - 0.5, top));
            assertFalse(panel.containsContent(panel.contentRight(), top));
            assertTrue(panel.contains(track, top));
            assertFalse(panel.containsContent(track, top));
        }
    }

    @Test
    void nestedListsAreLimitedToTheOuterContentEvenWhenScrolledPartwayOffscreen() {
        var outer = new SettingsPanelClip(10, 20, 200, 120);
        assertEquals(new SettingsPanelClip(10, 20, outer.contentRight(), 60), outer.intersect(0, 0, 220, 60));
        assertEquals(new SettingsPanelClip(50, 90, 150, 120), outer.intersect(50, 90, 100, 80));
        assertNull(outer.intersect(10, 0, 100, 20));
        assertNull(outer.intersect(10, 120, 100, 40));
        assertNull(outer.intersect(outer.contentRight(), 20, 30, 40));
    }

    @Test
    void mainPanelWidgetsUseTheSameClipAsPointerDispatch() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String registration = methodBody(screen, "public void addSettingsWidget");
        // 26.4 splits the page body out of extractRenderState into extractPage.
        String render = methodBody(screen, "private void extractPage(GuiGraphicsExtractor");
        String region = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/SettingsPanelClip.java"));
        String clip = methodBody(region, "void renderWidgets(GuiGraphicsExtractor");
        String hit = methodBody(screen, "public Optional<GuiEventListener> getChildAt");

        assertTrue(methodBody(screen, "public void rebuildCurrentPage()").contains("panelWidgets.clear()"));
        assertTrue(registration.contains("panelWidgets.add(widget)"));
        assertTrue(registration.contains("addWidget(widget)"));
        assertFalse(registration.contains("addRenderableWidget("));
        assertTrue(render.contains("panelViewport.renderWidgets(guiGraphics, panelWidgets)"));
        assertTrue(render.contains("visible.renderWidgets(guiGraphics, region.widgets())"));
        int start = clip.indexOf("enableScissor(left, top, contentRight(), bottom)");
        int draw = clip.indexOf("widget.extractRenderState(");
        assertTrue(start >= 0 && draw > start && clip.indexOf("disableScissor()") > draw);
        assertTrue(hit.contains("panelViewport.containsContent(mouseX, mouseY)"));
        assertTrue(hit.contains("!panelWidgets.contains(child)"));
    }

    @Test
    void screenAndRendererDoNotPerformBlockingOrFileWork() throws Exception {
        String screen = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java"));
        String renderer = read(SharedSources.layerString("src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaModuleSettingsRenderer.java"));

        for (String source : java.util.List.of(screen, renderer)) {
            assertFalse(source.contains("Files."));
            assertFalse(source.contains("Thread.sleep"));
            assertFalse(source.contains(".join()"));
        }
        assertTrue(screen.contains("catch (RuntimeException exception)"));
        assertTrue(screen.contains("tianshu.gui.settings.status.module_unavailable"));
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
            if (value == '{') depth++;
            if (value == '}' && --depth == 0) {
                return source.substring(opening + 1, index);
            }
        }
        throw new AssertionError("Unclosed method: " + signature);
    }
}
