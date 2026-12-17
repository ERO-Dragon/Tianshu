package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.game.InventoryQueryPort;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * What the local player is carrying and wearing: hotbar, backpack and equipment, with the held pointer.
 *
 * <p>This is the client's own inventory, which the game already keeps in memory; other players' inventories are
 * server state and deliberately out of scope here.</p>
 */
public final class InventoryInspectTool implements TianshuTool<EmptyArgs, InventorySnapshot> {

    public static final ToolId ID = ToolId.of("minecraft", "inventory.inspect");

    @Override
    public ToolId id() {
        return ID;
    }

    @Override
    public ToolCategory category() {
        return ToolCategory.LOCAL;
    }

    @Override
    public String description() {
        return "Lists what the player carries and wears: hotbar and backpack slots by index, equipment by position, "
                + "and which carried slot is selected.";
    }

    @Override
    public Type argsType() {
        return EmptyArgs.class;
    }

    @Override
    public Type resultType() {
        return InventorySnapshot.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return schema;
    }

    @Override
    public CompletableFuture<InventorySnapshot> invoke(ToolContext context, EmptyArgs args) {
        return TianshuRuntimePorts.find(InventoryQueryPort.class)
                .map(InventoryQueryPort::read)
                .orElseGet(() -> CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                        "this platform does not provide an inventory source")));
    }
}
