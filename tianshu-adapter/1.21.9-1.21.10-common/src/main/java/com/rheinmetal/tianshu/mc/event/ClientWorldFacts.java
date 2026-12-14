package com.rheinmetal.tianshu.mc.event;

import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/** Facts observed by the local player, with the same wire fields on both loaders. */
public final class ClientWorldFacts {
    private ResourceLocation lastDimension;
    private Screen lastScreen;

    public void tick(Minecraft client) {
        if (client.level == null || client.player == null) return;
        if (client.screen != lastScreen) {
            lastScreen = client.screen;
            if (lastScreen instanceof AbstractContainerScreen<?>) {
                publish(client, WorldEventTypes.EVENT_CONTAINER_OPEN, Map.of());
            }
        }
        ResourceLocation dimension = client.level.dimension().location();
        ResourceLocation previous = lastDimension;
        lastDimension = dimension;
        if (previous == null || previous.equals(dimension)) return;

        String key = dimension.toLanguageKey("tianshu.dimension");
        if (!I18n.exists(key)) {
            key = dimension.toLanguageKey("dimension");
        }
        Map<String, String> values = I18n.exists(key)
                ? Map.of(WorldEventTypes.VALUE_DIMENSION, dimension.toString(),
                        WorldEventTypes.VALUE_DIMENSION_NAME, I18n.get(key))
                : Map.of(WorldEventTypes.VALUE_DIMENSION, dimension.toString());
        publish(client, WorldEventTypes.EVENT_DIMENSION_CHANGED, values);
    }

    public void reset() {
        lastDimension = null;
        lastScreen = null;
    }

    public static void publish(Minecraft client, String kind, Map<String, String> values) {
        if (client.player == null || client.level == null) return;
        WorldEventHooks.publish(new WorldEventPayload(kind, client.player.getStringUUID(),
                client.level.dimension().location().toString(), values, System.currentTimeMillis()));
    }
}
