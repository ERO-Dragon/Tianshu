package com.rheinmetal.tianshu.fabric;

import com.rheinmetal.tianshu.mc.network.GameFact;
import com.rheinmetal.tianshu.mc.network.GameFactBatch;
import com.rheinmetal.tianshu.mc.network.GameFactBatchPacket;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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

    /**
     * Facts produced during the current server tick, per receiving player.
     *
     * <p>Flushing happens once at the end of the tick; the list order is the production order, which is what a
     * receiver replays. All access is on the server thread.</p>
     */
    private final Map<ServerPlayer, List<GameFact>> pendingByPlayer = new LinkedHashMap<>();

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

    /** Sleeping and eating are read as transitions: this loader has no callback for either. */
    private final Map<ServerPlayer, Boolean> sleepingOld = new LinkedHashMap<>();
    private final Map<ServerPlayer, Boolean> eatingOld = new LinkedHashMap<>();

    /**
     * The food stack as it was while it was being eaten.
     *
     * <p>The completion clears {@code useItem} before this tick's sample reads it, so the stack has to be remembered at
     * the moment eating starts; reading it at the transition reports air.</p>
     */
    private final Map<ServerPlayer, net.minecraft.world.item.ItemStack> eatingItem = new LinkedHashMap<>();

    /** Weather is world state; the transition is the fact, and the token names the new state. */
    private final Map<net.minecraft.server.level.ServerLevel, String> weatherOld = new LinkedHashMap<>();

    public void register() {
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
            publishSleepingAndEating(server);
            publishWeather(server);
            flush();
        });
        ServerLivingEntityEvents.AFTER_DAMAGE.register(this::onDamage);
        ServerLivingEntityEvents.AFTER_DEATH.register(this::onDeath);
        PlayerBlockBreakEvents.AFTER.register(this::onBlockBroken);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onPlayerJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onPlayerLeave(handler.getPlayer()));
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) ->
                send(newPlayer, WorldEventTypes.EVENT_RESPAWN,
                        Map.of(WorldEventTypes.VALUE_DIMENSION, dimensionId(newPlayer.level()))));
    }

    /** Lying down to sleep, and finishing a meal: both are state transitions in this loader. */
    private void publishSleepingAndEating(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            boolean sleeping = player.isSleeping();
            Boolean wasSleeping = sleepingOld.put(player, sleeping);
            if (wasSleeping != null && !wasSleeping && sleeping) {
                send(player, WorldEventTypes.EVENT_SLEEP, Map.of());
            }
            boolean eating = player.isUsingItem()
                    && player.getUseItem().get(net.minecraft.core.component.DataComponents.FOOD) != null;
            Boolean wasEating = eatingOld.put(player, eating);
            if (eating) {
                // Remember the stack while it is still in hand; the completion clears it before the next sample.
                eatingItem.put(player, player.getUseItem().copy());
                continue;
            }
            if (wasEating == null || !wasEating) {
                eatingItem.remove(player);
                continue;
            }
            send(player, WorldEventTypes.EVENT_EAT_FOOD, itemValues(eatenStack(player)));
        }
    }

    /** The stack that was being eaten; falls back to the held stack if the transition was missed. */
    private net.minecraft.world.item.ItemStack eatenStack(ServerPlayer player) {
        net.minecraft.world.item.ItemStack remembered = eatingItem.remove(player);
        return remembered == null || remembered.isEmpty() ? player.getUseItem().copy() : remembered;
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

    private void onPlayerLeave(ServerPlayer leaving) {
        MinecraftServer server = leaving == null ? null : leaving.getServer();
        if (server == null) {
            return;
        }
        // The connection is already going away; buffered facts cannot be delivered and must not leak.
        pendingByPlayer.remove(leaving);
        // The per-player transition memories belong to that player alone; keeping them would carry a stale
        // "was sleeping / was eating / held this stack" into the next session of the same account.
        sleepingOld.remove(leaving);
        eatingOld.remove(leaving);
        eatingItem.remove(leaving);
        lastVehicles.remove(leaving);
        lastInventory.remove(leaving);
        pendingPlacements.remove(leaving);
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
        if (player.connection == null) {
            return;
        }
        if (!ServerPlayNetworking.canSend(player, GameFactBatchPacket.TYPE)) {
            return;
        }
        pendingByPlayer
                .computeIfAbsent(player, ignored -> new ArrayList<>())
                .add(fact);
    }

    /** Sends everything buffered so far and clears the buffer; the batch size cap is why a tick can cost two packets. */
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

    /** Inventory growth is not an event in this loader's API, so counts are diffed at one quarter of the tick rate. */
    /** A vehicle reference compared once per tick: no allocation, and a fact only on a real change. */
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

    /** The two values every item-shaped fact carries, built the same way as the NeoForge collector's. */
    private static Map<String, String> itemValues(net.minecraft.world.item.ItemStack stack) {
        Map<String, String> values = new HashMap<>();
        values.put(WorldEventTypes.VALUE_ITEM_ID,
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        values.put(WorldEventTypes.VALUE_ITEM_NAME, stack.getHoverName().getString());
        return values;
    }
    private static Map<String, String> entityValues(net.minecraft.world.entity.Entity entity) {
        Map<String, String> values = new HashMap<>();
        values.put(WorldEventTypes.VALUE_ENTITY_NAME, entity.getName().getString());
        return values;
    }
    private void publishPickups(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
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
    private void flush() {
        if (pendingByPlayer.isEmpty()) {
            return;
        }
        pendingByPlayer.forEach((player, facts) -> {
            if (player.connection == null || !ServerPlayNetworking.canSend(player, GameFactBatchPacket.TYPE)) {
                return;
            }
            new GameFactBatch(facts)
                    .split(GameFactBatch.MAX_FACTS)
                    .forEach(batch -> ServerPlayNetworking.send(player, new GameFactBatchPacket(batch)));
        });
        pendingByPlayer.clear();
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
