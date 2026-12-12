package com.rheinmetal.tianshu.fabric;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ShaderProgram;
import net.minecraft.resources.ResourceLocation;

/**
 * Hands the HUD programs to the surface as shader declarations.
 *
 * <p>1.21.2 made shader programs data: a program is an {@code assets/<namespace>/shaders/<name>.json} file that the game
 * compiles during the reload, and the declaration is just the id plus its vertex format. Fabric API's registration
 * callback went away with that change, and nothing replaces it — the resource pack layer is the registration path now.
 * What remains here is naming the declarations so the surface can bind them by id.</p>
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
            HudShaderPrograms.register(program, new ShaderProgram(id, DefaultVertexFormat.POSITION_TEX, ShaderDefines.EMPTY));
        });
    }

    private FabricShaders() {
    }
}