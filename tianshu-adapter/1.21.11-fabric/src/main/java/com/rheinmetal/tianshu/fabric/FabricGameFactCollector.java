package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.event.PlayerFoodConsumption;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.mc.network.GameFact;
import com.rheinmetal.tianshu.mc.network.GameFactBatchPacket;
import com.rheinmetal.tianshu.mc.network.GameFactDelivery;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;

import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.entity.event.v1.effect.ServerMobEffectEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Authoritative facts from Fabric callbacks, vanilla placement and consumption hooks, and sampled transitions.
 * Server observers receive facts immediately. The acting player's client receives them in order at tick end.
 */
public final class FabricGameFactCollector {
    public static final FabricGameFactCollector INSTANCE = new FabricGameFactCollector();

    private final GameFactDelivery delivery = new GameFactDelivery(
            player -> ServerPlayNetworking.canSend(player, GameFactBatchPacket.TYPE), ServerPlayNetworking::send);
    private final Map<UUID, PlayerSample> samples = new HashMap<>();
    private final Map<ResourceKey<Level>, String> weather = new HashMap<>();

    private static final class PlayerSample {
        int level;
        UUID vehicleId;
        String vehicleName;
        Map<String, Integer> inventory;

        PlayerSample(ServerPlayer player) {
            level = player.experienceLevel;
        }
    }

    private FabricGameFactCollector() {
    }

    void register() {
        PlayerFoodConsumption.bind((player, values) -> send(player, WorldEventTypes.EVENT_EAT_FOOD, values));
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);
        // Fabric has a precise "this entity just started sleeping" callback, so the fact no longer comes from
        // comparing isSleeping() once a tick.
        EntitySleepEvents.START_SLEEPING.register((entity, bedPos) -> {
            if (entity instanceof ServerPlayer player) {
                send(player, WorldEventTypes.EVENT_SLEEP, Map.of());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            delivery.clear();
            samples.clear();
            weather.clear();
        });
        ServerWorldEvents.UNLOAD.register((server, level) -> weather.remove(level.dimension()));
        ServerLivingEntityEvents.AFTER_DAMAGE.register(this::onDamage);
        ServerLivingEntityEvents.AFTER_DEATH.register(this::onDeath);
        ServerMobEffectEvents.AFTER_ADD.register((effect, entity, context) ->
                sendEffect(entity, WorldEventTypes.EVENT_EFFECT_GAINED, effect));
        ServerMobEffectEvents.AFTER_REMOVE.register((effect, entity, context) -> {
            // This callback also covers milk and /effect clear. Only a spent timer counts as expiry.
            if (effect.endsWithin(0)) {
                sendEffect(entity, WorldEventTypes.EVENT_EFFECT_EXPIRED, effect);
            }
        });
        PlayerBlockBreakEvents.AFTER.register(this::onBlockBroken);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                notifyOthers(server, handler.getPlayer(), WorldEventTypes.EVENT_FRIEND_JOIN));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer leaving = handler.getPlayer();
            delivery.disconnect(leaving.getUUID());
            samples.remove(leaving.getUUID());
            notifyOthers(server, leaving, WorldEventTypes.EVENT_FRIEND_LEAVE);
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            samples.remove(oldPlayer.getUUID());
            send(newPlayer, WorldEventTypes.EVENT_RESPAWN,
                    Map.of(WorldEventTypes.VALUE_DIMENSION, dimensionId(newPlayer.level())));
        });
    }

    private void onTick(MinecraftServer server) {
        boolean sampleInventory = server.getTickCount() % 4 == 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerSample sample = samples.computeIfAbsent(player.getUUID(), ignored -> new PlayerSample(player));
            publishMountChanges(player, sample);
            if (sample.level != player.experienceLevel) {
                sample.level = player.experienceLevel;
                send(player, WorldEventTypes.EVENT_EXP_LEVEL, Map.of(WorldEventTypes.VALUE_LEVEL, Integer.toString(sample.level)));
            }
            if (sampleInventory) {
                publishPickups(player, sample);
            }
        }
        publishWeather(server);
        delivery.flush(server);
    }

    /** Weather changes once per world, not per player; each player in that world gets the line. */
    private void publishWeather(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            String state = level.isThundering() ? "thunder" : level.isRaining() ? "rain" : "clear";
            String before = weather.put(level.dimension(), state);
            if (before == null || before.equals(state)) {
                continue;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.level() == level) {
                    send(player, WorldEventTypes.EVENT_WEATHER_CHANGE, Map.of(WorldEventTypes.VALUE_TYPE, state));
                }
            }
        }
    }

    /** Fabric supplies the amount after blocking and before armor adjustments. Fatal hits go to onDeath. */
    private void onDamage(LivingEntity entity, DamageSource source, float baseDamage, float damageTaken, boolean blocked) {
        if (entity instanceof ServerPlayer player && damageTaken > 0.0F) {
            String fact = source.is(DamageTypes.FALL) ? WorldEventTypes.EVENT_FALL_DAMAGE : WorldEventTypes.EVENT_DAMAGE_TAKEN;
            send(player, fact, Map.of(WorldEventTypes.VALUE_AMOUNT, Integer.toString(Math.round(damageTaken))));
        }
    }

    /** Two facts, one event: the player's own death, and a kill the player made. */
    private void onDeath(LivingEntity dying, DamageSource source) {
        if (dying instanceof ServerPlayer player) {
            if (PlayerBodies.isBody(player)) {
                // Synthetic bodies publish their own body event; they are not ordinary player-death facts.
                return;
            }
            Map<String, String> values = new HashMap<>();
            values.put(WorldEventTypes.VALUE_DEATH_MESSAGE, player.getCombatTracker().getDeathMessage().getString());
            values.put(WorldEventTypes.VALUE_DIMENSION, dimensionId(player.level()));
            send(player, WorldEventTypes.EVENT_PLAYER_DEATH, values);
            return;
        }
        if (source != null && source.getEntity() instanceof ServerPlayer killer) {
            Map<String, String> values = new HashMap<>();
            values.put(WorldEventTypes.VALUE_ENTITY_ID, entityId(dying));
            values.put(WorldEventTypes.VALUE_ENTITY_NAME, dying.getType().getDescription().getString());
            values.put(WorldEventTypes.VALUE_COUNT, "1");
            send(killer, WorldEventTypes.EVENT_MOB_KILLED, values);
        }
    }

    private void sendEffect(LivingEntity entity, String factId, MobEffectInstance effect) {
        if (entity instanceof ServerPlayer player) {
            send(player, factId, Map.of(WorldEventTypes.VALUE_EFFECT_NAME,
                    effect.getEffect().value().getDisplayName().getString()));
        }
    }

    private void onBlockBroken(Level world, Player player, BlockPos pos, BlockState state, BlockEntity entity) {
        if (!(player instanceof ServerPlayer breaker) || state == null) {
            return;
        }
        send(breaker, WorldEventTypes.EVENT_BLOCK_BROKEN, blockValues(state));
    }

    public void onBlockPlaced(ServerPlayer player, BlockState state) {
        if (!state.isAir()) {
            send(player, WorldEventTypes.EVENT_BLOCK_PLACED, blockValues(state));
        }
    }

    private void notifyOthers(MinecraftServer server, ServerPlayer player, String factId) {
        var values = Map.of(WorldEventTypes.VALUE_PLAYER_NAME, player.getGameProfile().name());
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (other != player) {
                send(other, factId, values);
            }
        }
    }

    private void send(ServerPlayer player, String factId, Map<String, String> values) {
        if (player == null) return;
        var fact = new GameFact(factId, dimensionId(player.level()), System.currentTimeMillis(), values);
        fact.notifyServer(player.getStringUUID());
        enqueue(player, fact);
    }

    void enqueue(ServerPlayer player, GameFact fact) {
        delivery.enqueue(player, fact);
    }

    private void publishMountChanges(ServerPlayer player, PlayerSample sample) {
        Entity vehicle = player.getVehicle();
        UUID vehicleId = vehicle == null ? null : vehicle.getUUID();
        if (Objects.equals(sample.vehicleId, vehicleId)) {
            return;
        }
        sample.vehicleId = vehicleId;
        if (vehicle != null) {
            sample.vehicleName = vehicle.getName().getString();
            send(player, WorldEventTypes.EVENT_MOUNT, Map.of(WorldEventTypes.VALUE_ENTITY_NAME, sample.vehicleName));
        } else {
            send(player, WorldEventTypes.EVENT_DISMOUNT, Map.of(WorldEventTypes.VALUE_ENTITY_NAME, sample.vehicleName));
            sample.vehicleName = null;
        }
    }

    /** Inventory growth is sampled every fourth tick. The first sample establishes the baseline. */
    private void publishPickups(ServerPlayer player, PlayerSample sample) {
        if (PlayerBodies.isBody(player)) {
            sample.inventory = null;
            return;
        }
        Map<String, Integer> current = new HashMap<>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty()) {
                current.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
            }
        }
        Map<String, Integer> previous = sample.inventory;
        sample.inventory = current;
        if (previous == null) {
            return;
        }
        current.forEach((itemId, count) -> {
            int increase = count - previous.getOrDefault(itemId, 0);
            if (increase <= 0) {
                return;
            }
            ItemStack stack = stackIn(player, itemId);
            Map<String, String> values = new HashMap<>();
            values.put(WorldEventTypes.VALUE_ITEM_ID, itemId);
            values.put(WorldEventTypes.VALUE_COUNT, Integer.toString(increase));
            if (stack != null) {
                values.put(WorldEventTypes.VALUE_ITEM_NAME, stack.getHoverName().getString());
            }
            send(player, rare(stack) ? WorldEventTypes.EVENT_RARE_ITEM : WorldEventTypes.EVENT_ITEM_PICKUP, values);
        });
    }

    private static ItemStack stackIn(ServerPlayer player, String itemId) {
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(itemId)) {
                return stack;
            }
        }
        return null;
    }

    private static boolean rare(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        Rarity rarity = stack.getRarity();
        return rarity == Rarity.RARE || rarity == Rarity.EPIC;
    }

    private static Map<String, String> blockValues(BlockState state) {
        Map<String, String> values = new HashMap<>();
        values.put(WorldEventTypes.VALUE_BLOCK_ID, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        values.put(WorldEventTypes.VALUE_BLOCK_NAME, state.getBlock().getName().getString());
        return values;
    }

    private static String entityId(LivingEntity entity) {
        return Objects.requireNonNull(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())).toString();
    }

    private static String dimensionId(Level level) {
        return level == null ? "" : level.dimension().identifier().toString();
    }
}
