package com.rheinmetal.tianshu.mc.host;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppearanceDrawHookTest {
    @Test
    void aBrokenRendererCannotTransformTheFallbackModel() {
        AppearanceId orb = AppearanceId.parse("example_radar:orb").orElseThrow();
        PoseStack vanilla = new PoseStack();
        vanilla.translate(2, 3, 4);
        Matrix4f expected = new Matrix4f(vanilla.last().pose());
        AppearanceRenderers.register("example_radar", orb, frame -> {
            assertEquals(expected, frame.poseStack().last().pose());
            frame.poseStack().translate(1, 1, 1);
            frame.poseStack().pushPose();
            throw new IllegalStateException();
        });

        try {
            assertFalse(AppearanceDrawHook.draw(null, orb, 0, vanilla, null, 0));
            assertFalse(AppearanceRenderers.declared(orb));
            assertTrue(vanilla.isEmpty());
            assertEquals(expected, vanilla.last().pose());
        } finally {
            AppearanceRenderers.unregister(orb);
        }
    }
}
