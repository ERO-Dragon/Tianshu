package com.rheinmetal.tianshu.lab;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * The resource-identifier type, looked up by name instead of written down.
 *
 * <p>The bench's loader entries register one payload so that a peer without the bench is refused during configuration.
 * A payload id is a resource identifier, and NeoForge refuses one whose namespace is not the mod's own — so the id has
 * to keep {@code tianshu_lab}, and the type has to be the real one. That type was renamed: 1.21.11 calls it
 * {@code Identifier}, every line before it {@code ResourceLocation}, and the bench is a single source tree compiled
 * into all of them. Neither name can be written in code that has to compile against both.</p>
 *
 * <p>Both spellings expose the same factory, so only the name is looked up. It happens once, when the payload type is
 * built, and a line that has neither class is a line this bench was never built for.</p>
 */
public final class LabChannelIds {

    private static final String[] NAMES = {
            "net.minecraft.resources.Identifier",
            "net.minecraft.resources.ResourceLocation",
    };

    private LabChannelIds() {
    }

    /** The identifier class this line uses. */
    public static Class<?> idType() {
        for (String name : NAMES) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException absent) {
                // the other spelling
            }
        }
        throw new IllegalStateException("no resource identifier type on this line: " + String.join(", ", NAMES));
    }

    /** {@code namespace:path} as this line's identifier. */
    public static Object id(String namespace, String path) {
        try {
            Method factory = idType().getMethod("fromNamespaceAndPath", String.class, String.class);
            return factory.invoke(null, namespace, path);
        } catch (NoSuchMethodException | IllegalAccessException moved) {
            throw new IllegalStateException("identifier factory moved on this line", moved);
        } catch (InvocationTargetException rejected) {
            throw new IllegalStateException("identifier rejected " + namespace + ":" + path, rejected.getCause());
        }
    }
}
