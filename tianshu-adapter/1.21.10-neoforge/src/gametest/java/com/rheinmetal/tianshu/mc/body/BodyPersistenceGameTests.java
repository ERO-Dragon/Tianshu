package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.ModIdentity;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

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
}
