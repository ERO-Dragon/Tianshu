package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.mc.storage.Tags;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.List;
import java.util.UUID;

/** Exercise the save format with isolated registries, leaving the running world's body file alone. */
public final class BodyPersistenceGameTests {
    public static void humanOnlineStateSurvivesReload(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var first = new BodyRegistry(server, FakePlayer::new, null);
        var afterRestart = new BodyRegistry(server, FakePlayer::new, null);
        var afterKick = new BodyRegistry(server, FakePlayer::new, null);
        // The strict spawn clearance needs the feet above the pad, not under it: plaza's pad sits four blocks above
        // this fixture's origin, so the body is requested one block over the surface and falls the last half block.
        Vec3 at = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 5, 1)));
        var target = new ActorPosition(level.dimension().location().toString(), at.x, at.y, at.z);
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
                helper.fail(Component.literal("restoring an online human must retain the selected item"
                        + " (player=" + player + ", slot0="
                        + (player == null ? "unavailable" : player.getInventory().getItem(0))
                        + ", active=" + afterRestart.activeSlot(id) + ")"));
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
        var duplicate = valid.copy();
        Tags.putUuid(duplicate, "id", UUID.randomUUID());
        var equipment = duplicate.getList("equipment").orElseThrow();
        equipment.add(equipment.get(0).copy());
        entries.add(0, duplicate);
        assertPartialRestore(helper, snapshot, goodId, "duplicate equipment slot");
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
