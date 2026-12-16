package com.rheinmetal.tianshu.neoforge.gametest;

import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.game.WorldEventSession;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import com.rheinmetal.tianshu.protocol.payload.WorldEventTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

final class GameFactTests {
    private GameFactTests() {
    }

    static void blockFactsRequireSuccessfulRemoval(GameTestHelper helper) {
        withPlayer(helper, player -> {
            var level = helper.getLevel();
            var pos = helper.absolutePos(new BlockPos(2, 2, 1));
            level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            var removed = new ArrayList<String>();
            var session = WorldEventSession.current(ToolSide.SERVER);
            Runnable unsubscribe = session.subscribe(WorldEventTypes.EVENT_BLOCK_BROKEN, player.getStringUUID(),
                    event -> removed.add(level.getBlockState(pos).isAir()
                            ? event.values().get(WorldEventTypes.VALUE_BLOCK_ID) : "still_present"));
            try {
                player.setGameMode(GameType.ADVENTURE);
                player.gameMode.destroyBlock(pos);
                helper.assertTrue(level.getBlockState(pos).is(Blocks.STONE) && removed.isEmpty(),
                        Component.literal("a refused break must leave the block and publish nothing"));
                player.setGameMode(GameType.SURVIVAL);
                player.gameMode.destroyBlock(pos);
                player.gameMode.destroyBlock(pos);
                helper.assertTrue(removed.equals(List.of("minecraft:stone")),
                        Component.literal("expected exactly one stone fact after removal, got " + removed));
            } finally {
                unsubscribe.run();
            }
        });
    }

    static void damageFactsReportHealthLoss(GameTestHelper helper) {
        withPlayer(helper, player -> {
            player.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(4.0);
            player.setAbsorptionAmount(4.0F);
            float start = player.getHealth();
            var losses = new ArrayList<String>();
            var session = WorldEventSession.current(ToolSide.SERVER);
            Runnable unsubscribe = session.subscribe(WorldEventTypes.EVENT_DAMAGE_TAKEN, player.getStringUUID(),
                    event -> losses.add(event.values().get(WorldEventTypes.VALUE_AMOUNT)));
            try {
                player.hurtServer(helper.getLevel(), player.damageSources().generic(), 3.0F);
                helper.assertTrue(player.getAbsorptionAmount() == 1.0F && losses.isEmpty(),
                        Component.literal("a fully absorbed hit must not report health loss"));
                // 26.3 splits the old hurt cooldown in two: `invulnerableTime` is invulnerability proper, and the
                // window that decides whether a second hit is absorbed or taken is `damageCooldownTime`. A player
                // never ticks the counter down, so a second hit inside the window is discarded as "not more than
                // lastHurt" — clearing the window is what makes the second hit land.
                player.damageCooldownTime = 0;
                player.hurtServer(helper.getLevel(), player.damageSources().generic(), 3.0F);
                helper.assertTrue(player.getHealth() == start - 2.0F && losses.equals(List.of("2")),
                        Component.literal("expected health loss after absorption, got " + losses));
            } finally {
                unsubscribe.run();
            }
        });
    }

    private static void withPlayer(GameTestHelper helper, Consumer<ServerPlayer> test) {
        var level = helper.getLevel();
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        var bodies = BodyRuntime.require();
        var body = bodies.spawn(TianshuGameTests.MOD_ID, "human", at).join();
        try {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(UUID.fromString(body.id()));
            player.setGameMode(GameType.SURVIVAL);
            test.accept(player);
        } finally {
            bodies.despawn(body.id());
        }
        helper.succeed();
    }
}
