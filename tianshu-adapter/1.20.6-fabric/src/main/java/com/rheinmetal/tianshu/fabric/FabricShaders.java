package com.rheinmetal.tianshu.fabric;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.rheinmetal.tianshu.api.client.host.hud.HudShaderCatalog;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;

/** Fabric loads and closes these programs with the other core shaders on each resource reload. */
final class FabricShaders {
    private static final System.Logger LOGGER = System.getLogger(FabricShaders.class.getName());

    static void register(CoreShaderRegistrationCallback.RegistrationContext context) {
        HudShaderCatalog.declarations().forEach((program, shaderId) -> {
            try {
                context.register(ResourceLocation.tryParse(shaderId), DefaultVertexFormat.POSITION_TEX,
                        shader -> HudShaderPrograms.register(program, shader));
            } catch (IOException | RuntimeException failure) {
                HudShaderPrograms.register(program, null);
                LOGGER.log(System.Logger.Level.ERROR, "fabric.hud.shader_registration_failed name=" + shaderId, failure);
            }
        });
    }

    private FabricShaders() {
    }
}
