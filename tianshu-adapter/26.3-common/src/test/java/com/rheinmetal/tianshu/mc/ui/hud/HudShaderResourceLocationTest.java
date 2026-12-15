package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.renderpearl.api.pipeline.ShaderType;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class HudShaderResourceLocationTest {

    @Test
    void shaderIdsResolveInsideTheCoreShaderDirectory() {
        Identifier vertex = HudShaderPrograms.coreShader("tianshu_presence:presence_icon_block");
        Identifier fragment = HudShaderPrograms.coreShader("tianshu_presence:presence_preset_four_block");

        assertEquals("core/presence_icon_block", vertex.getPath());
        assertEquals("core/presence_preset_four_block", fragment.getPath());
        assertEquals("shaders/core/presence_icon_block.vsh",
                ShaderType.VERTEX.idConverter().idToFile(vertex).getPath());
        assertEquals("shaders/core/presence_preset_four_block.fsh",
                ShaderType.FRAGMENT.idConverter().idToFile(fragment).getPath());
    }

    @Test
    void shaderIdsAlreadyQualifiedWithCoreAreNotPrefixedTwice() {
        assertEquals(Identifier.parse("tianshu_presence:core/presence_icon_block"),
                HudShaderPrograms.coreShader("tianshu_presence:core/presence_icon_block"));
    }
}
