package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The HUD shader declarations, one per feature-declared program id.
 *
 * <p>1.21.5 dropped {@code ShaderProgram}: drawing now goes through a declared {@code RenderPipeline}, which carries
 * the blend and depth state and is registered by the platform instead of being handed to the game as a resource. A
 * feature's declaration therefore no longer names something the game can bind by itself, and this line does not yet
 * build pipelines from those declarations.</p>
 *
 * <p>What is kept here is the declaration id: enough for the surface to tell "the feature declared this layer" apart
 * from "no such layer", so the one difference that matters — a layer that cannot be drawn on this line — is reported
 * once per program instead of disappearing. The map is concurrent because a shutdown can clear it while a frame is
 * being drawn.</p>
 */
public final class HudShaderPrograms {
    private static final Map<HudProgramId, String> DECLARATIONS = new ConcurrentHashMap<>();

    private HudShaderPrograms() {
    }

    public static void register(HudProgramId program, String shaderId) {
        Objects.requireNonNull(program, "program");
        if (shaderId == null || shaderId.isBlank()) {
            DECLARATIONS.remove(program);
        } else {
            DECLARATIONS.put(program, shaderId);
        }
    }

    /** The declared shader id, or null when the feature declared nothing for this program. */
    public static String declaration(HudProgramId program) {
        return program == null ? null : DECLARATIONS.get(program);
    }

    public static void clear() {
        DECLARATIONS.clear();
    }
}