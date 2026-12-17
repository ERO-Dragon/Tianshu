package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * Reads one stack in your inventory: durability, components, custom name.
 *
 * <p>Player side of the split pair; {@link BodyItemInspectTool} is the body side. The world operation itself lives in
 * {@link ItemInspectOps}: this tool only adapts its arguments and calls in.</p>
 *
 * <p>{@code inventory.inspect} says "slot 0 holds minecraft:iron_pickaxe, 1"; this says whether that pickaxe is about to
 * break and what is attached to it. A caller choosing what to equip needs the second half, and without it the first
 * broken tool is the notification.</p>
 */
public final class ItemInspectTool implements TianshuTool<ItemInspectTool.Args, ItemInspectResult> {

    /** Exactly one of {@code slot} and {@code equip}, the same address {@code inventory.inspect} reports. */
    public record Args(Integer slot, String equip) {
    }

    public static final ToolId ID = ToolId.of("minecraft", "item.inspect");

    @Override
    public ToolId id() {
        return ID;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.SERVER_READ;
    }


    @Override
    public String description() {
        return "Reads one inventory slot of your inventory: item id, count, durability left, enchantments, custom name "
                + "and the data components on the stack.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return ItemInspectResult.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("slot", BodyToolSchemas.integer(
                "Carried slot index, as inventory.inspect reports it; give this or equip"));
        properties.add("equip", BodyToolSchemas.text(
                "Equipment position to read: " + com.rheinmetal.tianshu.api.game.ItemSlot.readablePositions()
                        + "; give this or slot. The main hand is activeSlot, so read it by slot"));
        return BodyToolSchemas.object(properties);
    }

    @Override
    public CompletableFuture<ItemInspectResult> invoke(ToolContext context, Args args) {
        if (args == null) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "item.inspect needs a slot or an equipment position"));
        }
        ActorScope scope = ActorScope.player(context.caller());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        com.rheinmetal.tianshu.api.game.ItemSlot at;
        try {
            at = ItemInspectOps.slotOf(args.slot(), args.equip());
        } catch (ToolException malformed) {
            return CompletableFuture.failedFuture(malformed);
        }
        return ItemInspectOps.inspect(scope.actor(), at);
    }
}
