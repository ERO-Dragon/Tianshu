package com.rheinmetal.tianshu.neoforge.server;

import com.rheinmetal.tianshu.api.LogSink;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Health lost after absorption. NeoForge split inflicted and health damage during the 26.1.2 line. */
@FunctionalInterface
interface HealthDamage {
    void record(ServerPlayer player, LivingDamageEvent.Post event, float amount);

    static void register(IEventBus bus, HealthDamage listener) {
        MethodHandle read;
        try {
            read = accessor();
        } catch (ReflectiveOperationException unavailable) {
            LogSink.SYSTEM.error("neoforge.health_damage.unavailable", unavailable);
            return;
        }
        bus.addListener((LivingDamageEvent.Post event) -> {
            if (!(event.getEntity() instanceof ServerPlayer player)) {
                return;
            }
            float amount;
            try {
                amount = (float) read.invokeExact(event);
            } catch (Error error) {
                throw error;
            } catch (Throwable failure) {
                LogSink.SYSTEM.error("neoforge.health_damage.read_failed", failure);
                return;
            }
            if (amount > 0.0F) {
                listener.record(player, event, amount);
            }
        });
    }

    private static MethodHandle accessor() throws ReflectiveOperationException {
        var lookup = MethodHandles.lookup();
        var signature = MethodType.methodType(float.class);
        try {
            return lookup.findVirtual(LivingDamageEvent.Post.class, "getHealthDamage", signature);
        } catch (NoSuchMethodException olderVersion) {
            return lookup.findVirtual(LivingDamageEvent.Post.class, "getNewDamage", signature);
        }
    }
}
