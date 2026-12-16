package com.rheinmetal.tianshu.mc.event;

import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.Objects;

/** Server facts observed at the same game callbacks on both loaders. */
public final class PlayerFacts {
    @FunctionalInterface
    public interface Sink {
        void send(ServerPlayer player, String type, Map<String, String> values);
    }

    private static Sink collector;

    private PlayerFacts() {
    }

    /** Installs the sink for the active server session. */
    public static void bind(Sink sink) {
        collector = Objects.requireNonNull(sink, "sink");
    }

    /** Clears the sink only when it still belongs to the session being stopped. */
    public static void unbind(Sink sink) {
        if (collector == sink) {
            collector = null;
        }
    }

    public static void ate(ServerPlayer player, ItemStack food) {
        if (collector != null) {
            collector.send(player, WorldEventTypes.EVENT_EAT_FOOD, Map.of(
                    WorldEventTypes.VALUE_ITEM_ID, BuiltInRegistries.ITEM.getKey(food.getItem()).toString(),
                    WorldEventTypes.VALUE_ITEM_NAME, food.getHoverName().getString(),
                    WorldEventTypes.VALUE_COUNT, "1"));
        }
    }

    public static void damaged(ServerPlayer player, DamageSource source, float amount) {
        if (collector != null) {
            String type = source.is(DamageTypes.FALL) ? WorldEventTypes.EVENT_FALL_DAMAGE
                    : WorldEventTypes.EVENT_DAMAGE_TAKEN;
            collector.send(player, type, Map.of(WorldEventTypes.VALUE_AMOUNT, Integer.toString(Math.round(amount))));
        }
    }
}
