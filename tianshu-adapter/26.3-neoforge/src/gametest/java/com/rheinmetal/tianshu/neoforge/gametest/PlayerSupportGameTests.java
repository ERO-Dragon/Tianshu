package com.rheinmetal.tianshu.neoforge.gametest;

import com.rheinmetal.tianshu.api.game.ItemSlot;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.entity.EntitySpawnPort;
import com.rheinmetal.tianshu.api.entity.EquipRequest;
import com.rheinmetal.tianshu.api.entity.ItemUseTarget;
import com.rheinmetal.tianshu.api.entity.EntityMotionPort;
import com.rheinmetal.tianshu.api.entity.MoveMode;
import com.rheinmetal.tianshu.api.entity.MoveOptions;
import com.rheinmetal.tianshu.api.game.BlockMachinePort;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.BlockPlaceRequest;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.ContainerTransferRequest;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.game.BlockInspectPort;
import com.rheinmetal.tianshu.api.game.BlockInspectRequest;
import com.rheinmetal.tianshu.api.game.BlockInspectResult;
import com.rheinmetal.tianshu.api.game.CommandApprovals;
import com.rheinmetal.tianshu.api.game.CommandExecutionPort;
import com.rheinmetal.tianshu.api.game.CommandRequest;
import com.rheinmetal.tianshu.api.game.CommandResult;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.EntityInspectPort;
import com.rheinmetal.tianshu.api.game.EntityInspectRequest;
import com.rheinmetal.tianshu.api.game.EntityInspectResult;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;
import com.rheinmetal.tianshu.api.game.ItemInspectRequest;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.BlockInteractRequest;
import com.rheinmetal.tianshu.api.game.CraftPort;
import com.rheinmetal.tianshu.api.game.CraftableRecipe;
import com.rheinmetal.tianshu.api.game.CraftableRecipeList;
import com.rheinmetal.tianshu.api.game.CraftRequest;
import com.rheinmetal.tianshu.api.game.LocateRequest;
import com.rheinmetal.tianshu.api.game.LocateResult;
import com.rheinmetal.tianshu.api.game.MachineOpRequest;
import com.rheinmetal.tianshu.api.game.MachineOpResult;
import com.rheinmetal.tianshu.api.game.RecipeAvailabilityPort;
import com.rheinmetal.tianshu.api.game.RecipeQuery;
import com.rheinmetal.tianshu.api.game.RecipeQueryPort;
import com.rheinmetal.tianshu.api.game.WorldInfo;
import com.rheinmetal.tianshu.api.game.WorldInfoPort;
import com.rheinmetal.tianshu.api.game.WorldLocatePort;
import com.rheinmetal.tianshu.api.server.ServerActionResult;
import com.rheinmetal.tianshu.mc.ServerActions;
import com.rheinmetal.tianshu.mc.command.CommandExecutionSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The player-assistance operations, against a real server world.
 *
 * <p>The client bench can show that a bad request is refused; it cannot show that a good one happened, because the
 * effect lives in the world — items leave an inventory, a block appears, a furnace burns. That is what these assert:
 * the port calls the tools route to, then the world state afterwards.</p>
 *
 * <p>Every case drives the ports rather than the tools: the tool layer above is argument validation and routing, which
 * the bench already covers, while "did it actually move" is only answerable here. The futures complete on the server
 * thread, so nothing blocks — each case waits through the harness and asserts in a later tick.</p>
 */
public final class PlayerSupportGameTests {
    public void placingABlockPutsItInTheWorld(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        player.getInventory().add(new ItemStack(Items.DIRT, 8));
        BlockPos target = new BlockPos(2, 1, 2);
        BlockPos targetAbsolute = helper.absolutePos(target);
        BlockPlacePort port = port(BlockPlacePort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<Boolean> placed = new AtomicReference<>();
        AtomicReference<String> placedMessage = new AtomicReference<>("");
        port.place(ActorRef.player(player.getUUID().toString(), true),
                        new BlockPlaceRequest(targetAbsolute.getX(), targetAbsolute.getY(), targetAbsolute.getZ(),
                                "minecraft:dirt", com.rheinmetal.tianshu.api.entity.BlockFace.UP))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    placed.set(result.placed());
                    placedMessage.set(result.message());
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> placed.get() != null || refused.get() != null, "block.place"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("placing was refused: " + reasonOf(refused.get())));
                        return;
                    }
                    if (!Boolean.TRUE.equals(placed.get())) {
                        helper.fail(Component.literal("the port did not place it: " + placedMessage.get()));
                        return;
                    }
                    helper.assertBlockPresent(Blocks.DIRT, target);
                    if (player.getInventory().countItem(Items.DIRT) != 7) {
                        helper.fail(Component.literal("the block was placed but no item was consumed: dirt left = "
                                + player.getInventory().countItem(Items.DIRT)));
                    }
                })
                .thenSucceed();
    }
    public void transferringFromAContainerMovesTheStack(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        BlockPos chest = new BlockPos(1, 1, 1);
        helper.setBlock(chest, Blocks.CHEST);
        BaseContainerBlockEntity container = helper.getBlockEntity(chest, BaseContainerBlockEntity.class);
        container.setItem(0, new ItemStack(Items.DIAMOND, 5));
        ContainerTransferPort port = port(ContainerTransferPort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<Integer> moved = new AtomicReference<>();
        port.transfer(ActorRef.player(player.getUUID().toString(), true),
                        new ContainerTransferRequest(helper.absolutePos(chest).getX(),
                                helper.absolutePos(chest).getY(), helper.absolutePos(chest).getZ(),
                                0, 0, 5, true))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    moved.set(result.moved());
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> moved.get() != null || refused.get() != null, "container.transfer"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the transfer was refused: " + reasonOf(refused.get())));
                        return;
                    }
                    if (!Integer.valueOf(5).equals(moved.get())) {
                        helper.fail(Component.literal("moved " + moved.get() + " instead of 5"));
                        return;
                    }
                    if (!container.getItem(0).isEmpty()) {
                        helper.fail(Component.literal("the chest still holds " + container.getItem(0)));
                        return;
                    }
                    if (player.getInventory().countItem(Items.DIAMOND) != 5) {
                        helper.fail(Component.literal("the player did not receive the diamonds: "
                                + player.getInventory().countItem(Items.DIAMOND)));
                    }
                })
                .thenSucceed();
    }

    public void partialContainerTransferPreservesTheRemainder(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 63));
        BlockPos chest = new BlockPos(1, 1, 1);
        helper.setBlock(chest, Blocks.CHEST);
        BaseContainerBlockEntity container = helper.getBlockEntity(chest, BaseContainerBlockEntity.class);
        container.setItem(0, new ItemStack(Items.DIAMOND, 5));
        ContainerTransferPort port = port(ContainerTransferPort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<Integer> moved = new AtomicReference<>();
        BlockPos absoluteChest = helper.absolutePos(chest);
        port.transfer(ActorRef.player(player.getUUID().toString(), true),
                        new ContainerTransferRequest(absoluteChest.getX(), absoluteChest.getY(), absoluteChest.getZ(),
                                0, 0, 5, true))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    moved.set(result.moved());
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> moved.get() != null || refused.get() != null, "container.transfer.partial"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the partial transfer was refused: " + reasonOf(refused.get())));
                        return;
                    }
                    if (!Integer.valueOf(1).equals(moved.get())) {
                        helper.fail(Component.literal("the transfer should have moved 1 item, got " + moved.get()));
                        return;
                    }
                    if (container.getItem(0).getCount() != 4
                            || player.getInventory().getItem(0).getCount() != 64) {
                        helper.fail(Component.literal("the partial transfer did not conserve the item count"));
                    }
                })
                .thenSucceed();
    }

    public void partialTransferToAContainerPreservesTheRemainder(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 5));
        BlockPos chest = new BlockPos(1, 1, 1);
        helper.setBlock(chest, Blocks.CHEST);
        BaseContainerBlockEntity container = helper.getBlockEntity(chest, BaseContainerBlockEntity.class);
        container.setItem(0, new ItemStack(Items.DIAMOND, 63));
        ContainerTransferPort port = port(ContainerTransferPort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<Integer> moved = new AtomicReference<>();
        BlockPos absoluteChest = helper.absolutePos(chest);
        port.transfer(ActorRef.player(player.getUUID().toString(), true),
                        new ContainerTransferRequest(absoluteChest.getX(), absoluteChest.getY(), absoluteChest.getZ(),
                                0, 0, 5, false))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    moved.set(result.moved());
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> moved.get() != null || refused.get() != null, "container.transfer.partial"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the partial transfer was refused: " + reasonOf(refused.get())));
                        return;
                    }
                    if (!Integer.valueOf(1).equals(moved.get())) {
                        helper.fail(Component.literal("the transfer should have moved 1 item, got " + moved.get()));
                        return;
                    }
                    if (container.getItem(0).getCount() != 64
                            || player.getInventory().getItem(0).getCount() != 4) {
                        helper.fail(Component.literal("the partial transfer did not conserve the item count"));
                    }
                })
                .thenSucceed();
    }

    public void craftingAtATableConsumesTheIngredients(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        helper.setBlock(new BlockPos(1, 1, 1), Blocks.CRAFTING_TABLE);
        player.getInventory().add(new ItemStack(Items.OAK_PLANKS, 3));
        player.getInventory().add(new ItemStack(Items.STICK, 2));
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);
        RecipeQueryPort recipes = port(RecipeQueryPort.class, helper);
        CraftPort craft = port(CraftPort.class, helper);

        var checks = recipes.query(new RecipeQuery("minecraft:wooden_pickaxe", 1))
                .thenCompose(found -> {
                    helper.assertFalse(found.isEmpty(), "missing wooden pickaxe recipe");
                    return craft.craft(actor, new CraftRequest(found.getFirst().id()));
                })
                .thenAccept(result -> {
                    helper.assertTrue(result.crafted(), result.message());
                    helper.assertValueEqual(result.itemId(), "minecraft:wooden_pickaxe", "crafted item");
                    helper.assertValueEqual(player.getInventory().countItem(Items.WOODEN_PICKAXE), 1, "pickaxes");
                    helper.assertValueEqual(player.getInventory().countItem(Items.OAK_PLANKS), 0, "remaining planks");
                    helper.assertValueEqual(player.getInventory().countItem(Items.STICK), 0, "remaining sticks");
                });
        succeedAfter(helper, checks, "recipe query and crafting");
    }

    public void craftingWithoutATableRespectsThePlayerGrid(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        player.getInventory().add(new ItemStack(Items.OAK_PLANKS, 4));
        player.getInventory().add(new ItemStack(Items.STICK, 2));
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);
        RecipeAvailabilityPort recipes = port(RecipeAvailabilityPort.class, helper);
        CraftPort craft = port(CraftPort.class, helper);

        var checks = recipes.available(actor, 64).thenCompose(available -> {
            CraftableRecipe pickaxe = recipeFor(available, "minecraft:wooden_pickaxe");
            CraftableRecipe table = recipeFor(available, "minecraft:crafting_table");
            helper.assertTrue(pickaxe.needsTable(), "the pickaxe must be listed as a table recipe");
            helper.assertFalse(table.needsTable(), "the crafting table must fit the player grid");
            return craft.craft(actor, new CraftRequest(pickaxe.recipeId())).thenCompose(refused -> {
                helper.assertFalse(refused.crafted(), "a pickaxe needs a nearby table");
                helper.assertValueEqual(player.getInventory().countItem(Items.OAK_PLANKS), 4, "planks after refusal");
                helper.assertValueEqual(player.getInventory().countItem(Items.STICK), 2, "sticks after refusal");
                return craft.craft(actor, new CraftRequest(table.recipeId()));
            });
        }).thenAccept(result -> {
            helper.assertTrue(result.crafted(), result.message());
            helper.assertValueEqual(result.itemId(), "minecraft:crafting_table", "crafted item");
            helper.assertValueEqual(player.getInventory().countItem(Items.CRAFTING_TABLE), 1, "tables");
            helper.assertValueEqual(player.getInventory().countItem(Items.OAK_PLANKS), 0, "remaining planks");
            helper.assertValueEqual(player.getInventory().countItem(Items.STICK), 2, "unused sticks");
        });
        succeedAfter(helper, checks, "crafting without a table");
    }

    public void aFurnaceBurnsFuelIntoOutput(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        BlockPos furnace = new BlockPos(1, 1, 1);
        helper.setBlock(furnace, Blocks.FURNACE);
        player.getInventory().add(new ItemStack(Items.COAL, 4));
        player.getInventory().add(new ItemStack(Items.RAW_IRON, 2));
        BlockMachinePort port = port(BlockMachinePort.class, helper);
        BlockPos at = helper.absolutePos(furnace);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);

        var checks = port.operate(actor, new MachineOpRequest(at.getX(), at.getY(), at.getZ(), "insert_fuel", 0))
                .thenCompose(fuel -> {
                    assertMoved(helper, fuel, "minecraft:coal", 4);
                    return port.operate(actor, insertInput(at, 1));
                })
                .thenAccept(input -> assertMoved(helper, input, "minecraft:raw_iron", 2))
                // Allow the first smelt to finish (200 ticks) before the second one completes.
                .thenComposeAsync(ignored -> port.operate(actor,
                                new MachineOpRequest(at.getX(), at.getY(), at.getZ(), "take_output", 0)),
                        task -> helper.runAfterDelay(240, task))
                .thenAccept(output -> {
                    assertMoved(helper, output, "minecraft:iron_ingot", 1);
                    helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 1, "ingots");
                });
        succeedAfter(helper, checks, "furnace operations");
    }

    public void specializedFurnacesAcceptOnlyTheirOwnRecipes(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        var inventory = player.getInventory();
        inventory.setItem(0, new ItemStack(Items.RAW_IRON));
        inventory.setItem(1, new ItemStack(Items.BEEF));
        var smoker = new BlockPos(1, 1, 1);
        var blastFurnace = new BlockPos(2, 1, 1);
        helper.setBlock(smoker, Blocks.SMOKER);
        helper.setBlock(blastFurnace, Blocks.BLAST_FURNACE);
        BlockMachinePort port = port(BlockMachinePort.class, helper);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);

        var checks = port.operate(actor, insertInput(helper.absolutePos(smoker), 0))
                .thenCompose(refused -> {
                    helper.assertValueEqual(refused.moved(), 0, "raw iron in a smoker");
                    helper.assertValueEqual(inventory.countItem(Items.RAW_IRON), 1, "iron after refusal");
                    return port.operate(actor, insertInput(helper.absolutePos(blastFurnace), 1));
                })
                .thenCompose(refused -> {
                    helper.assertValueEqual(refused.moved(), 0, "beef in a blast furnace");
                    helper.assertValueEqual(inventory.countItem(Items.BEEF), 1, "beef after refusal");
                    return port.operate(actor, insertInput(helper.absolutePos(smoker), 1));
                })
                .thenCompose(input -> {
                    assertMoved(helper, input, "minecraft:beef", 1);
                    return port.operate(actor, insertInput(helper.absolutePos(blastFurnace), 0));
                })
                .thenAccept(input -> assertMoved(helper, input, "minecraft:raw_iron", 1));
        succeedAfter(helper, checks, "smoker and blast furnace recipes");
    }

    private static MachineOpRequest insertInput(BlockPos at, int slot) {
        return new MachineOpRequest(at.getX(), at.getY(), at.getZ(), "insert_input", slot);
    }

    private static void assertMoved(GameTestHelper helper, MachineOpResult result, String item, int count) {
        helper.assertValueEqual(result.itemId(), item, result.operation() + " item");
        helper.assertValueEqual(result.moved(), count, result.operation() + " count");
    }

    public void interactingWithABlockTogglesIt(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        BlockPos pos = new BlockPos(1, 1, 1);
        // The lever is given its whole state on purpose: setBlock with the default state puts a wall lever in the air,
        // which drops off before the interaction ever runs and would look like a failure of the port.
        helper.setBlock(pos, Blocks.LEVER.defaultBlockState()
                .setValue(LeverBlock.FACE, AttachFace.FLOOR)
                .setValue(LeverBlock.FACING, Direction.NORTH)
                .setValue(LeverBlock.POWERED, Boolean.FALSE));
        BlockPos at = helper.absolutePos(pos);
        BlockInteractPort port = port(BlockInteractPort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<Boolean> interacted = new AtomicReference<>();
        port.interact(player.getUUID().toString(), new BlockInteractRequest(at.getX(), at.getY(), at.getZ()))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    interacted.set(result.interacted());
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> interacted.get() != null || refused.get() != null, "block.interact"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the interaction was refused: " + reasonOf(refused.get())));
                        return;
                    }
                    if (!Boolean.TRUE.equals(interacted.get())) {
                        helper.fail(Component.literal("the port did not interact"));
                        return;
                    }
                    if (!helper.getBlockState(pos).getValue(LeverBlock.POWERED)) {
                        helper.fail(Component.literal("the port reported an interaction but the lever did not toggle"));
                    }
                })
                .thenSucceed();
    }
    public void walkerReachesBothEndsOfAFlatPath(GameTestHelper helper) {
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 1, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 2, z), Blocks.AIR);
            }
        }
        BlockPos at = helper.absolutePos(new BlockPos(0, 1, 1));
        String dimension = helper.getLevel().dimension().identifier().toString();
        ActorPosition start = new ActorPosition(dimension, at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        ActorPosition end = new ActorPosition(dimension, start.x() + 2, start.y(), start.z());
        EntitySpawnPort spawn = port(EntitySpawnPort.class, helper);
        EntityMotionPort motion = port(EntityMotionPort.class, helper);
        var body = spawn.spawn(TianshuGameTests.MOD_ID, "custom", start).join();
        ActorRef actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
        MoveOptions walk = new MoveOptions(MoveMode.WALK, 0.5);
        helper.runAfterDelay(3, () -> {
            var roundTrip = motion.move(actor, end, walk).thenCompose(out -> {
                if (out.outcome() != ActionOutcome.DONE) throw new IllegalStateException(out.detail());
                return motion.move(actor, start, walk);
            });
            helper.startSequence().thenWaitUntil(await(roundTrip::isDone, "round trip")).thenExecute(() -> {
                try {
                    if (roundTrip.isCompletedExceptionally()) {
                        helper.fail(Component.literal(roundTrip.handle((value, failure) -> reasonOf(failure)).join()));
                        return;
                    }
                    var arrival = roundTrip.join();
                    ActorPosition here = body.position();
                    double dx = here.x() - start.x(), dy = here.y() - start.y(), dz = here.z() - start.z();
                    if (arrival.outcome() != ActionOutcome.DONE || dx * dx + dy * dy + dz * dz > 0.25) {
                        helper.fail(Component.literal("walker ended at " + here + ": " + arrival.detail()));
                    }
                } finally {
                    spawn.release(TianshuGameTests.MOD_ID, body.id());
                }
            }).thenSucceed();
        });
    }
    public void aBodyUsesTheItemInItsHand(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        EntitySpawnPort spawn = port(EntitySpawnPort.class, helper);
        BlockPos at = helper.absolutePos(new BlockPos(0, 1, 0));
        EntityActor body;
        try {
            body = spawn.spawn(TianshuGameTests.MOD_ID, "custom",
                            new ActorPosition(helper.getLevel().dimension().identifier().toString(),
                                    at.getX() + 0.5D, at.getY(), at.getZ() + 0.5D))
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception refused) {
            helper.fail(Component.literal("the body could not be spawned: " + reasonOf(refused)));
            return;
        }
        try {
            // The item has to arrive by the body's own route: drop it in the world, pick it up, put it in the hand. An
            // inventory written from the outside would prove nothing about the ports.
            helper.getLevel().addFreshEntity(new ItemEntity(helper.getLevel(),
                    at.getX() + 0.5D, at.getY() + 0.2D, at.getZ() + 0.5D,
                    new ItemStack(Items.SNOWBALL, 4)));
            ActorRef actor = ActorRef.body(body.id(), ToolCaller.mod(TianshuGameTests.MOD_ID));
            var actions = EntityActors.actions(actor);
            AtomicReference<Throwable> refused = new AtomicReference<>();
            AtomicReference<Integer> step = new AtomicReference<>(0);
            actions.pickup( 2).whenComplete((picked, error) -> {
                if (error != null) {
                    refused.set(error);
                    return;
                }
                actions.equip( new EquipRequest(0, EntitySlot.MAIN_HAND)).whenComplete((equipped, equipError) -> {
                    if (equipError != null) {
                        refused.set(equipError);
                        return;
                    }
                    actions.use( ItemUseTarget.Air.INSTANCE, 0).whenComplete((used, useError) -> {
                        if (useError != null) {
                            refused.set(useError);
                            return;
                        }
                        if (used.outcome() == ActionOutcome.DONE) {
                            step.set(1);
                        } else {
                            refused.set(new AssertionError("item.use ended as " + used.outcome()
                                    + ": " + used.detail()));
                        }
                    });
                });
            });
            helper.startSequence()
                    .thenWaitUntil(await(() -> step.get() == 1 || refused.get() != null, "item.use"))
                    .thenExecute(() -> {
                        if (refused.get() != null) {
                            helper.fail(Component.literal("using the item failed: " + reasonOf(refused.get())));
                            return;
                        }
                        // A thrown snowball is the world evidence: the item left the hand and became an entity.
                        List<Snowball> thrown = helper.getLevel().getEntitiesOfClass(Snowball.class,
                                new AABB(at).inflate(16.0D));
                        if (thrown.isEmpty()) {
                            helper.fail(Component.literal("the body reported a use but no snowball exists in the world"));
                        }
                    })
                    .thenSucceed();
        } finally {
            try {
                spawn.release(TianshuGameTests.MOD_ID, body.id()).get(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // The verdict is already decided above.
            }
        }
    }
    public void inspectingABlockReadsWhatItHoldsWithoutOpeningIt(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        BlockPos chest = new BlockPos(1, 1, 1);
        helper.setBlock(chest, Blocks.CHEST);
        BaseContainerBlockEntity container = helper.getBlockEntity(chest, BaseContainerBlockEntity.class);
        container.setItem(0, new ItemStack(Items.DIAMOND, 5));
        container.setItem(3, new ItemStack(Items.OAK_LOG, 2));
        BlockPos at = helper.absolutePos(chest);
        BlockInspectPort port = port(BlockInspectPort.class, helper);

        AtomicReference<Throwable> refused = new AtomicReference<>();
        AtomicReference<BlockInspectResult> read = new AtomicReference<>();
        port.inspect(ActorRef.player(player.getUUID().toString(), true),
                        new BlockInspectRequest(at.getX(), at.getY(), at.getZ()))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        refused.set(error);
                        return;
                    }
                    read.set(result);
                });

        helper.startSequence()
                .thenWaitUntil(await(() -> read.get() != null || refused.get() != null, "block.inspect"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the block could not be read: " + reasonOf(refused.get())));
                        return;
                    }
                    BlockInspectResult result = read.get();
                    if (!"minecraft:chest".equals(result.blockId())) {
                        helper.fail(Component.literal("read " + result.blockId() + " instead of a chest"));
                        return;
                    }
                    // The failure this guards against: an id and a state with nothing inside, which is what a
                    // GUI-bound read gives a caller that never opened the menu.
                    if (result.items().size() != 2) {
                        helper.fail(Component.literal("expected two occupied slots, got " + result.items().size() + ": " + result.items()));
                        return;
                    }
                    if (!result.items().stream().anyMatch(entry -> entry.index() == 0
                            && "minecraft:diamond".equals(entry.itemId()) && entry.count() == 5)) {
                        helper.fail(Component.literal("the diamonds in slot 0 were not reported: " + result.items()));
                        return;
                    }
                    if (result.energy().present()) {
                        helper.fail(Component.literal("a vanilla chest reported an energy buffer: " + result.energy()));
                    }
                })
                .thenSucceed();
    }
    public void readingAnActorsOwnStateReportsLiveHealth(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        ActorStatusPort port = port(ActorStatusPort.class, helper);
        String actorId = player.getUUID().toString();

        // The read is taken twice on purpose: the second one is after the body's state was changed, so a status that was
        // cached once or filled with defaults cannot pass. Health is set rather than dealt as damage because a mock
        // player is invulnerable, and "damage did nothing" would test the harness instead of the read.
        ActorStatus first = awaitStatus(helper, port, actorId);
        player.setHealth(15.0F);
        player.getFoodData().setFoodLevel(4);
        ActorStatus afterChange = awaitStatus(helper, port, actorId);

        if (!actorId.equals(afterChange.id())) {
            helper.fail(Component.literal("read status for " + afterChange.id() + " instead of the player"));
            return;
        }
        if (!"survival".equals(afterChange.gameMode())) {
            helper.fail(Component.literal("expected survival, read " + afterChange.gameMode()));
            return;
        }
        if (!afterChange.alive()) {
            helper.fail(Component.literal("the player is alive but the status says otherwise"));
            return;
        }
        if (!(first.health() > afterChange.health())) {
            helper.fail(Component.literal("health did not follow the change: " + first.health() + " then " + afterChange.health()));
        }
        if (afterChange.health() != 15.0F) {
            helper.fail(Component.literal("health was set to 15 but the status reads " + afterChange.health()));
            return;
        }
        if (afterChange.foodLevel() != 4) {
            helper.fail(Component.literal("hunger was set to 4 but the status reads " + afterChange.foodLevel()));
        }
        if (afterChange.dimension().isBlank()) {
            helper.fail(Component.literal("the status has no dimension"));
        }
    }
    public void readingTheWorldAroundAnActorReportsItsPositionAndTime(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        WorldInfoPort port = port(WorldInfoPort.class, helper);
        String expectedDimension = player.level().dimension().identifier().toString();

        AtomicReference<WorldInfo> read = new AtomicReference<>();
        AtomicReference<Throwable> refused = new AtomicReference<>();
        port.info(ActorRef.player(player.getUUID().toString(), true)).whenComplete((info, error) -> {
            if (error != null) {
                refused.set(error);
                return;
            }
            read.set(info);
        });
        helper.startSequence()
                .thenWaitUntil(await(() -> read.get() != null || refused.get() != null, "world.info"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the world could not be read: " + reasonOf(refused.get())));
                        return;
                    }
                    WorldInfo info = read.get();
                    if (!expectedDimension.equals(info.dimension())) {
                        helper.fail(Component.literal("read dimension " + info.dimension() + " instead of " + expectedDimension));
                        return;
                    }
                    if (info.biome().isBlank()) {
                        helper.fail(Component.literal("the world read has no biome"));
                        return;
                    }
                    if (info.difficulty().isBlank()) {
                        helper.fail(Component.literal("the world read has no difficulty"));
                        return;
                    }
                    if (info.lightLevel() < 0 || info.lightLevel() > 15) {
                        helper.fail(Component.literal("light level out of range: " + info.lightLevel()));
                    }
                })
                .thenSucceed();
    }

    private static ActorStatus awaitStatus(GameTestHelper helper, ActorStatusPort port, String actorId) {
        AtomicReference<ActorStatus> read = new AtomicReference<>();
        AtomicReference<Throwable> refused = new AtomicReference<>();
        port.status(ActorRef.player(actorId, true)).whenComplete((status, error) -> {
            if (error != null) {
                refused.set(error);
                return;
            }
            read.set(status);
        });
        helper.startSequence()
                .thenWaitUntil(await(() -> read.get() != null || refused.get() != null, "body.status"))
                .thenExecute(() -> {
                    if (refused.get() != null) {
                        helper.fail(Component.literal("the status could not be read: " + reasonOf(refused.get())));
                    }
                })
                .thenSucceed();
        return read.get();
    }
    public void locatingReportsWhatItSearchedAndWhatItFound(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        WorldLocatePort port = port(WorldLocatePort.class, helper);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);
        String here = helper.getLevel().getBiome(helper.absolutePos(new BlockPos(0, 1, 0))).unwrapKey()
                .map(key -> key.identifier().toString())
                .orElse("");

        var position = player.blockPosition();
        var chunk = helper.getLevel().getChunkSource().getChunkNow(position.getX() >> 4, position.getZ() >> 4);
        // 26.4 asks the chunk in block coordinates; the quart shift this used to do is now the chunk's own work.
        String storedBiome = chunk.getNoiseBiome(position.getX() >> 2, position.getY() >> 2, position.getZ() >> 2)
                .unwrapKey().orElseThrow().identifier().toString();
        var known = port.locate(actor, new LocateRequest("", storedBiome, 64, LocateRequest.Scope.GENERATED));
        var unknown = port.locate(actor, new LocateRequest("tianshu:no_such_structure", "", 64, LocateRequest.Scope.WORLD));
        var both = port.locate(actor, new LocateRequest("minecraft:village_plains", here, 64, LocateRequest.Scope.WORLD));
        var tooFar = port.locate(actor, new LocateRequest("", here, LocateRequest.MAX_RADIUS_BLOCKS + 1, LocateRequest.Scope.WORLD));
        var local = port.locate(actor, new LocateRequest("", here, LocateRequest.MAX_RADIUS_BLOCKS, LocateRequest.Scope.WORLD));
        var cancelled = port.locate(actor, new LocateRequest("", here, 64, LocateRequest.Scope.WORLD), () -> true);
        helper.startSequence()
                .thenWaitUntil(await(() -> unknown.isDone() && both.isDone() && tooFar.isDone()
                        && known.isDone() && local.isDone() && cancelled.isDone(), "world.locate"))
                .thenExecute(() -> {
                    if (unknown.join().searched() || both.join().searched() || tooFar.join().searched()) {
                        helper.fail(Component.literal("invalid locate requests must be refused"));
                    }
                    if (!known.join().found() || known.join().distanceBlocks() != 0 || known.join().sampled() != 1) {
                        helper.fail(Component.literal("the generated-chunk search missed the stored biome at the actor"));
                    }
                    LocateResult biome = local.join();
                    if (!biome.found() || biome.sampled() != 1 || biome.distanceBlocks() != 0
                            || !player.blockPosition().equals(new BlockPos(biome.x(), biome.y(), biome.z()))) {
                        helper.fail(Component.literal("expected the biome at the actor to be the first sample: " + biome));
                    }
                    if (!cancelled.isCancelled()) {
                        helper.fail(Component.literal("a cancelled locate should stop before sampling"));
                    }
                })
                .thenSucceed();
    }
    public void listingWhatTheBodyCouldCraftMatchesItsInventory(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        RecipeAvailabilityPort port = port(RecipeAvailabilityPort.class, helper);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);

        var checks = port.available(actor, 20).thenCompose(empty -> {
            helper.assertTrue(empty.recipes().isEmpty(), "an empty inventory should have no craftable recipes");
            player.getInventory().add(new ItemStack(Items.OAK_PLANKS, 8));
            return port.available(actor, 64);
        }).thenCompose(withPlanks -> {
            helper.assertFalse(recipeFor(withPlanks, "minecraft:stick").needsTable(), "sticks fit a 2x2 grid");
            helper.assertFalse(recipeFor(withPlanks, "minecraft:crafting_table").needsTable(), "a table fits a 2x2 grid");
            player.getInventory().add(new ItemStack(Items.STICK, 4));
            return port.available(actor, 64);
        }).thenCompose(withSticks -> {
            helper.assertTrue(recipeFor(withSticks, "minecraft:wooden_pickaxe").needsTable(), "a pickaxe needs a table");
            return port.available(actor, 1);
        }).thenAccept(one -> {
            helper.assertValueEqual(one.recipes().size(), 1, "recipe limit");
            helper.assertTrue(one.truncated(), "a capped answer should be marked truncated");
        });
        succeedAfter(helper, checks, "craft.available");
    }

    private static CraftableRecipe recipeFor(CraftableRecipeList available, String output) {
        return available.recipes().stream()
                .filter(recipe -> output.equals(recipe.outputItemId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("missing recipe for " + output + " in " + available.recipes()));
    }

    private static void succeedAfter(GameTestHelper helper, CompletableFuture<Void> checks, String operation) {
        var outcome = checks.handle((ignored, error) -> error);
        helper.startSequence()
                .thenWaitUntil(await(outcome::isDone, operation))
                .thenExecute(() -> {
                    Throwable failure = outcome.join();
                    if (failure != null) {
                        helper.fail(reasonOf(failure));
                    }
                })
                .thenSucceed();
    }

    public void readingAnEntityAndAStackReportsWhatDecisionsNeed(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        EntityInspectPort entityPort = port(EntityInspectPort.class, helper);
        ItemInspectPort itemPort = port(ItemInspectPort.class, helper);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);

        // The entity half: the player is the one entity the test always has, and it is a living entity with health.
        AtomicReference<EntityInspectResult> entityRead = new AtomicReference<>();
        entityPort.inspect(actor, new EntityInspectRequest(player.getUUID().toString()))
                .whenComplete((read, error) -> entityRead.set(read));
        if (entityRead.get() == null || !entityRead.get().read()) {
            helper.fail(Component.literal("the player could not be inspected: "
                    + (entityRead.get() == null ? "no answer" : entityRead.get().message())));
            return;
        }
        if (!"minecraft:player".equals(entityRead.get().typeId())) {
            helper.fail(Component.literal("read type " + entityRead.get().typeId() + " instead of a player"));
            return;
        }
        if (entityRead.get().health() != entityRead.get().maxHealth()) {
            helper.fail(Component.literal("a fresh player should be at full health: "
                    + entityRead.get().health() + "/" + entityRead.get().maxHealth()));
            return;
        }
        if (entityRead.get().baby() || entityRead.get().tamed()) {
            helper.fail(Component.literal("a player was reported as a baby or as tamed"));
            return;
        }

        // The stack half: a used pickaxe must report what is left, which is the number the decision needs.
        ItemStack pickaxe = new ItemStack(Items.STONE_PICKAXE);
        pickaxe.setDamageValue(3);
        player.getInventory().setItem(0, pickaxe);
        AtomicReference<ItemInspectResult> itemRead = new AtomicReference<>();
        itemPort.inspect(actor, new ItemInspectRequest(ItemSlot.of(0))).whenComplete((read, error) -> itemRead.set(read));
        if (itemRead.get() == null || !itemRead.get().read()) {
            helper.fail(Component.literal("the pickaxe could not be inspected: "
                    + (itemRead.get() == null ? "no answer" : itemRead.get().message())));
            return;
        }
        if (!itemRead.get().damageable() || itemRead.get().damage() != 3) {
            helper.fail(Component.literal("damage was not reported: damageable=" + itemRead.get().damageable()
                    + " damage=" + itemRead.get().damage()));
            return;
        }
        if (itemRead.get().remainingDurability() != itemRead.get().maxDamage() - 3) {
            helper.fail(Component.literal("remaining durability is wrong: " + itemRead.get().remainingDurability()
                    + " of " + itemRead.get().maxDamage()));
            return;
        }

        // An empty slot is a refusal with a reason, not a stack with no name.
        AtomicReference<ItemInspectResult> emptyRead = new AtomicReference<>();
        itemPort.inspect(actor, new ItemInspectRequest(ItemSlot.of(5))).whenComplete((read, error) -> emptyRead.set(read));
        if (emptyRead.get() == null || emptyRead.get().read() || emptyRead.get().message().isBlank()) {
            helper.fail(Component.literal("an empty slot did not come back as a refusal with a reason"));
            return;
        }
        // Every read here completes inline on this thread (server.execute runs the task when it is already the server
        // thread), so the assertions above ran against real answers and the test can end.
        helper.succeed();
    }
    public void aCommandRunsOnlyAfterAnOperatorApprovesThatExactLine(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        // The source is built with the level an operator would configure; the packaged default is 0 (a plain player),
        // which would make "time" look like an unknown command rather than a forbidden one.
        CommandExecutionPort port = new CommandExecutionSource(
                helper.getLevel().getServer(), CommandApprovals.shared(), () -> 2);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);
        ServerLevel level = player.level();

        // First call: nothing runs, and it says so with a token. A world change here would mean the approval is a
        // formality.
        CommandResult asked = awaitCommand(helper, port, actor, CommandRequest.pending("time set day"));
        if (asked.status() != CommandResult.Status.PENDING_APPROVAL || asked.approvalToken().isBlank()) {
            helper.fail(Component.literal("the first call did not ask for approval: " + asked));
            return;
        }

        // Retrying without the operator's yes must still not run.
        CommandResult unapproved = awaitCommand(helper, port, actor,
                CommandRequest.pending("time set day").withApproval(asked.approvalToken()));
        if (unapproved.status() != CommandResult.Status.REJECTED) {
            helper.fail(Component.literal("an unapproved token ran the command: " + unapproved));
            return;
        }

        CommandApprovals.shared().approve(asked.approvalToken());
        CommandResult ran = awaitCommand(helper, port, actor,
                CommandRequest.pending("time set day").withApproval(asked.approvalToken()));
        if (!ran.ran()) {
            helper.fail(Component.literal("an approved command did not run: " + ran.status() + " " + ran.message()));
            return;
        }
        long dayTime = level.getDefaultClockTime() % net.minecraft.SharedConstants.TICKS_PER_GAME_DAY;
        if (dayTime != 1000L) {
            helper.fail(Component.literal("the command ran but the world did not change: dayTime=" + dayTime));
            return;
        }

        // And the token is burned: the same approval cannot run a second command.
        CommandResult again = awaitCommand(helper, port, actor,
                CommandRequest.pending("time set day").withApproval(asked.approvalToken()));
        if (again.status() != CommandResult.Status.REJECTED) {
            helper.fail(Component.literal("a consumed approval ran again: " + again));
            return;
        }
        helper.succeed();
    }

    public void worldQueriesRespectTheBuildCeiling(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        ServerLevel level = helper.getLevel();
        int top = level.getMaxY();
        player.setNoGravity(true);
        player.absSnapTo(player.getX(), top + 2, player.getZ(), 0, 0);
        var actor = ActorRef.player(player.getUUID().toString(), true);
        int x = player.getBlockX();
        int z = player.getBlockZ();
        var inspect = port(BlockInspectPort.class, helper);
        var inside = inspect.inspect(actor, new BlockInspectRequest(x, top, z));
        var outside = inspect.inspect(actor, new BlockInspectRequest(x, top + 1, z));

        var locate = port(WorldLocatePort.class, helper);
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        // 26.4 asks the chunk in block coordinates; the quart shift this used to do is now the chunk's own work.
        String stored = chunk.getNoiseBiome(x >> 2, top >> 2, z >> 2).unwrapKey().orElseThrow().identifier().toString();
        String world = level.getBiome(player.blockPosition().atY(top)).unwrapKey().orElseThrow().identifier().toString();
        var known = locate.locate(actor, new LocateRequest("", stored, 1, LocateRequest.Scope.GENERATED));
        var predicted = locate.locate(actor, new LocateRequest("", world, 1, LocateRequest.Scope.WORLD));
        helper.startSequence()
                .thenWaitUntil(await(() -> inside.isDone() && outside.isDone() && known.isDone() && predicted.isDone(),
                        "queries at the build ceiling"))
                .thenExecute(() -> {
                    helper.assertTrue(inside.join().inspected() && !outside.join().inspected(),
                            Component.literal("the top block is the last valid position"));
                    for (LocateResult result : List.of(known.join(), predicted.join())) {
                        helper.assertTrue(result.found() && result.y() == top,
                                Component.literal("a biome match should report the sampled height: " + result));
                    }
                })
                .thenSucceed();
    }

    public void timeFollowsTheDimensionClock(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var overworld = server.overworld();
        var end = server.getLevel(Level.END);
        var nether = server.getLevel(Level.NETHER);
        var actions = new ServerActions();
        var overworldClock = overworld.dimensionType().defaultClock().orElseThrow();
        var endClock = end.dimensionType().defaultClock().orElseThrow();
        long overworldTime = overworld.getDefaultClockTime();
        long endTime = end.getDefaultClockTime();
        try {
            var endPlayer = FakePlayerFactory.getMinecraft(end);
            var set = actions.execute(endPlayer, "set_time", Map.of("time", "ticks:1234"));
            helper.assertTrue(set.status() == ServerActionResult.Status.OK && end.getDefaultClockTime() == 1234,
                    Component.literal("numeric time must update the End clock"));
            var missingMarker = actions.execute(endPlayer, "set_time", Map.of("time", "noon"));
            helper.assertTrue(missingMarker.status() == ServerActionResult.Status.UNAVAILABLE
                            && end.getDefaultClockTime() == 1234,
                    Component.literal("the End has no overworld noon marker"));
            var missingClock = actions.execute(FakePlayerFactory.getMinecraft(nether), "set_time",
                    Map.of("time", "ticks:456"));
            helper.assertTrue(missingClock.status() == ServerActionResult.Status.UNAVAILABLE
                            && nether.getDefaultClockTime() == 0 && overworld.getDefaultClockTime() == overworldTime,
                    Component.literal("a dimension without a clock must not fall back to the overworld"));
            var noon = actions.execute(FakePlayerFactory.getMinecraft(overworld), "set_time", Map.of("time", "noon"));
            helper.assertTrue(noon.status() == ServerActionResult.Status.OK
                            && overworld.getDefaultClockTime() % net.minecraft.SharedConstants.TICKS_PER_GAME_DAY == 6000
                            && end.getDefaultClockTime() == 1234,
                    Component.literal("noon must move only the overworld clock"));
        } finally {
            server.clockManager().setTotalTicks(endClock, endTime);
            server.clockManager().setTotalTicks(overworldClock, overworldTime);
        }
        helper.succeed();
    }

    public void approvedCommandsReportTheDispatchResult(GameTestHelper helper) {
        ServerPlayer player = mockPlayer(helper);
        ActorRef actor = ActorRef.player(player.getUUID().toString(), true);
        var server = helper.getLevel().getServer();
        var operator = new CommandExecutionSource(server, CommandApprovals.shared(), () -> 2);
        var limited = new CommandExecutionSource(server, CommandApprovals.shared(), () -> 0);
        for (CommandResult result : List.of(
                runApproved(helper, operator, actor, "time set"),
                runApproved(helper, limited, actor, "time set day"),
                runApproved(helper, operator, actor, "return fail"),
                runApproved(helper, operator, actor, "execute unless entity @s run return 1"))) {
            helper.assertTrue(result.status() == CommandResult.Status.REJECTED && !result.message().isBlank(),
                    Component.literal("expected a refusal with the dispatch error: " + result));
        }
        CommandResult zero = runApproved(helper, operator, actor, "return 0");
        helper.assertTrue(zero.ran() && "0".equals(zero.output()),
                Component.literal("lost a successful zero: " + zero));
        CommandResult function = runApproved(helper, operator, actor, "function tianshu_ferry:no_return");
        helper.assertTrue(function.ran() && player.entityTags().contains("ran_no_return"),
                Component.literal("a function can run without returning a value: " + function));
        helper.succeed();
    }

    private static CommandResult runApproved(GameTestHelper helper, CommandExecutionPort port, ActorRef actor, String line) {
        CommandRequest request = CommandRequest.pending(line);
        CommandResult pending = awaitCommand(helper, port, actor, request);
        helper.assertTrue(CommandApprovals.shared().approve(pending.approvalToken()), Component.literal("could not approve " + line));
        return awaitCommand(helper, port, actor, request.withApproval(pending.approvalToken()));
    }

    /** The port runs on the server thread when it is already there, so this does not need a tick sequence. */
    private static CommandResult awaitCommand(GameTestHelper helper, CommandExecutionPort port, ActorRef actor,
                                              CommandRequest request) {
        try {
            return port.run(actor, request).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception failure) {
            helper.fail(Component.literal("running a command failed: " + failure));
            throw new IllegalStateException(failure);
        }
    }

    @SuppressWarnings("removal")
    private static ServerPlayer mockPlayer(GameTestHelper helper) {
        // A server player in the level, not the bare mock player: the ports resolve their actor through the server,
        // and an entity the server cannot find is not someone who can act.
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        if (player == null) {
            helper.fail(Component.literal("the harness did not give a server player"));
            throw new IllegalStateException("no server player: the harness refused");
        }
        helper.testInfo.addListener(new MockPlayerCleanup(player));
        // Where the player stands is part of the fixture: every operation here is bounded by reach, so a player left at
        // the level spawn would be refused for the wrong reason. Creative is the other half of that: in creative nothing
        // is consumed, so "did the item actually leave the inventory" would pass without the item ever leaving.
        player.setGameMode(GameType.SURVIVAL);
        BlockPos stand = helper.absolutePos(new BlockPos(0, 1, 0));
        player.absSnapTo(stand.getX() + 0.5D, stand.getY(), stand.getZ() + 0.5D, 0.0F, 0.0F);
        return player;
    }

    private static final class MockPlayerCleanup implements GameTestListener {
        private final ServerPlayer player;
        private boolean cleaned;

        private MockPlayerCleanup(ServerPlayer player) {
            this.player = player;
        }

        @Override
        public void testStructureLoaded(GameTestInfo testInfo) {
        }

        @Override
        public void testPassed(GameTestInfo testInfo, GameTestRunner runner) {
            disconnect();
        }

        @Override
        public void testFailed(GameTestInfo testInfo, GameTestRunner runner) {
            disconnect();
        }

        @Override
        public void testAddedForRerun(GameTestInfo oldTestInfo, GameTestInfo newTestInfo, GameTestRunner runner) {
            disconnect();
        }

        private void disconnect() {
            if (!cleaned) {
                cleaned = true;
                player.connection.disconnect(Component.empty());
            }
        }
    }

    private static <T> T port(Class<T> type, GameTestHelper helper) {
        T found = TianshuRuntimePorts.find(type).orElse(null);
        if (found == null) {
            helper.fail(Component.literal("no " + type.getSimpleName() + " installed: the server session never registered it"));
            throw new IllegalStateException("missing port " + type.getSimpleName());
        }
        return found;
    }

    /**
     * A wait for the harness: it re-runs this every tick and treats a throw as "not yet", so the check must only throw
     * while the answer is missing. Blocking here would deadlock — the port completes on this very thread.
     */
    private static Runnable await(java.util.function.BooleanSupplier ready, String what) {
        return () -> {
            if (!ready.getAsBoolean()) {
                throw new GameTestAssertException(Component.literal("still waiting for " + what), 0);
            }
        };
    }

    private static String reasonOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}
