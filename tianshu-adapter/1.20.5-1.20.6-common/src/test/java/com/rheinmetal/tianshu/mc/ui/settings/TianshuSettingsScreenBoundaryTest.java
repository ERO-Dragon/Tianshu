package com.rheinmetal.tianshu.mc.ui.settings;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TianshuSettingsScreenBoundaryTest {
    @Test
    void everyScreenOwnsFreshSettingsSessions() throws Exception {
        String module = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsModule.java");
        String createScreen = methodBody(module, "public Screen createScreen(Screen returnScreen)");

        assertTrue(createScreen.contains("new SettingsSessionRegistry(logs)"));
        assertTrue(createScreen.contains("new SettingsCoordinator("));
        assertTrue(createScreen.contains("new GlobalDebugSettingsSession(globalDebugSettings)"));
        assertTrue(createScreen.contains("sessions.register(debugSession)"));
        assertFalse(module.contains("private final SettingsCoordinator coordinator"));
    }

    @Test
    void globalDebugToggleLivesInTheFixedBottomActionArea() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String actions = methodBody(screen, "private void addBottomActions");

        assertTrue(actions.contains("debugSession.toggle()"));
        assertTrue(actions.contains("debugLabel()"));
        assertTrue(actions.contains("width - margin - debugWidth"));
        assertFalse(actions.contains("diagnosticsEnabled"));
    }

    @Test
    void asynchronousRefreshReturnsThroughMinecraftSchedulerAndCoalesces() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String refresh = methodBody(screen, "public void requestRebuildCurrentPage()");

        assertTrue(refresh.contains("if (rebuildQueued)"));
        assertTrue(refresh.contains("Minecraft.getInstance().execute("));
        assertTrue(refresh.contains("Minecraft.getInstance().screen == this"));
        assertFalse(refresh.contains(".join()"));
        assertFalse(refresh.contains("Thread.sleep"));
    }

    @Test
    void selectionPanelConsumesBackgroundKeyboardInput() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String keyPressed = methodBody(screen, "public boolean keyPressed");
        String charTyped = methodBody(screen, "public boolean charTyped");

        assertTrue(keyPressed.contains("if (selectionPanel != null)"));
        assertTrue(keyPressed.contains("return true"));
        assertTrue(charTyped.contains("if (selectionPanel != null)"));
        assertTrue(charTyped.contains("return true"));
    }

    @Test
    void selectionPanelAndNestedScrollRegionsOwnPointerInput() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String mouseClicked = methodBody(screen, "public boolean mouseClicked");
        String mouseScrolled = methodBody(screen, "public boolean mouseScrolled");

        assertTrue(mouseClicked.contains("button == GLFW.GLFW_MOUSE_BUTTON_LEFT"));
        assertTrue(mouseClicked.indexOf("selectionPanel.mouseClicked") < mouseClicked.indexOf("dispatchPanelAwareClick"));
        String dispatch = methodBody(screen, "private boolean dispatchPanelAwareClick");
        assertTrue(dispatch.contains("super.mouseClicked"));
        assertTrue(dispatch.contains("contentViewportContains"));
        assertTrue(mouseScrolled.contains("if (selectionPanel != null)"));
        assertTrue(mouseScrolled.contains("rightPanelScrollRegions"));
        assertTrue(mouseScrolled.indexOf("rightPanelScrollRegions") < mouseScrolled.indexOf("rightPanelScroll.canScroll()"));
        // Scrolling must coalesce through the existing queue: a high-resolution wheel delivers several
        // events per frame, and rebuilding the whole page per notch was the one place the screen dropped frames.
        assertTrue(mouseScrolled.contains("requestRebuildCurrentPage()"));
        assertFalse(mouseScrolled.contains("rebuildCurrentPage();"));
    }

    @Test
    void rightPanelWidgetsAreClippedAndOnlyReceiveClicksInsideTheirViewport() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String render = methodBody(screen, "private void renderPanelWidgets");
        String hitTesting = methodBody(screen, "private boolean dispatchPanelAwareClick");

        assertTrue(render.contains("enableScissor"));
        assertTrue(render.contains("disableScissor"));
        assertTrue(hitTesting.contains("withPanelWidgetsHidden"));
    }

    @Test
    void screenAndRendererDoNotPerformBlockingOrFileWork() throws Exception {
        String screen = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/TianshuSettingsScreen.java");
        String renderer = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaModuleSettingsRenderer.java");

        for (String source : java.util.List.of(screen, renderer)) {
            assertFalse(source.contains("Files."));
            assertFalse(source.contains("Thread.sleep"));
            assertFalse(source.contains(".join()"));
        }
        assertTrue(screen.contains("catch (RuntimeException exception)"));
        assertTrue(screen.contains("tianshu.gui.settings.status.module_unavailable"));
    }

    /**
     * A control whose enable predicate throws must be disabled, not enabled.
     *
     * <p>The page outlives the module for a moment — at logout the services go before the screen — and a predicate
     * that asks one of them throws. Failing open there lit buttons whose action had nothing left to act on.</p>
     */
    @Test
    void aControlWhoseEnablePredicateThrowsIsDisabledAndReported() throws Exception {
        String renderer = read("../1.20.5-1.20.6-common/src/main/java/com/rheinmetal/tianshu/mc/ui/settings/VanillaModuleSettingsRenderer.java");
        String enabled = methodBody(renderer, "private boolean enabled(BooleanSupplier supplier)");

        int caught = enabled.indexOf("catch (RuntimeException");
        assertTrue(caught > 0, "the enable helper must contain the predicate failure");
        assertTrue(enabled.substring(caught).contains("return false;"), "a predicate that threw leaves the control off");
        assertFalse(enabled.substring(caught).contains("return true;"), "a predicate that threw must not enable the control");
        assertTrue(enabled.contains("predicateFailureReported"), "the failure is reported once per page");
        assertTrue(enabled.contains("SignalFailures.report("), "the failure reaches the diagnostics");

        // Every enable question goes through the helper; the fail-open helper stays for visibility only.
        assertFalse(renderer.contains(".enabled(), true)"), "enable predicates must not fall back to true");
        assertTrue(renderer.contains("enabled(() -> action.enabled()"), "list buttons must use the same enable check");
        assertTrue(renderer.contains(".visible(), true)"), "an unreadable visibility still shows the row");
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
