package com.rheinmetal.tianshu.mc.host;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a content mod puts the renderer for an appearance it declared.
 *
 * <p>The whole of the drawing contract: namespaced id in, a callback out. This project never builds a model, never
 * parses a geometry file and never asks what format a body is drawn in — it only knows which id a body carries and
 * whose callback answers for it. A mod that wants GekkoLib, a hand-written model or a sprite sheet registers a lambda
 * and is done.</p>
 *
 * <p>Ownership is enforced here rather than trusted: a mod may only answer for ids in its own namespace, so a
 * compatibility mod cannot replace another mod's look by registering first.</p>
 *
 * <p>Returning {@code false} from a renderer means "not mine after all", and the carrier's default renderer draws the
 * body — that is the fallback for an id whose provider is installed but cannot draw this particular body.</p>
 */
public final class AppearanceRenderers {

    /**
     * One drawing attempt: the body, the id it carries, and the frame's drawing state.
     *
     * <p>1.21.10 removed immediate-mode drawing from the entity pass. A renderer no longer writes quads into a
     * {@code MultiBufferSource}; it describes the geometry and the frame draws it later. {@link #submit} is that call
     * spelled once, so a renderer that only wants "draw these vertices with this render type" never has to name the
     * collector's signature itself.</p>
     */
    public record Frame(Entity entity, AppearanceId appearance, float partialTick, PoseStack poseStack,
                        SubmitNodeCollector collector, int packedLight) {

        /** Submits geometry for the frame to draw; {@code poseStack} already carries the body's transform. */
        public void submit(RenderType renderType, SubmitNodeCollector.CustomGeometryRenderer geometry) {
            collector.submitCustomGeometry(poseStack, renderType, geometry);
        }
    }

    /** Draws a body; {@code false} leaves it to the carrier's own renderer. */
    @FunctionalInterface
    public interface Renderer {
        boolean render(Frame frame);
    }

    private record Entry(String providerModuleId, Renderer renderer) {
    }

    private static final Map<AppearanceId, Entry> renderers = new ConcurrentHashMap<>();

    private AppearanceRenderers() {
    }

    /**
     * Registers the renderer for one id.
     *
     * @throws IllegalArgumentException when the id belongs to another module — the same rule the entity declarations
     *                                  follow, so "who may answer for this name" has one answer in both places
     */
    public static void register(String providerModuleId, AppearanceId appearance, Renderer renderer) {
        if (providerModuleId == null || !providerModuleId.equals(appearance.namespace())) {
            throw new IllegalArgumentException("module " + providerModuleId
                    + " may not answer for " + appearance + ": the namespace belongs to someone else");
        }
        renderers.put(appearance, new Entry(providerModuleId, renderer));
    }

    /** Removes one id; used when a mod's resources reload and it re-registers. */
    public static void unregister(AppearanceId appearance) {
        renderers.remove(appearance);
    }

    /** Removes everything one module registered. */
    public static void unregisterAll(String providerModuleId) {
        renderers.entrySet().removeIf(entry -> entry.getValue().providerModuleId().equals(providerModuleId));
    }

    /** The renderer for an id, or empty when nobody declared it — the body then keeps its default look. */
    public static Optional<Renderer> find(AppearanceId appearance) {
        if (appearance == null) {
            return Optional.empty();
        }
        Entry entry = renderers.get(appearance);
        return entry == null ? Optional.empty() : Optional.of(entry.renderer());
    }

    /** Whether this id can be drawn at all; a carrier asks before deciding to fall back. */
    public static boolean declared(AppearanceId appearance) {
        return appearance != null && renderers.containsKey(appearance);
    }
}