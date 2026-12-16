package com.rheinmetal.tianshu.mc.tool;

import java.util.concurrent.CompletableFuture;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.game.LootQuery;
import com.rheinmetal.tianshu.api.game.LootQueryPort;
import com.rheinmetal.tianshu.api.game.LootQueryResult;
import com.rheinmetal.tianshu.client.tool.LootTableJsonReader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The 1.20.4 loot source: reads the datapack JSON of the block's or entity's loot table.
 *
 * <p>The game's loot table object does not expose its entries, so the datapack resource is the honest source; the
 * server passes the resource manager in when it starts, and every read happens on the server thread.</p>
 *
 * <p>The directory is {@code loot_tables}: 1.21 renamed the datapack folder to the singular {@code loot_table}, and
 * a resources lookup with the other spelling simply finds nothing and looks like an empty loot table. Loot tables are
 * not registry entries on this version either, so a table is named by its plain id and not by a registry key.</p>
 */
public final class LootQuerySource implements LootQueryPort {

    private final MinecraftServer server;

    public LootQuerySource(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public CompletableFuture<LootQueryResult> query(LootQuery query) {
        return CompletableFuture.supplyAsync(() -> lookup(query), server);
    }

    private LootQueryResult lookup(LootQuery query) {
        ResourceLocation tableId = tableOf(query);
        if (tableId == null) {
            return new LootQueryResult(List.of());
        }
        JsonElement table = read(tableId);
        if (table == null) {
            return new LootQueryResult(List.of());
        }
        Set<String> items = LootTableJsonReader.itemIds(table, id -> {
            ResourceLocation location = ResourceLocation.tryParse(id);
            return location == null ? null : read(location);
        });
        return new LootQueryResult(List.copyOf(items));
    }

    private ResourceLocation tableOf(LootQuery query) {
        if (query.blockId() != null) {
            ResourceLocation id = ResourceLocation.tryParse(query.blockId());
            if (id == null) {
                return null;
            }
            Block block = BuiltInRegistries.BLOCK.get(id);
            return block == null ? null : block.getLootTable();
        }
        ResourceLocation id = ResourceLocation.tryParse(query.entityId());
        if (id == null) {
            return null;
        }
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.get(id);
        return type == null ? null : type.getDefaultLootTable();
    }

    private JsonElement read(ResourceLocation tableId) {
        ResourceLocation file = new ResourceLocation(tableId.getNamespace(),
                "loot_tables/" + tableId.getPath() + ".json");
        Optional<Resource> resource = server.getResourceManager().getResource(file);
        if (resource.isEmpty()) {
            return null;
        }
        try (InputStream input = resource.get().open()) {
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }
}
