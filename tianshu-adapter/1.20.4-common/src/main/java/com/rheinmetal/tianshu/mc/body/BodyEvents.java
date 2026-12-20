package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.assembly.SignalFailures;
import com.rheinmetal.tianshu.api.entity.EntityAccess;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.entity.PickedItem;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.mc.body.BodyRegistry.BodyState;
import com.rheinmetal.tianshu.protocol.payload.WorldEventPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.rheinmetal.tianshu.protocol.payload.WorldEventTypes.*;

/** Committed body facts. A simulated player and a borrowed action player are never the recipient. */
public final class BodyEvents {
    private BodyEvents() {}

    static void damaged(LivingEntity carrier, DamageSource source, float previousHealth) {
        float amount = previousHealth - carrier.getHealth();
        if (amount <= 0 || !(carrier.level() instanceof ServerLevel)) return;
        BodyState body = current(carrier);
        if (body != null) {
            emit(body, EVENT_BODY_DAMAGE_TAKEN, Map.of(VALUE_AMOUNT, Float.toString(amount),
                    VALUE_HEALTH, Float.toString(carrier.getHealth()), VALUE_CAUSE, source.getMsgId()));
        }
    }

    static void died(BodyState body) {
        emit(body, EVENT_BODY_DEATH, Map.of());
    }

    static void unloaded(BodyState body) {
        emit(body, EVENT_BODY_UNLOADED, Map.of());
    }

    static void accessChanged(BodyState body, EntityAccess access) {
        emit(body, EVENT_BODY_ACCESS_CHANGED, Map.of(VALUE_ACCESS, access.name()));
    }

    static void trustChanged(BodyState body, UUID player, boolean trusted) {
        emit(body, EVENT_BODY_ACCESS_CHANGED, Map.of(VALUE_TARGET_PLAYER, player.toString(),
                VALUE_TRUSTED, Boolean.toString(trusted)));
    }

    public static void equipmentBroken(LivingEntity actor, Item item, EquipmentSlot slot) {
        if (!(actor.level() instanceof ServerLevel)) return;
        if (actor instanceof ServerPlayer player) {
            var context = BodyRuntime.current().map(bodies -> bodies.borrowedBy(player)).orElse(null);
            if (context != null) {
                context.equipmentBroken(item, slot);
                return;
            }
        }
        BodyState body = current(actor);
        if (body != null) equipmentBroken(body, item, slot);
    }

    static void equipmentBroken(BodyState body, Item item, EquipmentSlot slot) {
        for (EntitySlot candidate : EntitySlot.values()) {
            if (McSlots.of(candidate) == slot) {
                emit(body, EVENT_BODY_EQUIPMENT_BROKEN, Map.of(VALUE_SLOT, candidate.wireName(),
                        VALUE_ITEM_ID, BuiltInRegistries.ITEM.getKey(item).toString()));
                return;
            }
        }
    }

    public static void pickedUp(LivingEntity carrier, List<PickedItem> items) {
        BodyState body = current(carrier);
        if (body == null) return;
        for (PickedItem item : items) {
            emit(body, EVENT_BODY_ITEM_PICKUP, Map.of(VALUE_ITEM_ID, item.itemId(),
                    VALUE_COUNT, Integer.toString(item.count())));
        }
    }

    static void blockBroken(BodyState body, BlockPos pos, String id) {
        emit(body, EVENT_BODY_BLOCK_BROKEN, block(pos, id));
    }

    public static void blockPlaced(LivingEntity carrier, BlockPos pos, String id) {
        BodyState body = current(carrier);
        if (body != null) emit(body, EVENT_BODY_BLOCK_PLACED, block(pos, id));
    }

    private static Map<String, String> block(BlockPos pos, String id) {
        return Map.of(VALUE_BLOCK_ID, id, VALUE_X, Integer.toString(pos.getX()),
                VALUE_Y, Integer.toString(pos.getY()), VALUE_Z, Integer.toString(pos.getZ()));
    }

    private static BodyState current(LivingEntity carrier) {
        if (carrier == null) return null;
        return BodyRuntime.current().flatMap(bodies -> bodies.state(carrier.getStringUUID()))
                .filter(state -> state.entity() == carrier).orElse(null);
    }

    private static void emit(BodyState body, String type, Map<String, String> fields) {
        var events = WorldEventSession.current(ToolSide.SERVER);
        if (events == null || (body.owner() == null && !events.hasSubscribers())) return;
        var values = new HashMap<>(fields);
        values.put(VALUE_ENTITY_UUID, body.id().toString());
        var event = new WorldEventPayload(type, body.owner() == null ? "" : body.owner().toString(),
                body.dimensionId(), values, System.currentTimeMillis());
        if (body.owner() == null) {
            events.publish(event);
            return;
        }
        try {
            events.publishToPlayer(event);
        } catch (RuntimeException failure) {
            // Forwarding can fail before local delivery. A committed action must still reach server observers.
            SignalFailures.report("body-events", type, failure);
            events.publish(event);
        }
    }
}
