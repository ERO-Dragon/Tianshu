package com.rheinmetal.tianshu.neoforge.gametest;

import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.mc.body.BodyCarriers;
import java.util.Set;
import com.rheinmetal.tianshu.mc.body.BodyKind;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.neoforge.body.NeoForgeActionPlayers;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * A carrier that the world cannot name is a carrier the world cannot save.
 *
 * <p>Minecraft writes an entity as {@code EntityType.getKey(type)}; a type built and handed around without being
 * registered returns {@code null} there, so the entity renders, walks and answers tools for the whole session and then
 * silently fails to reach the region file. That is the difference between "the body was never saved" and "the registry
 * entry the save path needs is missing", and it is cheap to ask.</p>
 */
@GameTestHolder(TianshuGameTests.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CarrierRegistrationGameTests {

    @GameTest(template = "plaza")
    public void onlyWalkerHasNativeMovement(GameTestHelper helper) {
        if (!BodyKind.WALKER.movementModes().equals(Set.of(MoveMode.WALK))
                || !BodyKind.STAND.movementModes().isEmpty() || !BodyKind.MARKER.movementModes().isEmpty()) {
            helper.fail("only walking is native to the built-in carriers");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void lateCarrierKeepsItsVanillaState(GameTestHelper helper) {
        var level = helper.getLevel();
        var registry = new BodyRegistry(level.getServer(), new NeoForgeActionPlayers(), null, null);
        var id = UUID.randomUUID();
        var position = Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)));
        var state = registry.restored(id, BodyKind.STAND, "minecraft:armor_stand", null, null,
                TianshuGameTests.MOD_ID, false, null, level.dimension().location().toString(), position, false);
        registry.restore(state, -1);
        // Exercise more refreshes than the old replacement threshold while the chunk is already loaded.
        for (int tick = 0; tick < 120; tick++) {
            registry.refreshCarriers(level.getServer());
        }
        if (state.loaded() || level.getEntity(id) != null) {
            helper.fail("a missing carrier must remain pending");
            return;
        }
        ArmorStand original = new ArmorStand(EntityType.ARMOR_STAND, level);
        original.setUUID(id);
        original.setPos(position);
        original.setCustomName(Component.literal(id.toString()));
        if (!level.addFreshEntity(original)) {
            helper.fail("could not add the late carrier");
            return;
        }
        registry.refreshCarriers(level.getServer());
        if (state.entity() != original || !original.getName().getString().equals(id.toString())) {
            helper.fail("expected the original named carrier");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "plaza")
    public void everyCarrierTypeIsRegisteredUnderItsId(GameTestHelper helper) {
        ResourceLocation walker = ResourceLocation.fromNamespaceAndPath(TianshuGameTests.MOD_ID, "walker");
        if (!BuiltInRegistries.ENTITY_TYPE.containsKey(walker)) {
            throw new AssertionError(walker + " is not in the entity type registry, so nothing that carries it is saveable");
        }
        for (EntityType<?> type : BodyCarriers.types()) {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (key == null) {
                throw new AssertionError("carrier " + type + " has no registry key: the world cannot save its entities");
            }
            if (BuiltInRegistries.ENTITY_TYPE.get(key) != type) {
                throw new AssertionError("carrier " + key + " resolves to another type instance in the registry");
            }
        }
        helper.succeed();
    }
}