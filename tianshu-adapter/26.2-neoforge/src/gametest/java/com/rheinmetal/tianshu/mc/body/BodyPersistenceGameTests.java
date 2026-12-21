package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.mc.host.PlayerBodyLogin;
import com.rheinmetal.tianshu.mc.storage.Tags;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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

    public static void malformedCustomItemsBlockSnapshotReplacement(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var original = new BodyRegistry(server, FakePlayer::new, null);
        var id = UUID.randomUUID();
        var inventory = new SimpleContainer(Inventory.INVENTORY_SIZE);
        inventory.setItem(0, new ItemStack(Items.APPLE, 3));
        original.restore(new BodyRegistry.BodyState(id, BodyKind.CUSTOM, "", inventory, null, ModIdentity.MOD_ID,
                false, null, level.dimension().identifier().toString(), Vec3.ZERO), 0);
        original.setEquipment(id.toString(), EntitySlot.HEAD, new ItemStack(Items.IRON_HELMET));
        var snapshot = BodyPersistence.snapshot(server, original);

        assertIncomplete(helper, snapshot, "unknown equipment slot", "equipment",
                list -> Tags.compound(list, 0).putString("slot", "UNKNOWN"));
        assertIncomplete(helper, snapshot, "missing equipment item", "equipment",
                list -> Tags.compound(list, 0).remove("item"));
        assertIncomplete(helper, snapshot, "duplicate equipment slot", "equipment",
                list -> list.add(Tags.compound(list, 0).copy()));
        assertIncomplete(helper, snapshot, "missing inventory slot", "inventory",
                list -> Tags.compound(list, 0).remove("slot"));
        assertIncomplete(helper, snapshot, "out-of-range inventory slot", "inventory",
                list -> Tags.compound(list, 0).putInt("slot", inventory.getContainerSize()));
        assertIncomplete(helper, snapshot, "missing inventory item", "inventory",
                list -> Tags.compound(list, 0).remove("item"));
        assertIncomplete(helper, snapshot, "duplicate inventory slot", "inventory",
                list -> list.add(Tags.compound(list, 0).copy()));
        assertIncomplete(helper, snapshot, "invalid inventory stack", "inventory",
                list -> Tags.compound(Tags.compound(list, 0), "item").putInt("count", 0));
        assertIncomplete(helper, snapshot, "oversized inventory stack", "inventory",
                list -> Tags.compound(Tags.compound(list, 0), "item")
                        .putInt("count", inventory.getMaxStackSize(inventory.getItem(0)) + 1));

        var clean = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertTrue(BodyPersistence.restoreSnapshot(server, clean, snapshot),
                Component.literal("a clean snapshot must be safe to replace"));
        helper.succeed();
    }

    private static void assertIncomplete(GameTestHelper helper, CompoundTag snapshot, String caseName, String field,
                                         Consumer<ListTag> damage) {
        var copy = snapshot.copy();
        var records = Tags.list(copy, "bodies", Tag.TAG_COMPOUND);
        var good = Tags.compound(records, 0);
        var bad = good.copy();
        var badId = UUID.randomUUID();
        Tags.putUuid(bad, "id", badId);
        damage.accept(Tags.list(bad, field, Tag.TAG_COMPOUND));
        records.add(0, bad);

        var server = helper.getLevel().getServer();
        var restored = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertFalse(BodyPersistence.restoreSnapshot(server, restored, copy),
                Component.literal(caseName + " should make the snapshot incomplete"));
        helper.assertTrue(restored.states().stream().noneMatch(state -> state.id().equals(badId)),
                Component.literal(caseName + " should reject the malformed record"));

        var goodId = Tags.uuid(good, "id").orElseThrow();
        var goodState = restored.states().stream()
                .filter(state -> state.id().equals(goodId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(caseName + " should preserve the valid record"));
        var stack = goodState.inventory().getItem(0);
        helper.assertTrue(stack.is(Items.APPLE) && stack.getCount() == 3,
                Component.literal(caseName + " should preserve valid inventory"));
        helper.assertTrue(restored.equipment(goodId.toString(), EntitySlot.HEAD).is(Items.IRON_HELMET),
                Component.literal(caseName + " should preserve valid equipment"));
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

    public static void malformedListsBlockSnapshotReplacement(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var original = new BodyRegistry(server, FakePlayer::new, null);
        var root = BodyPersistence.snapshot(server, original);
        var records = root.getList("bodies").orElseThrow();
        helper.assertTrue(BodyPersistence.restoreSnapshot(server, original, root),
                Component.literal("an empty body list must be valid"));

        var goodId = UUID.randomUUID();
        var good = new CompoundTag();
        Tags.putUuid(good, "id", goodId);
        good.putString("kind", BodyKind.CUSTOM.token());
        records.add(good);
        helper.assertTrue(BodyPersistence.restoreSnapshot(server, original, root),
                Component.literal("older records may omit optional lists"));
        original.states().getFirst().inventory().setItem(0, new ItemStack(Items.APPLE, 3));
        original.setEquipment(goodId.toString(), EntitySlot.HEAD, new ItemStack(Items.IRON_HELMET));
        var snapshot = BodyPersistence.snapshot(server, original);

        var malformed = snapshot.copy();
        malformed.putInt("bodies", 0);
        var empty = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertTrue(!BodyPersistence.restoreSnapshot(server, empty, malformed),
                Component.literal("a non-list bodies field must block replacement"));

        var entries = snapshot.getList("bodies").orElseThrow();
        var valid = entries.getCompound(0).orElseThrow();
        entries.add(0, IntTag.valueOf(0));
        assertPartialRestore(helper, snapshot, goodId, "invalid first body");
        entries.remove(0);
        entries.add(IntTag.valueOf(0));
        assertPartialRestore(helper, snapshot, goodId, "invalid last body");
        entries.remove(1);

        for (String field : List.of("inventory", "equipment", "trusted")) {
            var bad = valid.copy();
            Tags.putUuid(bad, "id", UUID.randomUUID());
            entries.add(0, bad);
            bad.getList(field).orElseThrow().add(0, IntTag.valueOf(0));
            assertPartialRestore(helper, snapshot, goodId, "wrong element in " + field);
            bad.putInt(field, 0);
            assertPartialRestore(helper, snapshot, goodId, "wrong container for " + field);
            entries.remove(0);
        }
        helper.succeed();
    }

    private static void assertPartialRestore(GameTestHelper helper, CompoundTag snapshot, UUID goodId, String reason) {
        var server = helper.getLevel().getServer();
        var restored = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertTrue(!BodyPersistence.restoreSnapshot(server, restored, snapshot),
                Component.literal(reason + " must block snapshot replacement"));
        var states = restored.states();
        helper.assertTrue(states.size() == 1 && states.getFirst().id().equals(goodId),
                Component.literal(reason + " must preserve only the valid record"));
        var stack = states.getFirst().inventory().getItem(0);
        helper.assertTrue(stack.is(Items.APPLE) && stack.getCount() == 3
                        && restored.equipment(goodId.toString(), EntitySlot.HEAD).is(Items.IRON_HELMET),
                Component.literal(reason + " must preserve the valid body's inventory and equipment"));
    }
}
