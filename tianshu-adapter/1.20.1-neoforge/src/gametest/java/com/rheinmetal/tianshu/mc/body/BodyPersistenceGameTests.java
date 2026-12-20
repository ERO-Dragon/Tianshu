package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.AppearanceId;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.neoforge.TianshuNeoForge;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.function.Consumer;

/** Exercise saved data in isolated registries without replacing the running world's body file. */
@GameTestHolder(TianshuNeoForge.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BodyPersistenceGameTests {
    private static final String PLAZA = "plaza";
    private static final AppearanceId TEST_APPEARANCE = AppearanceId.parse("tianshu_lab:gear").orElseThrow();

    @GameTest(template = PLAZA, timeoutTicks = 200)
    public void malformedCustomItemsBlockSnapshotReplacement(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var original = new BodyRegistry(server, FakePlayer::new, null);
        UUID id = UUID.randomUUID();
        var inventory = new SimpleContainer(Inventory.INVENTORY_SIZE);
        inventory.setItem(0, new ItemStack(Items.APPLE, 3));
        original.restore(new BodyRegistry.BodyState(id, BodyKind.CUSTOM, "", inventory, null,
                TianshuNeoForge.MOD_ID, false, null, level.dimension().location().toString(), Vec3.ZERO), 0);
        original.setEquipment(id.toString(), EntitySlot.HEAD, new ItemStack(Items.IRON_HELMET));
        helper.assertTrue(original.bindAppearance(id.toString(), TEST_APPEARANCE),
                "a custom body must accept an appearance before persistence");
        CompoundTag snapshot = BodyPersistence.snapshot(original);
        helper.assertTrue(snapshot.getInt("DataVersion") > 0, "the native item format needs a data version");

        var malformed = snapshot.copy();
        var strings = new ListTag();
        strings.add(StringTag.valueOf("invalid"));
        malformed.put("bodies", strings);
        var restored = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertFalse(BodyPersistence.restoreSnapshot(server, restored, malformed),
                "a list of strings must not be interpreted as an empty registry");

        assertIncomplete(helper, snapshot, "non-list inventory", body -> body.putInt("inventory", 0));
        assertIncomplete(helper, snapshot, "wrong inventory elements", body -> body.put("inventory", strings));
        assertIncomplete(helper, snapshot, "wrong equipment elements", body -> body.put("equipment", strings));
        assertIncomplete(helper, snapshot, "wrong trusted elements",
                body -> body.put("trusted", body.getList("inventory", Tag.TAG_COMPOUND)));
        assertIncomplete(helper, snapshot, "unknown equipment slot",
                body -> first(body, "equipment").putString("slot", "UNKNOWN"));
        assertIncomplete(helper, snapshot, "missing equipment item", body -> first(body, "equipment").remove("item"));
        assertIncomplete(helper, snapshot, "duplicate equipment", body -> duplicate(body, "equipment"));
        assertIncomplete(helper, snapshot, "oversized equipment",
                body -> first(body, "equipment").getCompound("item").putInt("Count", 2));
        assertIncomplete(helper, snapshot, "wrong slot type", body -> first(body, "inventory").putDouble("slot", 0.5));
        assertIncomplete(helper, snapshot, "missing slot", body -> first(body, "inventory").remove("slot"));
        assertIncomplete(helper, snapshot, "out-of-range slot",
                body -> first(body, "inventory").putInt("slot", inventory.getContainerSize()));
        assertIncomplete(helper, snapshot, "missing item", body -> first(body, "inventory").remove("item"));
        assertIncomplete(helper, snapshot, "duplicate inventory", body -> duplicate(body, "inventory"));
        assertIncomplete(helper, snapshot, "fractional count",
                body -> first(body, "inventory").getCompound("item").putDouble("Count", 3.5));
        assertIncomplete(helper, snapshot, "invalid count type",
                body -> first(body, "inventory").getCompound("item").putString("Count", "1"));
        assertIncomplete(helper, snapshot, "empty stack",
                body -> first(body, "inventory").getCompound("item").putInt("Count", 0));
        assertIncomplete(helper, snapshot, "oversized stack",
                body -> first(body, "inventory").getCompound("item")
                        .putInt("Count", inventory.getItem(0).getMaxStackSize() + 1));
        assertIncomplete(helper, snapshot, "malformed item data",
                body -> first(body, "inventory").getCompound("item").putString("tag", "invalid"));
        assertIncomplete(helper, snapshot, "unknown item id",
                body -> first(body, "inventory").getCompound("item").putString("id", "minecraft:no_such_item"));

        // Simulate an invalid external write after the container accepted a valid stack.
        inventory.getItem(0).setCount(inventory.getItem(0).getMaxStackSize() + 1);
        try {
            BodyPersistence.snapshot(original);
            helper.fail("an oversized stack must not replace the last readable snapshot");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue("body.save.invalid_item_count".equals(expected.getMessage()), "unexpected rejection");
        }

        var legacy = first(snapshot, "bodies");
        legacy.remove("equipment");
        legacy.remove("trusted");
        helper.assertTrue(BodyPersistence.restoreSnapshot(server, restored, snapshot),
                "older records may omit the optional lists");
        helper.assertTrue(restored.states().get(0).inventory().getItem(0).getCount() == 3, "kept count");
        helper.assertTrue(restored.appearance(id.toString()).filter(TEST_APPEARANCE::equals).isPresent(),
                "restoring a body must preserve its appearance");
        helper.succeed();
    }

    private static CompoundTag first(CompoundTag tag, String field) {
        return tag.getList(field, Tag.TAG_COMPOUND).getCompound(0);
    }

    private static void duplicate(CompoundTag body, String field) {
        body.getList(field, Tag.TAG_COMPOUND).add(first(body, field).copy());
    }

    private static void assertIncomplete(GameTestHelper helper, CompoundTag snapshot, String reason,
                                         Consumer<CompoundTag> damage) {
        CompoundTag copy = snapshot.copy();
        CompoundTag good = first(copy, "bodies");
        CompoundTag bad = good.copy();
        bad.putUUID("id", UUID.randomUUID());
        damage.accept(bad);
        copy.getList("bodies", Tag.TAG_COMPOUND).add(0, bad);

        var server = helper.getLevel().getServer();
        var restored = new BodyRegistry(server, FakePlayer::new, null);
        helper.assertFalse(BodyPersistence.restoreSnapshot(server, restored, copy),
                reason + " must block snapshot replacement");
        helper.assertTrue(restored.states().size() == 1, reason + " restored body count");
        var state = restored.states().get(0);
        helper.assertTrue(state.id().equals(good.getUUID("id")), reason + " restored UUID");
        var stack = state.inventory().getItem(0);
        helper.assertTrue(stack.is(Items.APPLE) && stack.getCount() == 3, reason + " must preserve valid inventory");
        helper.assertTrue(restored.equipment(state.id().toString(), EntitySlot.HEAD).is(Items.IRON_HELMET),
                reason + " must preserve valid equipment");
        helper.assertTrue(restored.appearance(state.id().toString()).filter(TEST_APPEARANCE::equals).isPresent(),
                reason + " must preserve valid appearance");
    }

    @GameTest(template = PLAZA, timeoutTicks = 200)
    public void humanItemsOnlyComeFromPlayerData(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var firstRegistry = new BodyRegistry(server, FakePlayer::new, null);
        var restored = new BodyRegistry(server, FakePlayer::new, null);
        var afterKick = new BodyRegistry(server, FakePlayer::new, null);
        Vec3 at = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var target = new ActorPosition(level.dimension().location().toString(), at.x, at.y, at.z);
        String id = firstRegistry.spawn(TianshuNeoForge.MOD_ID, "human", target).join().id();
        UUID uuid = UUID.fromString(id);
        try {
            firstRegistry.give(id, new ItemStack(Items.APPLE, 3));
            firstRegistry.setEquipment(id, EntitySlot.HEAD, new ItemStack(Items.IRON_HELMET));
            firstRegistry.setActiveSlot(id, 0);
            var online = BodyPersistence.snapshot(firstRegistry);
            var record = first(online, "bodies");
            helper.assertFalse(record.contains("inventory") || record.contains("equipment"),
                    "human items must be stored only in playerdata");
            firstRegistry.despawn(id);

            // A legacy equipment copy can be older than the player's own save.
            var stale = new CompoundTag();
            stale.putString("slot", EntitySlot.HEAD.name());
            stale.put("item", new ItemStack(Items.DIAMOND_HELMET).save(new CompoundTag()));
            var equipment = new ListTag();
            equipment.add(stale);
            record.put("equipment", equipment);
            helper.assertTrue(BodyPersistence.restoreSnapshot(server, restored, online),
                    "restore the online player");
            var player = server.getPlayerList().getPlayer(uuid);
            var state = restored.state(id).orElseThrow();
            helper.assertTrue(player != null && state.entity() == player
                            && state.inventory() == player.getInventory()
                            && state.inventory().getItem(0).is(Items.APPLE)
                            && state.inventory().getItem(0).getCount() == 3
                            && restored.equipment(id, EntitySlot.HEAD).is(Items.IRON_HELMET)
                            && restored.activeSlot(id) == 0,
                    "restoring a human must preserve the player's inventory and equipment");

            player.connection.disconnect(Component.empty());
            var offline = BodyPersistence.snapshot(restored);
            restored.despawn(id);
            helper.assertTrue(BodyPersistence.restoreSnapshot(server, afterKick, offline),
                    "restore the offline player");
            var dormant = afterKick.state(id).orElseThrow();
            helper.assertTrue(!dormant.shouldBeOnline() && !dormant.loaded() && dormant.inventory() == null
                            && server.getPlayerList().getPlayer(uuid) == null,
                    "a kicked human must remain offline across restarts");
        } finally {
            firstRegistry.despawn(id);
            restored.despawn(id);
            afterKick.despawn(id);
        }
        helper.succeed();
    }
}
