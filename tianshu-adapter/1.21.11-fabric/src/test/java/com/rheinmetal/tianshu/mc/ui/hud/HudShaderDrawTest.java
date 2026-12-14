package com.rheinmetal.tianshu.mc.ui.hud;

import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms.Slot;
import com.rheinmetal.tianshu.mc.ui.hud.HudShaderPrograms.Slot.Kind;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HudShaderDrawTest {
    @Test
    void queuedDrawsOwnTheirImagesUntilTheFrameEnds() {
        try (var draws = new HudDrawSlots()) {
            draws.beginFrame();
            var first = draws.next();
            var second = draws.next();
            assertNotSame(first, second);

            draws.beginFrame();
            assertSame(first, draws.next());
            draws.beginFrame();
            assertSame(first, draws.next());
            assertNotSame(second, draws.next(), "the unused tail was released");
        }
    }

    @Test
    void writesOnlyMatchingMembersAndResetsValuesBetweenDraws() {
        var uniforms = new HudUniformBlock(List.of(
                new Slot("color", Kind.VEC3), new Slot("opacity", Kind.FLOAT),
                new Slot("transform", HudShaderPrograms.uniformType("mat4", 16)), new Slot("index", Kind.INT)));
        assertEquals(96, uniforms.size());
        ByteBuffer bytes = ByteBuffer.allocate(uniforms.size()).order(ByteOrder.nativeOrder());

        uniforms.reset(3.25F);
        assertEquals(3.25F, uniforms.frameTimeSeconds());
        assertTrue(uniforms.setVec3("color", 0.2F, 0.4F, 0.6F));
        assertTrue(uniforms.setFloat("opacity", 0.75F));
        assertTrue(uniforms.setInt("index", 7));
        assertFalse(uniforms.setFloat("index", 5));
        assertFalse(uniforms.setVec2("color", 0, 0));
        assertFalse(uniforms.setFloat("unknown", 1));
        uniforms.writeTo(bytes);
        assertEquals(0.2F, bytes.getFloat(0));
        assertEquals(0.6F, bytes.getFloat(8));
        assertEquals(0.75F, bytes.getFloat(12));
        assertEquals(1.0F, bytes.getFloat(16));
        assertEquals(1.0F, bytes.getFloat(76));
        assertEquals(7, bytes.getInt(80));

        uniforms.reset(4);
        uniforms.writeTo(bytes.clear());
        assertEquals(0.0F, bytes.getFloat(12));
        assertEquals(1.0F, bytes.getFloat(16));
        assertEquals(0, bytes.getInt(80));
    }
}
