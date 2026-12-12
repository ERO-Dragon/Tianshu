package com.rheinmetal.tianshu.mc.host;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSink;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.Optional;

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
    private static volatile java.util.function.IntConsumer requester = entityId -> {
    };

    private AppearanceDrawHook() {
    }

    /** Bound at client start: sends one appearance request for an entity the client cannot draw yet. */
    public static void bindRequester(java.util.function.IntConsumer send) {
        requester = send == null ? entityId -> {
        } : send;
    }

    /** Bound at client start, next to the environment's own sink, so a report carries this without a host logger. */
    public static void bindDiagnostics(DiagnosticSink sink) {
        diagnostics = sink == null ? DiagnosticSink.NOOP : sink;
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
            // Nothing cached: ask once, and draw the default look until the answer arrives. A body first seen after
            // the broadcast is caught here, on any loader and whatever its tracking events.
            if (ManagedBodies.isBody(entity) && ClientAppearances.shouldAsk(entity.getId())) {
                requester.accept(entity.getId());
            }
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
            diagnostics.publish(DiagnosticEvent.now(ModIdentity.MOD_ID, CODE_RENDERER_FAILED,
                    DiagnosticSeverity.WARN, DiagnosticPrivacy.PUBLIC,
                    Map.of("appearance", appearance.toString(), "error", String.valueOf(broken.getClass()))));
            return false;
        }
    }
}