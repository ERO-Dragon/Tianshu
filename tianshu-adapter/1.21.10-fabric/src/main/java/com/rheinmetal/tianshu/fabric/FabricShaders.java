package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms;
import net.minecraft.resources.ResourceLocation;

/** Validates feature declarations at startup. HudShaderPrograms compiles them on the first draw. */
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
