package com.rheinmetal.tianshu.presence.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgram;
import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import com.rheinmetal.tianshu.api.client.host.hud.HudUniformSink;

/**
 * Presence's HUD programs, including the contract between its parameters and its shader uniforms.
 *
 * <p>The whole visual contract lives on this side of the api boundary: the program ids, the parameter record and the
 * uniform names. A released platform only compiles the declared assets and calls {@link #bind}; it never learns these
 * names, so presence can add or rename a uniform, expose another control or change the shader's parameter layout in a
 * presence-only update.</p>
 */
public enum PresenceHudProgram implements HudProgram<PresenceHudShaderParams> {
    PRESET_THREE("tianshu_presence:preset_three"),
    PRESET_FOUR("tianshu_presence:preset_four"),
    PRESET_FIVE("tianshu_presence:preset_five");

    private final HudProgramId id;

    PresenceHudProgram(String id) {
        this.id = new HudProgramId(id);
    }

    @Override
    public HudProgramId id() {
        return id;
    }

    @Override
    public void bind(HudUniformSink uniforms, PresenceHudShaderParams params) {
        uniforms.setFloat("Time", uniforms.frameTimeSeconds());
        var visual = params.visual();
        var weights = visual.weights();
        uniforms.setFloat("Intensity", visual.intensity());
        uniforms.setFloat("Speed", visual.speed());
        uniforms.setFloat("Convergence", visual.convergence());
        uniforms.setFloat("Opacity", 1.0F);
        uniforms.setFloat("Morph", visual.loadingBlend());
        uniforms.setFloat("Task", params.backgroundTask() ? 1.0F : 0.0F);
        uniforms.setVec3("ShapeA", weights.idle(), weights.listening(), weights.thinking());
        uniforms.setVec3("ShapeB", weights.responding(), weights.error(), weights.reconnecting());
    }
}
