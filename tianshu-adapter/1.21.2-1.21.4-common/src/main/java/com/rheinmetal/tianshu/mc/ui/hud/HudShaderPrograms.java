package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.api.client.host.hud.HudProgramId;
import net.minecraft.client.renderer.ShaderProgram;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The HUD shader handles, one per feature-declared program id, as created from {@code HudShaderCatalog}.
 *
 * <p>1.21.2 separates a shader's declaration ({@link ShaderProgram}) from its compiled form, so what is held here is the
 * declaration; the compiled program is looked up from it when a frame binds it. One that failed to compile is simply
 * absent, and the surface draws nothing for it without asking why. The map is concurrent because a shutdown can clear\n * it while a frame is being drawn.</p>
 */
public final class HudShaderPrograms {
    private static final Map<HudProgramId, ShaderProgram> PROGRAMS = new ConcurrentHashMap<>();

    private HudShaderPrograms() {
    }

    public static void register(HudProgramId program, ShaderProgram shader) {
        Objects.requireNonNull(program, "program");
        if (shader == null) {
            PROGRAMS.remove(program);
        } else {
            PROGRAMS.put(program, shader);
        }
    }

    public static ShaderProgram get(HudProgramId program) {
        return program == null ? null : PROGRAMS.get(program);
    }

    public static void clear() {
        PROGRAMS.clear();
    }
}
