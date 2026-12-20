package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.EntityActors;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.mc.body.BodyRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.Prediction;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import java.util.UUID;

/** Turns an {@link ActorRef} into the state a tool needs, without either path guessing about the other. */
public final class ToolActors {

    private ToolActors() {
    }

    public static ToolActor forPlayer(ServerPlayer player) {
        return new PlayerActor(player);
    }

    public static Optional<ToolActor> resolve(MinecraftServer server, ActorRef actor) {
        return switch (actor.kind()) {
            case PLAYER -> Optional.ofNullable(player(server, actor.id())).map(ToolActors::forPlayer);
            case BODY -> {
                EntityActors.checkAccess(actor.caller(), actor.id()).ifPresent(error -> { throw error; });
                yield BodyRuntime.current().flatMap(registry -> registry.state(actor.id())
                        .map(state -> new BodyActor(registry, state)));
            }
        };
    }

    private static ServerPlayer player(MinecraftServer server, String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return null;
        }
        try {
            return server.getPlayerList().getPlayer(UUID.fromString(playerId.trim()));
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    static ToolActor.Drop dropAt(ServerLevel level, Vec3 position, ItemStack stack) {
        ItemEntity entity = new ItemEntity(level, position.x, position.y + 0.5D, position.z, stack);
        try {
            if (!level.addFreshEntity(entity)) {
                throw dropFailure();
            }
            return confirmedDrop(level, entity);
        } catch (RuntimeException | Error failure) {
            Inventories.undo(failure, entity::discard);
            throw failure;
        }
    }

    private static ToolActor.Drop confirmedDrop(ServerLevel level, ItemEntity entity) {
        if (entity == null || entity.isRemoved() || level.getEntity(entity.getUUID()) != entity) {
            throw dropFailure();
        }
        ItemStack stack = entity.getItem();
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return new ToolActor.Drop(new DroppedItem(itemId, stack.getCount()), entity::discard);
    }

    private static ToolException dropFailure() {
        return new ToolException(ToolError.FAILED, "the dropped item could not be added to the world");
    }

    private record PlayerActor(ServerPlayer player) implements ToolActor {

        @Override
        public ServerLevel level() {
            return player.level();
        }

        @Override
        public Vec3 position() {
            return player.position();
        }

        @Override
        public LivingEntity living() {
            return player;
        }

        @Override
        public Container inventory() {
            return player.getInventory();
        }

        @Override
        public int activeSlot() {
            return player.getInventory().getSelectedSlot();
        }

        @Override
        public boolean operator() {
            return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        }

        @Override
        public Drop drop(ItemStack stack) {
            // A body has no client to predict against, so the drop is server-only: it happens now, not on an echo.
            ItemEntity dropped = player.drop(stack, false, Prediction.SERVER_ONLY);
            try {
                return confirmedDrop(level(), dropped);
            } catch (RuntimeException | Error failure) {
                if (dropped != null) {
                    Inventories.undo(failure, dropped::discard);
                }
                throw failure;
            }
        }
    }

    private record BodyActor(BodyRegistry registry, BodyRegistry.BodyState state) implements ToolActor {

        @Override
        public ServerLevel level() {
            return state.level();
        }

        @Override
        public Vec3 position() {
            return state.position();
        }

        @Override
        public LivingEntity living() {
            return state.entity() instanceof LivingEntity living ? living : null;
        }

        @Override
        public Container inventory() {
            return state.inventory();
        }

        @Override
        public int activeSlot() {
            return registry.activeSlot(state.id().toString());
        }

        @Override
        public boolean operator() {
            return state.operator();
        }

        @Override
        public Drop drop(ItemStack stack) {
            return dropAt(level(), position(), stack);
        }
    }
}
