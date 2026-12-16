package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.renderpearl.api.pipeline.ShaderType;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class HudShaderResourceLocationTest {

    @Test
    void shaderIdsResolveInsideTheCoreShaderDirectory() {
        Identifier vertex = HudShaderPrograms.coreShader("tianshu_presence:presence_icon_block");
        Identifier fragment = HudShaderPrograms.coreShader("tianshu_presence:presence_preset_four_block");

        assertEquals("core/presence_icon_block", vertex.getPath());
        assertEquals("core/presence_preset_four_block", fragment.getPath());
        // 26.4 dropped ShaderType's own converter, so the adapter answers where a stage lives and the test follows it.
        assertEquals("shaders/core/presence_icon_block.vsh",
                ResourceShaderSource.fileOf(vertex, ShaderType.VERTEX).getPath());
        assertEquals("shaders/core/presence_preset_four_block.fsh",
                ResourceShaderSource.fileOf(fragment, ShaderType.FRAGMENT).getPath());
    }

    @Test
    void shaderIdsAlreadyQualifiedWithCoreAreNotPrefixedTwice() {
        assertEquals(Identifier.parse("tianshu_presence:core/presence_icon_block"),
                HudShaderPrograms.coreShader("tianshu_presence:core/presence_icon_block"));
    }

    @Test
    void includesResolveOnlyWithinTheOwningCompilation() {
        List<Identifier> requested = new ArrayList<>();
        Identifier include = Identifier.parse("example:lib/color.glsl");
        ResourceShaderSource source = new ResourceShaderSource(file -> {
            requested.add(file);
            return Optional.empty();
        });
        try (source) {
            assertNull(source.getInclude(include));
        }
        assertNull(source.getInclude(include));
        assertEquals(List.of(Identifier.parse("example:shaders/include/lib/color.glsl")), requested);
    }
}
