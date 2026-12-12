package com.rheinmetal.tianshu.mc.host;

import net.minecraft.world.entity.Entity;

import java.util.function.Predicate;

/**
 * Which client-side entities are bodies the platform manages.
 *
 * <p>The appearance hook is a mixin on every living entity, so it has to answer this before doing anything expensive.
 * Asking the server about every cow that comes into view would turn a rendering hook into network traffic; the answer
 * here is a local check against the carrier types this build registers plus players, which is cheap and needs no
 * server round trip.</p>
 */
public final class ManagedBodies {

    private static volatile Predicate<Entity> predicate = entity -> false;

    private ManagedBodies() {
    }

    /** Bound at client start, next to the appearance hook's other bindings. */
    public static void bind(Predicate<Entity> isBody) {
        predicate = isBody == null ? entity -> false : isBody;
    }

    /** Whether this entity is a body whose look the platform could be asked about. */
    public static boolean isBody(Entity entity) {
        return entity != null && predicate.test(entity);
    }
}