package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.DropResult;
import com.rheinmetal.tianshu.api.entity.EntityItemPort;
import com.rheinmetal.tianshu.api.entity.EntitySlot;
import com.rheinmetal.tianshu.api.entity.EquipRequest;
import com.rheinmetal.tianshu.api.entity.EquipResult;
import com.rheinmetal.tianshu.api.entity.PickedItem;
import com.rheinmetal.tianshu.api.entity.PickupResult;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import com.rheinmetal.tianshu.mc.body.BodyEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Server-side equipment and transfers between an actor's inventory and the world. */
public final class AgentItemSource implements EntityItemPort {

    private static final int MAX_RADIUS = 8;
    private static final int MAIN_SLOTS = InventorySnapshots.MAIN_SLOTS;
    /** How close a receiver has to be for a body to hand something over. */
    private static final double REACH = 4.0D;

    private final MinecraftServer server;
    private final BodyRegistry bodies;

    public AgentItemSource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<EquipResult> equip(ActorRef actor, EquipRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            if (actor.kind() != ActorRef.Kind.BODY) {
                throw new ToolException(ToolError.INVALID_ARGS, "equipping is a body concept");
            }
            ToolActor holder = requireInventory(actor);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            EntitySlot target = request.target();
            boolean changed = target == EntitySlot.MAIN_HAND
                    ? holder.activeSlot() != request.inventorySlot()
                    : request.inventorySlot() >= 0 || !bodies.equipment(actor.id(), target).isEmpty();
            EquipResult result = equipNow(actor, request);
            ActionOutcome outcome = changed ? ActionOutcome.DONE : ActionOutcome.NO_EFFECT;
            String detail = result.inventorySlot() < 0 ? "cleared " + target.wireName()
                    : "equipped " + result.itemId() + " to " + target.wireName();
            return result.withReport(ActionReports.exactAfter(actor, holder, before, outcome, detail));
        }, server);
    }

    private EquipResult equipNow(ActorRef actor, EquipRequest request) {
        BodyRegistry.BodyState state = bodies.state(actor.id()).orElseThrow(() -> new ToolException(
                ToolError.UNAVAILABLE, "the agent body is not present"));
        Container inventory = state.inventory();
        int slot = request.inventorySlot();
        EntitySlot target = request.target();
        ItemStack from = slot == -1 ? ItemStack.EMPTY : occupiedSlot(inventory, slot);
        if (target == EntitySlot.MAIN_HAND) {
            if (!bodies.setActiveSlot(actor.id(), slot)) {
                throw new ToolException(ToolError.UNAVAILABLE, "the agent body is not present");
            }
        } else {
            ItemStack previous = bodies.equipment(actor.id(), target);
            if (slot >= 0) {
                inventory.setItem(slot, previous.copy());
                inventory.setChanged();
            } else if (!previous.isEmpty()) {
                // Clearing an equipment slot must move its entire stack or leave it equipped.
                if (Inventories.roomFor(inventory, previous, MAIN_SLOTS) < previous.getCount()) {
                    throw new ToolException(ToolError.FAILED, "no room in the body inventory");
                }
                Inventories.add(inventory, previous, MAIN_SLOTS);
            }
            bodies.setEquipment(actor.id(), target, from);
        }
        bodies.applyEquipment(state);
        return new EquipResult(target, slot, itemId(from), from.getCount());
    }

    private static ItemStack occupiedSlot(Container inventory, int slot) {
        if (slot < 0 || slot >= MAIN_SLOTS) {
            throw new ToolException(ToolError.INVALID_ARGS, "slot must be 0..35");
        }
        ItemStack stack = inventory.getItem(slot);
        if (stack.isEmpty()) {
            throw new ToolException(ToolError.INVALID_ARGS, "that inventory slot is empty");
        }
        return stack;
    }

    private static String itemId(ItemStack stack) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return stack.isEmpty() || id == null ? "" : id.toString();
    }

    @Override
    public CompletableFuture<DropResult> drop(ActorRef actor, int slot, int count) {
        return CompletableFuture.supplyAsync(() -> dropNow(actor, slot, count, null), server);
    }

    @Override
    public CompletableFuture<DropResult> handTo(ActorRef actor, int slot, int count, String target) {
        String wanted = target == null ? "" : target.trim();
        return CompletableFuture.supplyAsync(() -> dropNow(actor, slot, count, wanted), server);
    }

    private DropResult dropNow(ActorRef actor, int slot, int count, String target) {
        if (actor.kind() != ActorRef.Kind.BODY) {
            throw new ToolException(ToolError.UNAVAILABLE, "the agent body is not present");
        }
        ToolActor holder = requireInventory(actor);
        Container inventory = holder.inventory();
        ItemStack stack = occupiedSlot(inventory, slot);
        Vec3 position = target == null ? holder.position() : receiver(holder, target).position();
        ActionReports.Capture before = ActionReports.capture(actor, holder);
        int moved = count <= 0 ? stack.getCount() : Math.min(count, stack.getCount());
        ItemStack dropped = stack.copyWithCount(moved);
        DroppedItem item;
        stack.shrink(moved);
        try {
            inventory.setChanged();
            item = ToolActors.dropAt(holder.level(), position, dropped).item();
        } catch (RuntimeException | Error failure) {
            stack.grow(moved);
            Inventories.undo(failure, inventory::setChanged);
            throw failure;
        }
        String detail = "dropped " + item.count() + " " + item.itemId();
        ActionReport report = ActionReports.of(ActionReports.subjectOf(actor), ActionOutcome.DONE, detail, before,
                ActionReports.capture(actor, holder), List.of(item), List.of()).exact();
        return new DropResult(item.itemId(), item.count(), report);
    }

    /** A hand-over places an item at the receiver's feet in the same level. */
    private Entity receiver(ToolActor holder, String wanted) {
        if (wanted.isEmpty()) {
            throw new ToolException(ToolError.INVALID_ARGS, "handTo needs a player name or an entity id");
        }
        Entity found = server.getPlayerList().getPlayerByName(wanted);
        if (found == null) {
            try {
                found = holder.level().getEntity(UUID.fromString(wanted));
            } catch (IllegalArgumentException notAUuid) {
                found = null;
            }
        }
        if (found == null || found.isRemoved() || found.level() != holder.level()) {
            throw new ToolException(ToolError.INVALID_ARGS, "no player or entity named " + wanted + " in this level");
        }
        if (holder.position().distanceToSqr(found.position()) > REACH * REACH) {
            throw new ToolException(ToolError.INVALID_ARGS,
                    "that receiver is out of reach; a body hands things over at arm's length");
        }
        return found;
    }

    private ToolActor requireInventory(ActorRef actor) {
        ToolActor holder = ToolActors.resolve(server, actor).orElseThrow(() -> new ToolException(
                ToolError.UNAVAILABLE, actor.kind() == ActorRef.Kind.BODY
                        ? "the agent body is not present"
                        : "the player is not online"));
        if (holder.inventory() == null) {
            throw new ToolException(ToolError.UNAVAILABLE, "that agent body has no inventory");
        }
        return holder;
    }

    @Override
    public CompletableFuture<PickupResult> pickup(ActorRef actor, int radius) {
        return CompletableFuture.supplyAsync(() -> {
            ToolActor holder = requireInventory(actor);
            ActionReports.Capture before = ActionReports.capture(actor, holder);
            int reach = Math.max(1, Math.min(radius, MAX_RADIUS));
            Vec3 center = holder.position();
            AABB area = AABB.ofSize(center, reach * 2.0, reach * 2.0, reach * 2.0);
            Pickup pickup = new Pickup(holder.inventory());
            for (ItemEntity drop : holder.level().getEntitiesOfClass(ItemEntity.class, area)) {
                if (drop.isRemoved() || drop.position().distanceToSqr(center) > reach * reach) {
                    continue;
                }
                ItemStack stack = drop.getItem();
                int moved = pickup.store(stack);
                if (moved == 0) {
                    continue;
                }
                if (moved == stack.getCount()) {
                    drop.discard();
                } else {
                    drop.setItem(stack.copyWithCount(stack.getCount() - moved));
                }
            }
            PickupResult result = pickup.result();
            if (!result.items().isEmpty()) {
                InventorySync.inventoryChanged(holder);
                if (actor.kind() == ActorRef.Kind.BODY) BodyEvents.pickedUp(holder.living(), result.items());
            }
            ActionOutcome outcome = result.items().isEmpty() ? ActionOutcome.NO_EFFECT : ActionOutcome.DONE;
            return result.withReport(ActionReports.exactAfter(actor, holder, before, outcome, pickup.detail(reach)));
        }, server);
    }

    /** A pack with no empty slots may still accept items that merge with a later stack. */
    static final class Pickup {
        private final Container inventory;
        private final Map<String, Integer> collected = new LinkedHashMap<>();
        private int pickedStacks;
        private int remainingStacks;

        Pickup(Container inventory) {
            this.inventory = inventory;
        }

        int store(ItemStack stack) {
            if (stack.isEmpty()) {
                return 0;
            }
            int moved = Inventories.add(inventory, stack, MAIN_SLOTS);
            if (moved < stack.getCount()) {
                remainingStacks++;
            }
            if (moved > 0) {
                pickedStacks++;
                collected.merge(itemId(stack), moved, Integer::sum);
            }
            return moved;
        }

        PickupResult result() {
            List<PickedItem> items = new ArrayList<>();
            collected.forEach((itemId, count) -> items.add(new PickedItem(itemId, count)));
            PickupResult.Reason reason = items.isEmpty()
                    ? PickupResult.Reason.NOTHING_IN_RANGE : PickupResult.Reason.NONE;
            if (remainingStacks > 0) {
                reason = PickupResult.Reason.NO_SPACE;
            }
            return new PickupResult(items, null, reason);
        }

        String detail(int reach) {
            if (remainingStacks > 0) {
                return "the inventory has no room for the " + remainingStacks + " stack(s) nearby";
            }
            return pickedStacks == 0 ? "nothing was within " + reach + " block(s)"
                    : pickedStacks + " stack(s) picked up";
        }
    }
}
