package com.rheinmetal.tianshu.mc.host;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.function.IntPredicate;

/**
 * The one place a carrier decides whether somebody else draws it.
 *
 * <p>Kept out of the renderer hook itself so both platforms share one answer: the hook is a mixin on the living-entity
 * renderer, and it must not carry policy of its own.</p>
 *
 * <p>A renderer that throws is unregistered and the body falls back to its default look for the rest of the session —
 * a broken model from one content mod must not take the client down frame after frame. The failure goes through the
 * diagnostic router in a stable code, once, because the renderer is gone afterwards.</p>
 */
public final class AppearanceDrawHook {

    /** Stable code: a content mod's appearance renderer failed and was dropped. */
    public static final String CODE_RENDERER_FAILED = "APPEARANCE_RENDERER_FAILED";

    private static volatile DiagnosticSink diagnostics = DiagnosticSink.NOOP;
    private static volatile IntPredicate requester = entityId -> false;

    private AppearanceDrawHook() {
    }

    public static void bind(DiagnosticSink sink, IntPredicate send) {
        diagnostics = sink;
        requester = send;
    }

    public static void clear() {
        requester = entityId -> false;
        diagnostics = DiagnosticSink.NOOP;
        ClientAppearances.clear();
    }

    /**
     * Lets the declared renderer draw this body.
     *
     * @return true when it drew, and the caller must skip the carrier's own renderer
     */
    public static boolean tryDraw(Entity entity, float partialTick, PoseStack poseStack,
                                  SubmitNodeCollector collector, int packedLight) {
        AppearanceId appearance = ClientAppearances.of(entity.getId()).orElse(null);
        if (appearance == null) {
            ClientAppearances.requestIfNeeded(entity.getId(), requester);
            return false;
        }
        return draw(entity, appearance, partialTick, poseStack, collector, packedLight);
    }

    static boolean draw(Entity entity, AppearanceId appearance, float partialTick, PoseStack poseStack,
                        SubmitNodeCollector collector, int packedLight) {
        AppearanceRenderers.Renderer renderer = AppearanceRenderers.find(appearance).orElse(null);
        if (renderer == null) {
            return false;
        }
        // A provider may leave an unbalanced stack or decline the draw after transforming the model.
        PoseStack local = new PoseStack();
        local.mulPose(poseStack.last().pose());
        local.last().normal().set(poseStack.last().normal());
        try {
            return renderer.render(new AppearanceRenderers.Frame(
                    entity, appearance, partialTick, local, collector, packedLight));
        } catch (RuntimeException broken) {
            AppearanceRenderers.unregister(appearance);
            diagnostics.publish(DiagnosticEvent.now(ModIdentity.MOD_ID, CODE_RENDERER_FAILED,
                    DiagnosticSeverity.WARN, DiagnosticPrivacy.PUBLIC,
                    Map.of("appearance", appearance.toString(), "error", String.valueOf(broken.getClass()))));
            return false;
        }
    }
}
