package com.rheinmetal.tianshu.mc;

import com.rheinmetal.tianshu.api.server.ServerActionResult;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** World operations shared by both loaders. Call on the server thread after checking permissions. */
public final class ServerActions {
    private static final long BROADCAST_COOLDOWN_MILLIS = 2_000L;
    private static final int MAX_BROADCAST_LENGTH = 256;
    private final Map<ServerPlayer, Long> lastBroadcast = new WeakHashMap<>();

    public ServerActionResult execute(ServerPlayer player, String kind, Map<String, String> params) {
        return switch (kind) {
            case "give_item" -> giveItem(player, params);
            case "teleport" -> teleport(player, params);
            case "set_time" -> setTime(player, params);
            case "set_weather" -> setWeather(player, params);
            case "spawn_entity" -> spawnEntity(player, params);
            case "broadcast" -> broadcast(player, params);
            case "gamemode" -> setGameMode(player, params);
            case "effect" -> applyEffect(player, params);
            case "xp" -> giveExperience(player, params);
            case "setblock" -> setBlock(player, params);
            case "kill" -> killEntity(player, params);
            case "enchant" -> enchantMainHand(player, params);
            case "difficulty" -> setDifficulty(player, params);
            case "gamerule" -> setGameRule(player, params);
            default -> ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown action: " + kind);
        };
    }

    private static ServerActionResult giveItem(ServerPlayer player, Map<String, String> params) {
        Identifier id = Identifier.tryParse(params.getOrDefault("item", ""));
        if (id == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "invalid item id");
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown item: " + id);
        }
        Integer count = parseCount(params.getOrDefault("count", "1"), 1, 64);
        if (count == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "count must be 1..64");
        }
        ItemStack stack = new ItemStack(item, count);
        player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            player.spawnAtLocation(player.level(), stack);
        }
        return ServerActionResult.ok("gave " + count + " " + id);
    }

    private static ServerActionResult teleport(ServerPlayer player, Map<String, String> params) {
        double x = parseDouble(params.get("x"));
        double y = parseDouble(params.get("y"));
        double z = parseDouble(params.get("z"));
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "invalid coordinates");
        }
        player.teleportTo(x, y, z);
        return ServerActionResult.ok("teleported");
    }

    private static ServerActionResult setTime(ServerPlayer player, Map<String, String> params) {
        String time = params.getOrDefault("time", "").trim();
        var marker = switch (time) {
            case "day" -> ClockTimeMarkers.DAY;
            case "noon" -> ClockTimeMarkers.NOON;
            case "night" -> ClockTimeMarkers.NIGHT;
            case "midnight" -> ClockTimeMarkers.MIDNIGHT;
            default -> null;
        };
        Integer ticks = time.startsWith("ticks:")
                ? parseCount(time.substring("ticks:".length()), 0, SharedConstants.TICKS_PER_GAME_DAY)
                : null;
        if (marker == null && ticks == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "time must be day/noon/night/midnight/ticks:<n>");
        }
        ServerLevel level = player.level();
        var clock = level.dimensionType().defaultClock().orElse(null);
        if (clock == null) {
            return ServerActionResult.of(ServerActionResult.Status.UNAVAILABLE, "commands.time.no_default_clock");
        }
        var clocks = level.clockManager();
        if (ticks != null) {
            clocks.setTotalTicks(clock, ticks);
        } else if (clocks.moveToTimeMarker(clock, marker) == ServerClockManager.MoveResult.NO_TIME_MARKER_FOUND) {
            // 26.3 splits the old boolean into "moved", "already there" and "no such marker"; only the last one is
            // the failure this message has always described, and NOT_MOVED means the clock was already at the marker.
            return ServerActionResult.of(ServerActionResult.Status.UNAVAILABLE, "commands.time.no_time_marker_found");
        }
        return ServerActionResult.ok("time set to " + clocks.getInstance(clock).totalTicks());
    }

    private static ServerActionResult setWeather(ServerPlayer player, Map<String, String> params) {
        String weather = params.getOrDefault("weather", "");
        var server = player.level().getServer();
        switch (weather) {
            case "clear" -> server.setWeatherParameters(12_000, 0, false, false);
            case "rain" -> server.setWeatherParameters(0, 12_000, true, false);
            case "thunder" -> server.setWeatherParameters(0, 12_000, true, true);
            default -> {
                return ServerActionResult.of(ServerActionResult.Status.INVALID, "weather must be clear/rain/thunder");
            }
        }
        return ServerActionResult.ok("weather set to " + weather);
    }

    private static ServerActionResult spawnEntity(ServerPlayer player, Map<String, String> params) {
        Identifier id = Identifier.tryParse(params.getOrDefault("type", ""));
        if (id == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "invalid entity id");
        }
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        if (type == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown entity: " + id);
        }
        Integer count = parseCount(params.getOrDefault("count", "1"), 1, 16);
        if (count == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "count must be 1..16");
        }
        ServerLevel level = player.level();
        for (int index = 0; index < count; index++) {
            Entity entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            if (entity == null) {
                return ServerActionResult.of(ServerActionResult.Status.FAILED, "entity could not be created");
            }
            entity.absSnapTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0.0F);
            if (!level.addFreshEntity(entity)) {
                return ServerActionResult.of(ServerActionResult.Status.FAILED, "entity spawn refused after " + index);
            }
        }
        return ServerActionResult.ok("spawned " + count + " " + id);
    }

    private ServerActionResult broadcast(ServerPlayer player, Map<String, String> params) {
        String text = params.getOrDefault("text", "").trim();
        if (text.isEmpty() || text.length() > MAX_BROADCAST_LENGTH) {
            return ServerActionResult.of(
                    ServerActionResult.Status.INVALID, "broadcast text must be 1.." + MAX_BROADCAST_LENGTH + " chars");
        }
        long now = System.currentTimeMillis();
        Long last = lastBroadcast.get(player);
        if (last != null && now - last < BROADCAST_COOLDOWN_MILLIS) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "broadcast is cooling down");
        }
        lastBroadcast.put(player, now);
        if (player.level().getServer() == null) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "server is not available");
        }
        player.level().getServer().getPlayerList().broadcastSystemMessage(Component.literal(text), false);
        return ServerActionResult.ok("broadcast sent");
    }

    private static ServerActionResult setGameMode(ServerPlayer player, Map<String, String> params) {
        String value = params.getOrDefault("value", "").trim().toLowerCase(java.util.Locale.ROOT);
        net.minecraft.world.level.GameType mode = switch (value) {
            case "survival" -> net.minecraft.world.level.GameType.SURVIVAL;
            case "creative" -> net.minecraft.world.level.GameType.CREATIVE;
            case "adventure" -> net.minecraft.world.level.GameType.ADVENTURE;
            case "spectator" -> net.minecraft.world.level.GameType.SPECTATOR;
            default -> null;
        };
        if (mode == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID,
                    "gamemode must be survival, creative, adventure or spectator");
        }
        player.setGameMode(mode);
        return ServerActionResult.ok("gamemode is now " + value);
    }

    private static ServerActionResult applyEffect(ServerPlayer player, Map<String, String> params) {
        String id = params.getOrDefault("effect", "").trim();
        if ("clear".equalsIgnoreCase(id)) {
            player.removeAllEffects();
            return ServerActionResult.ok("effects cleared");
        }
        Identifier key = Identifier.tryParse(id);
        if (key == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "malformed effect id: " + id);
        }
        java.util.Optional<net.minecraft.core.Holder.Reference<net.minecraft.world.effect.MobEffect>> holder =
                BuiltInRegistries.MOB_EFFECT.get(key);
        if (holder.isEmpty()) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown effect: " + id);
        }
        Integer seconds = parseCount(params.getOrDefault("seconds", "30"), 1, 600);
        Integer amplifier = parseCount(params.getOrDefault("amplifier", "0"), 0, 9);
        if (seconds == null || amplifier == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "seconds must be 1..600 and amplifier 0..9");
        }
        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(holder.get(), seconds * 20, amplifier));
        return ServerActionResult.ok("effect " + id + " for " + seconds + "s");
    }

    private static ServerActionResult giveExperience(ServerPlayer player, Map<String, String> params) {
        Integer levels = parseCount(params.getOrDefault("levels", "0"), -100, 1000);
        if (levels == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "levels must be -100..1000");
        }
        player.giveExperienceLevels(levels);
        return ServerActionResult.ok("experience changed by " + levels + " level(s)");
    }

    private static ServerActionResult setBlock(ServerPlayer player, Map<String, String> params) {
        Integer x = parseCount(params.getOrDefault("x", "0"), -30_000_000, 30_000_000);
        Integer y = parseCount(params.getOrDefault("y", "0"), -2_048, 2_048);
        Integer z = parseCount(params.getOrDefault("z", "0"), -30_000_000, 30_000_000);
        if (x == null || y == null || z == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "invalid block coordinates");
        }
        Identifier key = Identifier.tryParse(params.getOrDefault("block", "").trim());
        var block = key == null ? java.util.Optional.<net.minecraft.world.level.block.Block>empty()
                : BuiltInRegistries.BLOCK.getOptional(key);
        if (block.isEmpty()) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown block id");
        }
        ServerLevel level = player.level();
        var pos = new net.minecraft.core.BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "that chunk is not loaded");
        }
        var state = block.get().defaultBlockState();
        if (!level.setBlock(pos, state, 3) && !level.getBlockState(pos).equals(state)) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "could not place block");
        }
        return ServerActionResult.ok("placed " + key + " at " + x + " " + y + " " + z);
    }

    private static ServerActionResult killEntity(ServerPlayer player, Map<String, String> params) {
        UUID id;
        try {
            id = UUID.fromString(params.getOrDefault("id", "").trim());
        } catch (IllegalArgumentException malformed) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "malformed entity id");
        }
        Entity entity = player.level().getEntity(id);
        if (entity == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "no such entity in this level");
        }
        if (entity == player) {
            return ServerActionResult.of(ServerActionResult.Status.DENIED, "refusing to kill the requesting player");
        }
        entity.kill(player.level());
        return ServerActionResult.ok("removed " + id);
    }

    private static ServerActionResult enchantMainHand(ServerPlayer player, Map<String, String> params) {
        Identifier key = Identifier.tryParse(params.getOrDefault("enchantment", "").trim());
        if (key == null || player.level().getServer() == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown enchantment");
        }
        // Enchantments are data-driven since 1.21: they live in the server's registry access, not BuiltInRegistries.
        var holder = player.level().getServer().registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT).get(key);
        if (holder.isEmpty()) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "unknown enchantment");
        }
        Integer level = parseCount(params.getOrDefault("level", "1"), 1, 255);
        if (level == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "level must be 1..255");
        }
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "the main hand is empty");
        }
        stack.enchant(holder.get(), level);
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
        return ServerActionResult.ok("enchanted the main hand with " + key + " " + level);
    }

    private static ServerActionResult setDifficulty(ServerPlayer player, Map<String, String> params) {
        String value = params.getOrDefault("value", "").trim().toLowerCase(java.util.Locale.ROOT);
        net.minecraft.world.Difficulty difficulty = switch (value) {
            case "peaceful" -> net.minecraft.world.Difficulty.PEACEFUL;
            case "easy" -> net.minecraft.world.Difficulty.EASY;
            case "normal" -> net.minecraft.world.Difficulty.NORMAL;
            case "hard" -> net.minecraft.world.Difficulty.HARD;
            default -> null;
        };
        if (difficulty == null || player.level().getServer() == null) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "difficulty must be peaceful, easy, normal or hard");
        }
        player.level().getServer().setDifficulty(difficulty, true);
        return ServerActionResult.ok("difficulty is now " + value);
    }

    private static ServerActionResult setGameRule(ServerPlayer player, Map<String, String> params) {
        String rule = params.getOrDefault("rule", "").trim();
        String setting = params.getOrDefault("value", "");
        if (!"true".equalsIgnoreCase(setting) && !"false".equalsIgnoreCase(setting)) {
            return ServerActionResult.of(ServerActionResult.Status.INVALID, "value must be true or false");
        }
        boolean value = Boolean.parseBoolean(setting);
        if (player.level().getServer() == null) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "server is not available");
        }
        // 1.21.11 keeps the rules on the level, not on the server, and hands each change to the server that owns it.
        var server = player.level().getServer();
        if (!(player.level() instanceof ServerLevel level)) {
            return ServerActionResult.of(ServerActionResult.Status.FAILED, "no server level for this player");
        }
        var rules = level.getGameRules();
        switch (rule) {
            case "doDaylightCycle" -> rules.set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_TIME, value, server);
            case "doMobSpawning" -> rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, value, server);
            case "keepInventory" -> rules.set(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY, value, server);
            case "mobGriefing" -> rules.set(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING, value, server);
            case "naturalRegeneration" -> rules.set(net.minecraft.world.level.gamerules.GameRules.NATURAL_HEALTH_REGENERATION, value, server);
            case "doImmediateRespawn" -> rules.set(net.minecraft.world.level.gamerules.GameRules.IMMEDIATE_RESPAWN, value, server);
            default -> {
                return ServerActionResult.of(ServerActionResult.Status.INVALID, "game rule is not on the whitelist: " + rule);
            }
        }
        return ServerActionResult.ok(rule + " is now " + value);
    }

    private static Integer parseCount(String raw, int minimum, int maximum) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= minimum && value <= maximum ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static double parseDouble(String raw) {
        try {
            return raw == null ? Double.NaN : Double.parseDouble(raw.trim());
        } catch (NumberFormatException invalid) {
            return Double.NaN;
        }
    }

}
