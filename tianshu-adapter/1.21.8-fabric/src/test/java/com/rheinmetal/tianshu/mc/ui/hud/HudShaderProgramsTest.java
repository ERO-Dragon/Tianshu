package com.rheinmetal.tianshu.mc.ui.hud;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HudShaderProgramsTest {

    @Test
    void infersVectorUniformsFromDeclaredFloatCount() {
        assertEquals(HudShaderPrograms.Slot.Kind.FLOAT, HudShaderPrograms.uniformType("float", 1));
        assertEquals(HudShaderPrograms.Slot.Kind.VEC2, HudShaderPrograms.uniformType("float", 2));
        assertEquals(HudShaderPrograms.Slot.Kind.VEC3, HudShaderPrograms.uniformType("float", 3));
        assertEquals(HudShaderPrograms.Slot.Kind.VEC4, HudShaderPrograms.uniformType("float", 4));
    }

    /**
     * The block a program declares is packed to std140, so the size has to be the one the driver expects.
     *
     * <p>A vec3 occupies sixteen bytes and a following float starts at the next sixteen-byte boundary; a vec2 only
     * needs eight. Getting this wrong does not fail loudly — the feature's values land in the wrong members — so the
     * padding rules are pinned here.</p>
     */
    @Test
    void sizesTheBlockTheWayStd140PadsIt() {
        HudShaderPrograms.Slot.Kind f = HudShaderPrograms.Slot.Kind.FLOAT;
        HudShaderPrograms.Slot.Kind v2 = HudShaderPrograms.Slot.Kind.VEC2;
        HudShaderPrograms.Slot.Kind v3 = HudShaderPrograms.Slot.Kind.VEC3;

        // Nine floats: the shared presence block. Rounded up to a whole vec4, which is what the driver rounds to.
        assertEquals(48, HudShaderPrograms.std140Bytes(slots(f, 9)));
        // A vec3 is sixteen-byte aligned but only twelve bytes wide, so a following float still fits in its row.
        assertEquals(16, HudShaderPrograms.std140Bytes(List.of(
                new HudShaderPrograms.Slot("A", v3), new HudShaderPrograms.Slot("B", f))));
        // A second vec3 cannot start in that leftover slot: it needs a row of its own.
        assertEquals(32, HudShaderPrograms.std140Bytes(List.of(
                new HudShaderPrograms.Slot("A", v3), new HudShaderPrograms.Slot("B", v3))));
        // A vec2 followed by a vec2 fills one sixteen-byte row.
        assertEquals(16, HudShaderPrograms.std140Bytes(List.of(
                new HudShaderPrograms.Slot("A", v2), new HudShaderPrograms.Slot("B", v2))));
        // The real presence block: four floats, two vec3s, three floats.
        assertEquals(64, HudShaderPrograms.std140Bytes(List.of(
                new HudShaderPrograms.Slot("Time", f),
                new HudShaderPrograms.Slot("Intensity", f),
                new HudShaderPrograms.Slot("Speed", f),
                new HudShaderPrograms.Slot("Convergence", f),
                new HudShaderPrograms.Slot("ShapeA", v3),
                new HudShaderPrograms.Slot("ShapeB", v3),
                new HudShaderPrograms.Slot("Opacity", f),
                new HudShaderPrograms.Slot("Morph", f),
                new HudShaderPrograms.Slot("Task", f))));
    }

    private static List<HudShaderPrograms.Slot> slots(HudShaderPrograms.Slot.Kind kind, int count) {
        List<HudShaderPrograms.Slot> built = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            built.add(new HudShaderPrograms.Slot("U" + i, kind));
        }
        return built;
    }
}