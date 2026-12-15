package com.rheinmetal.tianshu.fabric;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which server facts this loader produces, as a table the build enforces.
 *
 * <p>Fabric's native server events do not cover every fact the NeoForge component produces. The difference is
 * product-facing — a consumer sees fewer events on this loader — so it is written down here as data: adding a
 * kind means adding it to the supported set, and gaining one for free means deleting it from the absent set.
 * A silent change in either direction fails.</p>
 */
final class ServerFactCoverageTest {
    private static final Path COLLECTOR =
            Path.of("src/main/java/com/rheinmetal/tianshu/fabric/FabricGameFactCollector.java");

    /** Published by this adapter through server events, samples or vanilla hooks. */
    private static final Set<String> PRODUCED = Set.of(
            "EVENT_DAMAGE_TAKEN",
            "EVENT_FALL_DAMAGE",
            "EVENT_PLAYER_DEATH",
            "EVENT_MOB_KILLED",
            "EVENT_BLOCK_BROKEN",
            "EVENT_MOUNT",
            "EVENT_DISMOUNT",
            "EVENT_SLEEP",
            "EVENT_EFFECT_GAINED",
            "EVENT_EFFECT_EXPIRED",
            "EVENT_RESPAWN",
            "EVENT_WEATHER_CHANGE",
            "EVENT_EAT_FOOD",
            "EVENT_RARE_ITEM",
            "EVENT_FRIEND_JOIN",
            "EVENT_FRIEND_LEAVE",
            "EVENT_EXP_LEVEL",
            "EVENT_ITEM_PICKUP",
            "EVENT_BLOCK_PLACED");

    private static final Set<String> ABSENT = Set.of(
            "EVENT_ITEM_CRAFTED",
            "EVENT_FISHING_CATCH",
            "EVENT_TAMED",
            "EVENT_TRADE",
            "EVENT_BOSS_ENGAGE");

    @Test
    void producedAndAbsentFactsAreExactlyWhatThisLoaderClaims() throws Exception {
        String source = Files.readString(COLLECTOR, StandardCharsets.UTF_8);

        TreeSet<String> missing = new TreeSet<>();
        for (String kind : PRODUCED) {
            if (!source.contains("WorldEventTypes." + kind)) {
                missing.add(kind);
            }
        }
        assertTrue(missing.isEmpty(), "declared as produced but never published: " + missing);

        TreeSet<String> unexpected = new TreeSet<>();
        for (String kind : ABSENT) {
            if (source.contains("WorldEventTypes." + kind)) {
                unexpected.add(kind);
            }
        }
        assertTrue(unexpected.isEmpty(),
                "declared as absent but now published; move it to PRODUCED: " + unexpected);
    }

    @Test
    void factsAreWiredToServerOutcomes() throws Exception {
        String source = Files.readString(COLLECTOR, StandardCharsets.UTF_8);
        assertTrue(source.contains("ServerLivingEntityEvents.AFTER_DAMAGE.register("));
        assertTrue(source.contains("ServerMobEffectEvents.AFTER_ADD.register("));
        assertTrue(source.contains("ServerMobEffectEvents.AFTER_REMOVE.register("));
        assertFalse(source.contains("UseBlockCallback"), "a right click does not establish a placement");

        Path config = Path.of("src/main/resources/tianshu-fabric.mixins.json");
        var mixins = JsonParser.parseString(Files.readString(config, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("mixins");
        assertTrue(mixins.contains(new JsonPrimitive("BlockPlacementMixin")));
        String hook = Files.readString(COLLECTOR.resolveSibling("mixin/BlockPlacementMixin.java"), StandardCharsets.UTF_8);
        assertTrue(hook.contains("CriteriaTriggers.PLACED_BLOCK"));
        assertTrue(hook.contains("instanceof BlockItem"), "waterlogging an existing block is not a new placement");
        assertTrue(hook.contains(".onBlockPlaced("));
        assertFalse(hook.contains("MAIN_HAND"), "both hands use the same placement criterion");
    }
}
