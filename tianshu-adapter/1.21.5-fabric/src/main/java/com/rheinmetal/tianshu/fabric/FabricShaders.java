package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms;
import net.minecraft.resources.ResourceLocation;

/**
 * Records the HUD programs a feature declared.
 *
 * <p>1.21.5 dropped {@code ShaderProgram} and the loader callback that went with it: drawing now goes through a
 * declared {@code RenderPipeline}, which carries blend, depth and uniform state and is created by the platform. A
 * feature declaration still names its program by id, so this line keeps the id — the surface reports one declared
 * layer it cannot draw, instead of the layer vanishing without a word. Building pipelines from those declarations is
 * the follow-up tracked in the version matrix.</p>
 */
final class FabricShaders {
    private static final System.Logger LOGGER = System.getLogger(FabricShaders.class.getName());

    static void register() {
        HudShaderCatalog.declarations().forEach((program, shaderId) -> {
            ResourceLocation id = ResourceLocation.tryParse(shaderId);
            if (id == null) {
                HudShaderPrograms.register(program, null);
                LOGGER.log(System.Logger.Level.WARNING, "fabric.hud.shader_declaration_invalid name=" + shaderId);
                return;
            }
            HudShaderPrograms.register(program, id.toString());
        });
    }

    private FabricShaders() {
    }
}