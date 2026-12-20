package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.event.PlayerFoodConsumption;
import com.rheinmetal.tianshu.mc.body.PlayerBodies;
import com.rheinmetal.tianshu.mc.network.GameFact;
import com.rheinmetal.tianshu.mc.network.GameFactBatchPacket;
import com.rheinmetal.tianshu.mc.network.GameFactDelivery;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The optional server component on Fabric: authoritative server events turned into facts for the acting player.
 *
 * <p>Nothing else runs on a dedicated server — no kernel, no modules, no assistant. Every listener answers one
 * question: "did something exact happen to this player?" and hands the fact to {@link #send}, the only place that
 * talks to the network. Facts are buffered for the rest of the tick and flushed once at its end, so a burst costs
 * one packet instead of one per fact.</p>
 *
 * <p>Scope discipline: a fact is only sent to the player it happened to. Facts about other players, containers or
 * inventories are not shipped. There is no "forward events?" switch: whether this component is installed
 * <em>is</em> the switch.</p>
 *
 * <p>Only kinds Fabric has a native server event for are produced here. Crafting, fishing, taming and trades have
 * no hook in this loader API without a mixin, so they stay absent rather than approximated; effect gain and expiry
 * need {@code ServerMobEffectEvents}, which only the 1.21.11 line and later carry, so older lines keep those absent
 * too. {@code ServerFactCoverageTest} keeps that list honest.</p>
 */
public final class FabricGameFactCollector {

    private final GameFactDelivery delivery = new GameFactDelivery(
            player -> ServerPlayNetworking.canSend(player, GameFactBatchPacket.TYPE), ServerPlayNetworking::send);

    /** Last experience level seen per player, so only real changes are published. */
    private final Map<ServerPlayer, Integer> lastLevels = new LinkedHashMap<>();

    /** Inventory counts as of the previous sample, per player, so only increases are reported as pickups. */
    private final Map<ServerPlayer, Map<String, Integer>> lastInventory = new LinkedHashMap<>();

    /** Pickups are sampled every fourth tick: a picked-up stack stays in the inventory, so latency costs nothing. */
    private int inventoryTick;

    /** Placement target per player: the callback runs before the block is set, so the state is checked next tick. */
    private final Map<ServerPlayer, net.minecraft.core.BlockPos> pendingPlacements = new LinkedHashMap<>();

    /** Last vehicle seen per player: mount and dismount are state changes, not events in this loader's API. */
    private final Map<ServerPlayer, net.minecraft.world.entity.Entity> lastVehicles = new LinkedHashMap<>();

    /** Weather is world state; the transition is the fact, and the token names the new state. */
    private final Map<net.minecraft.server.level.ServerLevel, String> weatherOld = new LinkedHashMap<>();

    public void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server ->
                PlayerFoodConsumption.bind((player, values) -> send(player, WorldEventTypes.EVENT_EAT_FOOD, values)));
        ServerWorldEvents.UNLOAD.register((server, level) -> weatherOld.remove(level));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            PlayerFoodConsumption.bind(null);
            delivery.clear();
            lastLevels.clear();
            lastInventory.clear();
            lastVehicles.clear();
            pendingPlacements.clear();
            weatherOld.clear();
            inventoryTick = 0;
        });
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (player instanceof ServerPlayer serverPlayer
                    && hand == net.minecraft.world.InteractionHand.MAIN_HAND) {
                pendingPlacements.put(serverPlayer, hit.getBlockPos().relative(hit.getDirection()));
            }
            return net.minecraft.world.InteractionResult.PASS;
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            publishMountChanges(server);
            publishPlacements();
            publishLevelChanges(server);
            if (++inventoryTick % 4 == 0) {
                publishPickups(server);
            }
            publishWeather(server);
            delivery.flush(server);
        });
        // Fabric reports the exact moment an entity starts sleeping, so the fact no longer comes from comparing
        // isSleeping() once a tick for every player.
        net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents.START_SLEEPING.register((entity, bedPos) -> {
            if (entity instanceof net.minecraft.server.level.ServerPlayer player) {
                send(player, WorldEventTypes.EVENT_SLEEP, Map.of());
            }
        });
        // The damage facts come from Fabric own server-side answer: Fabric API 0.125.3 added it, and this line
        // builds against 0.119.4+1.21.4 whose entity-events module 2.0.15 already carries AFTER_DAMAGE, so both
        // facts are published here. Only the 1.21 line has to declare them absent: 0.102.0+1.21 predates the event.
        ServerLivingEntityEvents.AFTER_DAMAGE.register(this::onDamage);
        ServerLivingEntityEvents.AFTER_DEATH.register(this::onDeath);
        PlayerBlockBreakEvents.AFTER.register(this::onBlockBroken);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onPlayerJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onPlayerLeave(handler.getPlayer()));
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            forgetPlayer(oldPlayer);
            send(newPlayer, WorldEventTypes.EVENT_RESPAWN,
                    Map.of(WorldEventTypes.VALUE_DIMENSION, dimensionId(newPlayer.level())));
        });
    }

    /** Weather changes once per world, not per player; each player in that world gets the line. */
    private void publishWeather(MinecraftServer server) {
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            String state = level.isThundering() ? "thunder" : level.isRaining() ? "rain" : "clear";
            String before = weatherOld.put(level, state);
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

    /**
     * The damage that actually landed, which is the number a caller can match against a health reading.
     *
     * <p>Fabric hands over both the raw amount and the amount after armour and resistance; only the second one
     * happened, so that is what the fact reports. Falling keeps its own fact name because a consumer watching
     * "why did health drop" wants the difference.</p>
     */
    private void onDamage(LivingEntity entity, DamageSource source, float baseDamage, float damageTaken, boolean blocked) {
        if (!(entity instanceof ServerPlayer player) || damageTaken <= 0.0F) {
            return;
        }
        Map<String, String> values = new HashMap<>();
        values.put(WorldEventTypes.VALUE_AMOUNT, Integer.toString(Math.round(damageTaken)));
        // Falling gets its own line here too; see the NeoForge collector for why the message id is the test.
        send(player, source != null && "fall".equals(source.getMsgId())
                ? WorldEventTypes.EVENT_FALL_DAMAGE
                : WorldEventTypes.EVENT_DAMAGE_TAKEN, values);
    }

    /** Two facts, one event: the player's own death, and a kill the player made. */
    private void onDeath(LivingEntity dying, DamageSource source) {
        if (dying instanceof ServerPlayer player) {
            // A body is not a player: its death belongs to the registry, not to the player-death fact.
            if (PlayerBodies.isBody(player)) {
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

    private void onBlockBroken(Level world, Player player, BlockPos pos, BlockState state, BlockEntity entity) {
        if (!(player instanceof ServerPlayer breaker) || state == null) {
            return;
        }
        send(breaker, WorldEventTypes.EVENT_BLOCK_BROKEN, blockValues(state));
    }

    /** A friend joining is visible in chat anyway; the fact goes to the other players, never to the joiner. */
    private void onPlayerJoin(ServerPlayer joining) {
        MinecraftServer server = joining == null ? null : joining.getServer();
        if (server == null) {
            return;
        }
        String name = joining.getGameProfile().getName();
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (other != joining) {
                send(other, WorldEventTypes.EVENT_FRIEND_JOIN, Map.of(WorldEventTypes.VALUE_PLAYER_NAME, name));
            }
        }
    }

    private void forgetPlayer(ServerPlayer player) {
        lastLevels.remove(player);
        lastVehicles.remove(player);
        lastInventory.remove(player);
        pendingPlacements.remove(player);
    }

    private void onPlayerLeave(ServerPlayer leaving) {
        delivery.disconnect(leaving.getUUID());
        forgetPlayer(leaving);
        MinecraftServer server = leaving.getServer();
        if (server == null) {
            return;
        }
        String name = leaving.getGameProfile().getName();
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (other != leaving) {
                send(other, WorldEventTypes.EVENT_FRIEND_LEAVE, Map.of(WorldEventTypes.VALUE_PLAYER_NAME, name));
            }
        }
    }

    /**
     * The one place that talks to the network.
     *
     * <p>Only send facts once the client has announced its play receiver.</p>
     */
    private void send(ServerPlayer player, String factId, Map<String, String> values) {
        if (player == null) return;
        var fact = new GameFact(factId, dimensionId(player.level()), System.currentTimeMillis(), values);
        fact.notifyServer(player.getStringUUID());
        enqueue(player, fact);
    }

    void enqueue(ServerPlayer player, GameFact fact) {
        delivery.enqueue(player, fact);
    }

    /** Experience-level changes are not an event in this loader's API, so the level is compared once per tick. */
    private void publishLevelChanges(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            int level = player.experienceLevel;
            Integer previous = lastLevels.put(player, level);
            if (previous == null || previous == level) {
                continue;
            }
            Map<String, String> values = new HashMap<>();
            values.put(WorldEventTypes.VALUE_LEVEL, Integer.toString(level));
            send(player, WorldEventTypes.EVENT_EXP_LEVEL, values);
        }
    }

    /** A right-clicked position whose block is no longer air next tick was a placement. */
    private void publishPlacements() {
        if (pendingPlacements.isEmpty()) {
            return;
        }
        var iterator = pendingPlacements.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            iterator.remove();
            net.minecraft.world.level.block.state.BlockState state = entry.getKey().level().getBlockState(entry.getValue());
            if (state.isAir()) {
                continue;
            }
            Map<String, String> values = new HashMap<>();
            values.put(WorldEventTypes.VALUE_BLOCK_ID,
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            values.put(WorldEventTypes.VALUE_BLOCK_NAME, state.getBlock().getName().getString());
            send(entry.getKey(), WorldEventTypes.EVENT_BLOCK_PLACED, values);
        }
    }

    private void publishMountChanges(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            net.minecraft.world.entity.Entity vehicle = player.getVehicle();
            net.minecraft.world.entity.Entity previous = lastVehicles.put(player, vehicle);
            if (previous == vehicle) {
                continue;
            }
            if (vehicle != null) {
                send(player, WorldEventTypes.EVENT_MOUNT, entityValues(vehicle));
            } else if (previous != null) {
                send(player, WorldEventTypes.EVENT_DISMOUNT, entityValues(previous));
            }
        }
    }

    private static Map<String, String> entityValues(net.minecraft.world.entity.Entity entity) {
        Map<String, String> values = new HashMap<>();
        values.put(WorldEventTypes.VALUE_ENTITY_NAME, entity.getName().getString());
        return values;
    }

    private void publishPickups(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            // Managed bodies record exact pickups, including partial transfers, at the inventory write.
            if (PlayerBodies.isBody(player)) continue;
            Map<String, Integer> current = new HashMap<>();
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                net.minecraft.world.item.ItemStack stack = player.getInventory().getItem(slot);
                if (stack.isEmpty()) {
                    continue;
                }
                current.merge(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            Map<String, Integer> previous = lastInventory.put(player, current);
            if (previous == null) {
                continue;
            }
            current.forEach((itemId, count) -> {
                int before = previous.getOrDefault(itemId, 0);
                if (count <= before) {
                    return;
                }
                // Rare and above is a find, not noise; the stack is also where the name comes from, so both
                // facts are read in the same pass instead of reporting a bare registry id.
                net.minecraft.world.item.ItemStack stack = stackIn(player, itemId);
                Map<String, String> values = new HashMap<>();
                values.put(WorldEventTypes.VALUE_ITEM_ID, itemId);
                values.put(WorldEventTypes.VALUE_COUNT, Integer.toString(count - before));
                if (stack != null) {
                    values.put(WorldEventTypes.VALUE_ITEM_NAME, stack.getHoverName().getString());
                }
                send(player, rare(stack)
                        ? WorldEventTypes.EVENT_RARE_ITEM
                        : WorldEventTypes.EVENT_ITEM_PICKUP, values);
            });
        }
    }

    /**
     * The picked-up stack behind {@code itemId}, or {@code null} when it is no longer in the inventory.
     *
     * <p>The sampling loop only carries the id, so rarity and the display name are read off the stack that produced
     * it. "The game calls it rare" is the definition that keeps working with modded content.</p>
     */
    private static net.minecraft.world.item.ItemStack stackIn(ServerPlayer player, String itemId) {
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            net.minecraft.world.item.ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            if (net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(itemId)) {
                return stack;
            }
        }
        return null;
    }

    /** The game's own rarity, rare and above. */
    private static boolean rare(net.minecraft.world.item.ItemStack stack) {
        if (stack == null) {
            return false;
        }
        net.minecraft.world.item.Rarity rarity = stack.getRarity();
        return rarity == net.minecraft.world.item.Rarity.RARE || rarity == net.minecraft.world.item.Rarity.EPIC;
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
        return level == null ? "" : level.dimension().location().toString();
    }
}
