package com.rheinmetal.tianshu.mc.event;

import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.function.BiConsumer;

/** Connects the game's food consumption callback to the active loader's server fact collector. */
public final class PlayerFoodConsumption {
    private static BiConsumer<ServerPlayer, Map<String, String>> collector;

    private PlayerFoodConsumption() {
    }

    public static void bind(BiConsumer<ServerPlayer, Map<String, String>> sink) {
        collector = sink;
    }

    public static void record(ServerPlayer player, ItemStack food) {
        if (collector != null) {
            collector.accept(player, Map.of(
                    WorldEventTypes.VALUE_ITEM_ID, BuiltInRegistries.ITEM.getKey(food.getItem()).toString(),
                    WorldEventTypes.VALUE_ITEM_NAME, food.getHoverName().getString(),
                    WorldEventTypes.VALUE_COUNT, "1"));
        }
    }
}
