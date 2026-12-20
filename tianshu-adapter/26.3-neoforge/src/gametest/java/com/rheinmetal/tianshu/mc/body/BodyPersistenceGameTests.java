package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.mc.host.PlayerBodyLogin;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Exercise the save format with isolated registries, leaving the running world's body file alone. */
public final class BodyPersistenceGameTests {
    public static void failedRecallCanRetryFromSavedData(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var failedLogin = new AtomicReference<ServerPlayer>();
        var registry = new BodyRegistry(server, FakePlayer::new, null, PlayerPayloadSender.NONE,
                new PlayerBodyLogin() {
                    @Override
                    public void afterPlayerDataLoaded(ServerPlayer player, PlayerList players,
                                                      Optional<ValueInput> playerData) {
                        if (player.getInventory().getItem(0).is(Items.APPLE)
                                && failedLogin.compareAndSet(null, player)) {
                            player.getInventory().clearContent();
                            throw new IllegalStateException("simulated failure while loading player data");
                        }
                    }

                });
        var pos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var at = new ActorPosition(level.dimension().identifier().toString(), pos.x, pos.y, pos.z);
        String id = registry.spawn(ModIdentity.MOD_ID, "human", at).join().id();
        UUID uuid = UUID.fromString(id);
        try {
            registry.give(id, new ItemStack(Items.APPLE, 3));
            server.getPlayerList().getPlayer(uuid).connection.disconnect(Component.empty());
            var first = registry.recall(ModIdentity.MOD_ID, id);
            var failed = failedLogin.get();
            helper.assertTrue(first.isCompletedExceptionally() && failed != null
                            && server.getPlayerList().getPlayer(uuid) == null && !registry.state(id).orElseThrow().loaded(),
                    Component.literal("a failed recall must leave the body offline"));
            registry.recall(ModIdentity.MOD_ID, id).join();
            var restored = server.getPlayerList().getPlayer(uuid);
            helper.assertTrue(restored.getStats() != failed.getStats()
                            && restored.getAdvancements() != failed.getAdvancements()
                            && restored.getInventory().getItem(0).getCount() == 3,
                    Component.literal("a retry must recover the saved items with fresh player caches"));
        } finally {
            registry.despawn(id);
        }
        helper.succeed();
    }

    public static void failedOnlineRestoreKeepsBodyRecoverable(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var failedLogin = new AtomicReference<ServerPlayer>();
        var original = new BodyRegistry(server, FakePlayer::new, null);
        var restored = new BodyRegistry(server, FakePlayer::new, null, PlayerPayloadSender.NONE,
                new PlayerBodyLogin() {
                    @Override
                    public void afterPlayerDataLoaded(ServerPlayer player, PlayerList players,
                                                      Optional<ValueInput> playerData) {
                        if (player.getInventory().getItem(0).is(Items.APPLE)
                                && failedLogin.compareAndSet(null, player)) {
                            player.getInventory().clearContent();
                            throw new IllegalStateException("simulated failure while restoring player data");
                        }
                    }
                });
        Vec3 at = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var target = new ActorPosition(level.dimension().identifier().toString(), at.x, at.y, at.z);
        String id = original.spawn(ModIdentity.MOD_ID, "human", target).join().id();
        String markerId = original.spawn(ModIdentity.MOD_ID, "marker", target).join().id();
        UUID uuid = UUID.fromString(id);
        try {
            original.give(id, new ItemStack(Items.APPLE, 3));
            var snapshot = BodyPersistence.snapshot(server, original);
            original.despawn(id);

            if (!BodyPersistence.restoreSnapshot(server, restored, snapshot)) {
                helper.fail(Component.literal("one failed online body must not fail the whole registry restore"));
                return;
            }
            restored.tickForTests();
            var offline = restored.state(id).orElseThrow();
            if (failedLogin.get() == null || offline.loaded() || offline.shouldBeOnline()
                    || restored.state(markerId).isEmpty()
                    || server.getPlayerList().getPlayer(uuid) != null) {
                helper.fail(Component.literal("one failed online restore must preserve retry and restore other bodies"));
                return;
            }

            restored.recall(ModIdentity.MOD_ID, id).join();
            var player = server.getPlayerList().getPlayer(uuid);
            if (player == null || player.getInventory().getItem(0).getCount() != 3) {
                helper.fail(Component.literal("recall must retry and recover the saved player data"));
                return;
            }
        } finally {
            original.despawn(id);
            restored.despawn(id);
            original.despawn(markerId);
            restored.despawn(markerId);
        }
        helper.succeed();
    }

    public static void humanOnlineStateSurvivesReload(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var first = new BodyRegistry(server, FakePlayer::new, null);
        var afterRestart = new BodyRegistry(server, FakePlayer::new, null);
        var afterKick = new BodyRegistry(server, FakePlayer::new, null);
        Vec3 at = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var target = new ActorPosition(level.dimension().identifier().toString(), at.x, at.y, at.z);
        String id = first.spawn(ModIdentity.MOD_ID, "human", target).join().id();
        UUID uuid = UUID.fromString(id);
        try {
            first.give(id, new ItemStack(Items.APPLE, 3));
            first.setActiveSlot(id, 0);
            var online = BodyPersistence.snapshot(server, first);
            first.despawn(id);
            if (!BodyPersistence.restoreSnapshot(server, afterRestart, online)) {
                helper.fail(Component.literal("the online human snapshot could not be restored"));
                return;
            }
            var player = server.getPlayerList().getPlayer(uuid);
            var state = afterRestart.state(id).orElseThrow();
            if (player == null || state.entity() != player || state.inventory() != player.getInventory()
                    || !player.getInventory().getItem(0).is(Items.APPLE)
                    || player.getInventory().getItem(0).getCount() != 3 || afterRestart.activeSlot(id) != 0) {
                helper.fail(Component.literal("restoring an online human must retain the selected item"));
                return;
            }
            player.connection.disconnect(Component.empty());
            var offline = BodyPersistence.snapshot(server, afterRestart);
            afterRestart.despawn(id);
            if (!BodyPersistence.restoreSnapshot(server, afterKick, offline)) {
                helper.fail(Component.literal("the offline human snapshot could not be restored"));
                return;
            }
            afterKick.tickForTests();
            var dormant = afterKick.state(id).orElseThrow();
            if (dormant.shouldBeOnline() || dormant.loaded() || dormant.inventory() != null
                    || server.getPlayerList().getPlayer(uuid) != null) {
                helper.fail(Component.literal("a restart must keep a kicked human offline"));
                return;
            }
        } finally {
            first.despawn(id);
            afterRestart.despawn(id);
            afterKick.despawn(id);
        }
        helper.succeed();
    }
}
