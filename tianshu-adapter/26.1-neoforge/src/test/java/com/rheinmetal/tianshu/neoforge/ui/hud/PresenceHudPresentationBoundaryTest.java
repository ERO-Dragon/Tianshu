package com.rheinmetal.tianshu.neoforge.ui.hud;

import com.rheinmetal.tianshu.mc.SharedSources;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.rheinmetal.tianshu.mc.ui.hud.HudAnchorEditorScreen;
import com.rheinmetal.tianshu.mc.ui.hud.HudSurfaceRenderer;

/**
 * Guardrails for the split between the platform's drawing and the feature's presentation.
 *
 * <p>They read source files because the properties they protect are structural: which side owns render state, which
 * side owns a screen, and that no feature ever reaches for OpenGL directly.</p>
 */
final class PresenceHudPresentationBoundaryTest {
    private static final Path ANCHOR_SCREEN =
            SharedSources.layer("src/main/java/com/rheinmetal/tianshu/mc/ui/hud/HudAnchorEditorScreen.java");
    private static final Path SURFACE =
            SharedSources.layer("src/main/java/com/rheinmetal/tianshu/mc/ui/hud/HudSurfaceRenderer.java");
    private static final Path PRESENCE_ICON =
            Path.of("../../../Tianshu-presence/tianshu-presence/src/main/java/com/rheinmetal/tianshu/presence/hud/PresenceIconElementRenderer.java");

    private static String read(Path path) throws Exception {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Test
    void anchorEditorUsesATransparentCanvasWithoutVanillaBlur() throws Exception {
        String source = read(ANCHOR_SCREEN);

        assertTrue(source.contains("graphics.fill(0, 0, width, height,"));
        assertFalse(source.contains("renderTransparentBackground("));
        assertFalse(source.contains("drawGrid("));
        assertFalse(source.contains("renderBackground(graphics"));
    }

    @Test
    void anchorEditorDoesNotRenderVanillaScreenAfterItsCanvas() throws Exception {
        String source = read(ANCHOR_SCREEN);

        assertFalse(source.contains("super.render(graphics"));
        assertTrue(source.contains("for (GuiEventListener child : children())"));
        assertTrue(source.contains("view.resolve("), "the preview must come from the feature's resolver");
    }

    @Test
    void presenceSettingsExposePositionOnlyThroughTheEditor() throws Exception {
        String source = read(
                Path.of("../../../Tianshu-presence/tianshu-presence/src/main/java/com/rheinmetal/tianshu/presence/settings/PresenceSettingsRegistrySource.java")
        );

        assertTrue(source.contains("presence.hud.edit_position"));
        assertFalse(source.contains("presence.hud.position_x"));
        assertFalse(source.contains("presence.hud.position_y"));
        assertTrue(source.contains("HudAnchorEditor"), "the editor is a platform port, not a module screen");
    }

    @Test
    void theSurfaceOwnsGuiDepthAndColorState() throws Exception {
        String surface = read(SURFACE);

        // 1.21.6 draws the GUI without a depth buffer and carries blend state on the pipeline, so there is no global
        // render state left for the surface to set: it must own the picture through the pipeline and the blit colour
        // instead of reaching past them.
        assertFalse(surface.contains("GlStateManager"),
                "the surface must not set display state the pipeline already declares");
        assertFalse(surface.contains("RenderSystem.setShaderColor"),
                "opacity travels with the blit, not with a global shader colour");
        assertTrue(surface.contains("opacity("), "the layer's alpha reaches the blit as its colour");
        assertTrue(surface.contains("DepthStencilState") || read(
                        SharedSources.layer("src/main/java/com/rheinmetal/tianshu/mc/ui/hud/HudShaderPrograms.java"))
                        .contains("withDepthStencilState(Optional.empty())"),
                "the layer composites without depth, as a pipeline state rather than a global one");
        assertFalse(surface.contains("RenderSystem.setShader("),
                "a pipeline is declared, so no program is bound here");
        assertFalse(surface.contains("presence"), "the platform's surface names no feature");
    }

    @Test
    void theSurfaceReportsAnUndrawableProgramWithoutNamingUniforms() throws Exception {
        String surface = read(SURFACE);

        // 1.21.5 has no program to bind: the layer reports itself once instead of retrying a draw it cannot make.
        assertTrue(surface.contains("unavailablePrograms.add(declaration)"),
                "a declared layer this line cannot draw is reported once, not retried every frame");
        assertFalse(surface.contains("\"Intensity\""), "the platform must not hard-code a feature uniform");
        assertFalse(surface.contains("\"Morph\""), "the platform must not hard-code a feature uniform");
    }

    @Test
    void theFeatureDrawsOnlyThroughTheSurface() throws Exception {
        String icon = read(PRESENCE_ICON);

        assertTrue(icon.contains("surface.shaderRect("));
        assertFalse(icon.contains("renderFluidCore"));
        assertFalse(icon.contains("renderLoading"));
        assertFalse(icon.contains("PresenceHudShapes"), "the icon's shapes live in the shader, not in Java");
        assertFalse(icon.contains("RenderSystem"));
        assertFalse(icon.contains("net.minecraft"), "a feature composes the HUD, the platform produces pixels");
    }

    @Test
    void shaderProgramsComeFromFeatureDeclarationsNotFromTheKernel() throws Exception {
        String source = read(Path.of("src/main/java/com/rheinmetal/tianshu/neoforge/bootstrap/NeoForgeClientBootstrap.java"));

        assertTrue(source.contains("HudShaderCatalog.declarations()"),
                "the platform records what features declared, instead of naming their files");
        assertTrue(source.contains("Identifier.tryParse(declaration.getValue())"),
                "a declared id is a namespaced resource location, not a path under the kernel namespace");
        assertFalse(source.contains("new ShaderProgram("),
                "1.21.5 has no ShaderProgram: a RenderPipeline carries the state, and building those is a follow-up");
        // The rule is about asset paths, not about the constructor: 1.21.4 needs a namespaced id of its own for the
        // reload listener it registers, and that name is not a feature's file. What must never appear is a shader path
        // or a file name the platform invented for a feature.
        assertFalse(source.contains("shaders/"),
                "the kernel must not build a feature's shader asset path");
        assertFalse(source.contains("hud_loading"), "no shader file name is hard-coded in the platform");
    }

    @Test
    void vadDebugOverlayAndRecordingKeyAreRetired() throws Exception {
        String events = read(Path.of("src/main/java/com/rheinmetal/tianshu/neoforge/event/NeoForgeClientEvents.java"));
        String bootstrap = read(Path.of("src/main/java/com/rheinmetal/tianshu/neoforge/bootstrap/NeoForgeClientBootstrap.java"));

        assertFalse(events.contains("AsrVadDebugOverlay"));
        assertFalse(events.contains("vadRecordKey"));
        assertFalse(events.contains("tickVadRecording"));
        assertFalse(bootstrap.contains("vadRecordKey"));
        assertFalse(bootstrap.contains("key.tianshu.vad_record"));
    }
}
