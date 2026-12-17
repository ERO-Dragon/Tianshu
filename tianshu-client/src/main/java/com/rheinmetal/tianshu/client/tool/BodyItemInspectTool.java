package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.game.ItemInspectResult;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * Reads one stack in a body's inventory: durability, components, custom name.
 *
 * <p>Body side of the split pair; {@link ItemInspectTool} is the player side. The world operation itself lives in
 * {@link ItemInspectOps}: this tool only adapts its arguments and calls in. The address means the body's own inventory,
 * so the actor is not optional here.</p>
 */
public final class BodyItemInspectTool implements TianshuTool<BodyItemInspectTool.Args, ItemInspectResult> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.item.inspect");

    /** Exactly one of {@code slot} and {@code equip}, the same address {@code entity.inventory} reports. */
    public record Args(String body, Integer slot, String equip) {
    }

    @Override
    public ToolId id() {
        return ID;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.BODY_READ;
    }

    @Override
    public String description() {
        return "Makes an agent body read one of its inventory slots: item id, count, durability left, enchantments, "
                + "custom name and the data components on the stack.";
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
        properties.add("body", BodyToolSchemas.body());
        properties.add("slot", BodyToolSchemas.integer(
                "Carried slot index, as entity.inventory reports it; give this or equip"));
        properties.add("equip", BodyToolSchemas.text(
                "Equipment position to read: " + com.rheinmetal.tianshu.api.game.ItemSlot.readablePositions()
                        + "; give this or slot. The main hand is activeSlot, so read it by slot"));
        return BodyToolSchemas.object(properties);
    }

    @Override
    public CompletableFuture<ItemInspectResult> invoke(ToolContext context, Args args) {
        ActorScope scope = ActorScope.body(context.caller(), args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        if (args == null) {
            return CompletableFuture.failedFuture(new com.rheinmetal.tianshu.api.tool.ToolException(
                    com.rheinmetal.tianshu.api.tool.ToolError.INVALID_ARGS,
                    "entity.item.inspect needs a slot or an equipment position"));
        }
        com.rheinmetal.tianshu.api.game.ItemSlot at;
        try {
            at = ItemInspectOps.slotOf(args.slot(), args.equip());
        } catch (com.rheinmetal.tianshu.api.tool.ToolException malformed) {
            return CompletableFuture.failedFuture(malformed);
        }
        return ItemInspectOps.inspect(scope.actor(), at);
    }
}
