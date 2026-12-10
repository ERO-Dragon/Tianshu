package com.rheinmetal.tianshu.mc.host;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;

import java.util.Optional;

/**
 * The one place a carrier decides whether somebody else draws it.
 *
 * <p>Kept out of the renderer hook itself so both platforms share one answer: the hook is a mixin on the living-entity
 * renderer, and it must not carry policy of its own.</p>
 *
 * <p>A renderer that throws is unregistered and the body falls back to its default look for the rest of the session —
 * a broken model from one content mod must not take the client down frame after frame.</p>
 */
public final class AppearanceDrawHook {

    private AppearanceDrawHook() {
    }

    /**
     * Lets the declared renderer draw this body.
     *
     * @return true when it drew, and the caller must skip the carrier's own renderer
     */
    public static boolean tryDraw(Entity entity, float partialTick, PoseStack poseStack,
                                  MultiBufferSource buffers, int packedLight) {
        AppearanceId appearance = ClientAppearances.of(entity.getId()).orElse(null);
        if (appearance == null) {
            return false;
        }
        Optional<AppearanceRenderers.Renderer> renderer = AppearanceRenderers.find(appearance);
        if (renderer.isEmpty()) {
            return false;
        }
        try {
            return renderer.get().render(new AppearanceRenderers.Frame(
                    entity, appearance, partialTick, poseStack, buffers, packedLight));
        } catch (RuntimeException broken) {
            AppearanceRenderers.unregister(appearance);
            org.slf4j.LoggerFactory.getLogger("tianshu/appearance")
                    .warn("appearance renderer for {} failed and was removed; the body keeps its default look",
                            appearance, broken);
            return false;
        }
    }
}