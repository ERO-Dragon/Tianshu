package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.mc.tool.Inventories;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The "who is acting" context a vanilla player-typed API needs, valid for one call.
 *
 * <p>A player acts as themselves. A body borrows a facade player positioned at the body; {@link #commit()} writes
 * changes back and {@link #close()} discards the facade. The facade starts with a copy of the full main inventory,
 * just the active item in its main hand, or an empty hand. Only copied slots map back to a fixed destination.
 * Any other items returned by the interaction go into the body's inventory or drop at its feet.</p>
 */
public final class ActionContext implements AutoCloseable {

    private final ServerPlayer player;
    private final BodyRegistry bodies;
    private final BodyRegistry.BodyState body;
    private record Broken(Item item, EquipmentSlot slot) {}
    private final List<Broken> broken = new ArrayList<>();
    private final Container target;
    private final int firstSlot;
    private final int copiedSlots;
    private boolean committed;

    private ActionContext(ServerPlayer player, BodyRegistry bodies, BodyRegistry.BodyState body,
                          int firstSlot, int copiedSlots) {
        this.player = player;
        this.bodies = bodies;
        this.body = body;
        this.target = body == null ? null : body.inventory();
        this.firstSlot = firstSlot;
        this.copiedSlots = copiedSlots;
        if (body != null) bodies.track(player, this);
    }

    void equipmentBroken(Item item, EquipmentSlot slot) {
        broken.add(new Broken(item, slot));
    }

    /** The player or facade to pass to vanilla APIs; never null for an opened context. */
    public ServerPlayer player() {
        return player;
    }

    /** The live inventory for a player or the working copy for a body. */
    public Inventory inventory() {
        return player.getInventory();
    }

    /** Writes the working slots back to the body. A player context has nothing to commit. */
    public void commit() {
        if (target == null || committed) {
            return;
        }
        committed = true;
        Inventory working = inventory();
        for (int slot = 0; slot < copiedSlots; slot++) {
            // Vanilla keeps the actual stack reference while the carrier draws a bow or raises a shield.
            ItemStack result = working.getItem(slot);
            if (!ItemStack.matches(target.getItem(firstSlot + slot), result)) {
                target.setItem(firstSlot + slot, result.copy());
            }
        }
        for (int slot = copiedSlots; slot < working.getContainerSize(); slot++) {
            ItemStack returned = working.getItem(slot);
            if (returned.isEmpty()) {
                continue;
            }
            int stored = Inventories.add(target, returned, Inventory.INVENTORY_SIZE);
            if (stored < returned.getCount()) {
                player.spawnAtLocation(player.serverLevel(), returned.copyWithCount(returned.getCount() - stored));
            }
        }
        target.setChanged();
        for (var event : broken) {
            BodyEvents.equipmentBroken(body, event.item(), event.slot());
        }
    }

    @Override
    public void close() {
        if (target != null) {
            bodies.untrack(player);
            player.discard();
        }
    }

    public static Optional<ActionContext> open(MinecraftServer server, ActorRef actor, BodyRegistry bodies) {
        if (actor.kind() == ActorRef.Kind.PLAYER) {
            ServerPlayer player = player(server, actor.id());
            if (player == null) {
                return Optional.empty();
            }
            return Optional.of(new ActionContext(player, bodies, null, 0, 0));
        }
        return bodies.state(actor.id()).flatMap(body -> borrow(body, bodies, 0, Inventory.INVENTORY_SIZE));
    }

    /**
     * A context whose only carried item is the body's active slot, placed in the main hand. Mining reads the hand
     * and wears it down, so copying the whole inventory would let it mine with an item the body never equipped.
     */
    public static Optional<ActionContext> hand(ActorRef actor, BodyRegistry bodies, int activeSlot) {
        if (actor.kind() != ActorRef.Kind.BODY || activeSlot < -1 || activeSlot >= Inventory.INVENTORY_SIZE) {
            return Optional.empty();
        }
        return bodies.state(actor.id()).flatMap(body -> {
            bodies.itemHolds().requireFreeHand(body.id());
            return borrow(body, bodies, activeSlot, activeSlot < 0 ? 0 : 1);
        });
    }

    private static Optional<ActionContext> borrow(BodyRegistry.BodyState body, BodyRegistry bodies,
                                                   int firstSlot, int copiedSlots) {
        if (!body.loaded() || body.inventory() == null) {
            return Optional.empty();
        }
        Container target = body.inventory();
        ServerPlayer acting = bodies.actionPlayer(body);
        try {
            Inventory working = acting.getInventory();
            for (int slot = 0; slot < copiedSlots; slot++) {
                working.setItem(slot, target.getItem(firstSlot + slot).copy());
            }
            working.setSelectedSlot(0);
            return Optional.of(new ActionContext(acting, bodies, body, firstSlot, copiedSlots));
        } catch (RuntimeException | Error failure) {
            acting.discard();
            throw failure;
        }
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
}
