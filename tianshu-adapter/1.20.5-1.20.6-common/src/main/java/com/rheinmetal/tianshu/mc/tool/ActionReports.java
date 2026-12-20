package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.ActionOutcome;
import com.rheinmetal.tianshu.api.game.ActionAttribution;
import com.rheinmetal.tianshu.api.game.ActionReport;
import com.rheinmetal.tianshu.api.game.ActionSubject;
import com.rheinmetal.tianshu.api.game.ActorStatus;
import com.rheinmetal.tianshu.api.game.BlockChange;
import com.rheinmetal.tianshu.api.game.DroppedItem;
import com.rheinmetal.tianshu.api.game.InventoryEntry;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.game.ItemSlot;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Server-thread observations shared by player and body actions. */
public final class ActionReports {
    public record Capture(ActorStatus status, Map<ItemSlot, InventoryEntry> contents, ItemInspectResult held) {
        static final Capture UNAVAILABLE = new Capture(null, Map.of(), null);
    }

    private ActionReports() {
    }

    public static ActionSubject subjectOf(ActorRef actor) {
        return actor.kind() == ActorRef.Kind.PLAYER ? ActionSubject.PLAYER : ActionSubject.BODY;
    }

    public static String stateOf(BlockState state) {
        return BlockStateParser.serialize(state);
    }

    public static Capture capture(ActorRef actor, ToolActor holder) {
        if (holder == null) {
            return Capture.UNAVAILABLE;
        }
        LivingEntity living = holder.living();
        Container container = holder.inventory();
        if (living == null || living.isRemoved() || container == null) {
            return Capture.UNAVAILABLE;
        }
        ActorStatus status = ActorStatusSource.snapshot(actor, living);
        int activeSlot = holder.activeSlot();
        InventorySnapshot snapshot = InventorySnapshots.of(container, living, activeSlot);
        Map<ItemSlot, InventoryEntry> contents = new LinkedHashMap<>();
        for (InventoryEntry entry : snapshot.hotbar()) {
            contents.put(entry.at(), entry);
        }
        for (InventoryEntry entry : snapshot.backpack()) {
            contents.put(entry.at(), entry);
        }
        for (InventoryEntry entry : snapshot.equipment()) {
            contents.put(entry.at(), entry);
        }
        ItemInspectResult held = null;
        int carried = Math.min(InventorySnapshots.MAIN_SLOTS, container.getContainerSize());
        if (activeSlot >= 0 && activeSlot < carried) {
            ItemStack stack = container.getItem(activeSlot);
            if (!stack.isEmpty()) {
                held = ItemReads.of(stack, ItemSlot.of(activeSlot));
            }
        }
        return new Capture(status, Collections.unmodifiableMap(contents), held);
    }

    /** Only read a target that is still loaded at the end of the action. */
    public static ActionReport onBlock(ActorRef actor, ActionOutcome outcome, String detail,
                                       Capture before, Capture after, ServerLevel level, BlockPos pos,
                                       BlockState initial, List<DroppedItem> drops) {
        BlockState current = level.hasChunkAt(pos) ? level.getBlockState(pos) : null;
        return onBlock(actor, outcome, detail, before, after, pos, initial, current, drops);
    }

    static ActionReport onBlock(ActorRef actor, ActionOutcome outcome, String detail, Capture before, Capture after,
                                BlockPos pos, BlockState initial, BlockState current, List<DroppedItem> drops) {
        if (current == null) {
            ActionReport observed = of(subjectOf(actor), outcome, detail, before, after, drops, List.of());
            return new ActionReport(observed.subject(), outcome, ActionAttribution.UNKNOWN, detail, observed.body(),
                    observed.gained(), observed.lost(), drops, List.of(), observed.held(), observed.changed());
        }
        BlockChange change = new BlockChange(pos.getX(), pos.getY(), pos.getZ(), stateOf(initial),
                stateOf(current));
        return of(subjectOf(actor), outcome, detail, before, after, drops, List.of(change));
    }

    public static ActionReport of(ActionSubject subject, ActionOutcome outcome, String detail,
                                  Capture before, Capture after, List<BlockChange> blocks) {
        return of(subject, outcome, detail, before, after, List.of(), blocks);
    }

    public static ActionReport of(ActionSubject subject, ActionOutcome outcome, String detail,
                                  Capture before, Capture after, List<DroppedItem> drops, List<BlockChange> blocks) {
        if (before == Capture.UNAVAILABLE || after == Capture.UNAVAILABLE) {
            return new ActionReport(subject, outcome, ActionAttribution.UNKNOWN, detail, after.status(),
                    List.of(), List.of(), drops, blocks, after.held());
        }
        boolean moved = !before.contents().equals(after.contents());
        List<InventoryEntry> gains = List.of();
        List<InventoryEntry> losses = List.of();
        if (moved) {
            Map<String, Integer> net = new HashMap<>();
            before.contents().values().forEach(item -> net.merge(item.itemId(), -item.count(), Integer::sum));
            after.contents().values().forEach(item -> net.merge(item.itemId(), item.count(), Integer::sum));
            gains = changedSlots(before, after, net, 1);
            losses = changedSlots(after, before, net, -1);
        }
        boolean changed = moved || !Objects.equals(before.status(), after.status())
                || !Objects.equals(before.held(), after.held());
        return new ActionReport(subject, outcome, ActionAttribution.PARTIAL, detail, after.status(),
                gains, losses, drops, blocks, after.held(), changed);
    }

    /** Allocate only the net change to slots that grew (or shrank for losses), even across splits and merges. */
    private static List<InventoryEntry> changedSlots(Capture from, Capture to, Map<String, Integer> net, int sign) {
        List<InventoryEntry> changes = new ArrayList<>();
        for (InventoryEntry item : to.contents().values()) {
            int remaining = sign * net.get(item.itemId());
            if (remaining <= 0) {
                continue;
            }
            InventoryEntry prior = from.contents().get(item.at());
            int previous = prior != null && prior.itemId().equals(item.itemId()) ? prior.count() : 0;
            int count = Math.min(remaining, item.count() - previous);
            if (count > 0) {
                changes.add(new InventoryEntry(item.at(), item.itemId(), count));
                net.put(item.itemId(), sign * (remaining - count));
            }
        }
        return changes;
    }

    public static ActionReport after(ActorRef actor, ToolActor holder, Capture before, ActionOutcome outcome,
                                     String detail) {
        return of(subjectOf(actor), outcome, detail, before, capture(actor, holder), List.of());
    }

    public static ActionReport exactAfter(ActorRef actor, ToolActor holder, Capture before, ActionOutcome outcome,
                                          String detail) {
        return after(actor, holder, before, outcome, detail).exact();
    }

    /**
     * The stacks on the ground near a point right now, by entity id.
     *
     * <p>Taken before an action so the ones that appear because of it can be told apart from the ones that were already
     * lying there. An action that puts items on the ground has not collected them, and a report that blurred that
     * difference would make "the block broke" and "the log is in my pack" look the same.</p>
     */
    public static Set<UUID> groundIds(ServerLevel level, Vec3 center, double radius) {
        Set<UUID> ids = new HashSet<>();
        for (ItemEntity item : groundItems(level, center, radius)) {
            ids.add(item.getUUID());
        }
        return ids;
    }

    /** The stacks that were not on the ground before the action. */
    public static List<DroppedItem> newDrops(ServerLevel level, Vec3 center, double radius, Set<UUID> present) {
        List<DroppedItem> drops = new ArrayList<>();
        for (ItemEntity item : groundItems(level, center, radius)) {
            if (!present.contains(item.getUUID()) && !item.getItem().isEmpty()) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item.getItem().getItem());
                drops.add(new DroppedItem(id == null ? "" : id.toString(), item.getItem().getCount()));
            }
        }
        return List.copyOf(drops);
    }

    private static List<ItemEntity> groundItems(ServerLevel level, Vec3 center, double radius) {
        double width = radius * 2;
        return level.getEntitiesOfClass(ItemEntity.class, AABB.ofSize(center, width, width, width));
    }
}
