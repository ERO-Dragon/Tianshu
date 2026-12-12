package com.rheinmetal.tianshu.mc.ui.hud;

import com.mojang.blaze3d.shaders.UniformType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HudShaderProgramsTest {

    @Test
    void infersVectorUniformsFromDeclaredFloatCount() {
        assertEquals(UniformType.FLOAT, HudShaderPrograms.uniformType("float", 1));
        assertEquals(UniformType.VEC2, HudShaderPrograms.uniformType("float", 2));
        assertEquals(UniformType.VEC3, HudShaderPrograms.uniformType("float", 3));
        assertEquals(UniformType.VEC4, HudShaderPrograms.uniformType("float", 4));
    }
}
