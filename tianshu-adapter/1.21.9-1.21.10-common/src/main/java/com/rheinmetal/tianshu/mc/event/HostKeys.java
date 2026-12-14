package com.rheinmetal.tianshu.mc.event;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;

/**
 * The two keys the host itself owns.
 *
 * <p>They are registered on every loader and in every build, so a player can rebind them from the controls
 * screen whether or not a module is installed; whether pressing one does anything is decided by whether a module
 * subscribes to the channel it publishes, not by this registration.</p>
 */
public final class HostKeys {

    /**
     * The one category every Tianshu key sits under.
     *
     * <p>1.21.10 replaced the free-form category string with a record that names a ResourceLocation, so the old
     * literal {@code key.categories.tianshu} can no longer be passed. All of these keys shared that single
     * category anyway, so one constant is exactly equivalent.</p>
     *
     * <p>The path is not free: the record derives its label from it, as {@code key.category.tianshu.<path>}, and that
     * is the key the language shards carry for the old lines' literal. Naming anything else here shows the raw key on
     * the controls screen instead of "Tianshu AI".</p>
     */
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("tianshu", "keys"));

    /** Push to talk: held down, released when the player lets go. */
    public static KeyMapping voice() {
        return new KeyMapping(
                "key.tianshu.activate",
                InputConstants.Type.KEYSYM,
                org.lwjgl.glfw.GLFW.GLFW_KEY_V,
                CATEGORY
        );
    }

    /** Opens the typed-dialogue bar, when something is subscribed to the text channel. */
    public static KeyMapping textInput() {
        return new KeyMapping(
                "key.tianshu.text_input",
                InputConstants.Type.KEYSYM,
                org.lwjgl.glfw.GLFW.GLFW_KEY_H,
                CATEGORY
        );
    }

    static KeyMapping.Category category() {
        return CATEGORY;
    }

    private HostKeys() {
    }
}
