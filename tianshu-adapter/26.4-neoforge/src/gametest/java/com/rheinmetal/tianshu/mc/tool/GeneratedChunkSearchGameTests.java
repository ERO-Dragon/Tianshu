package com.rheinmetal.tianshu.mc.tool;

import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;

import static com.rheinmetal.tianshu.mc.tool.LocateGridSearch.Match;

public final class GeneratedChunkSearchGameTests {
    private GeneratedChunkSearchGameTests() {}

    public static void savedChunks(GameTestHelper helper) {
        var level = helper.getLevel();
        var palettes = level.palettedContainerFactory();
        var desert = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.DESERT);
        int top = level.getMaxY();

        // Serialize a detached chunk. Adjacent blocks in one quart must still have distinct saved biomes.
        var chunk = new LevelChunk(level, new ChunkPos(-1, -1));
        chunk.fillBiomes((x, y, z) -> x == -1 && y == top && z == -2 ? desert : palettes.defaultBiome());
        var saved = SerializableChunkData.copyOf(level, chunk).write();
        helper.assertValueEqual(GeneratedChunkSearch.savedMatch(saved,
                tag -> GeneratedChunkSearch.savedBiome(tag, palettes, -1, top, -2).is(Biomes.DESERT)),
                Match.HIT, "saved biome at the top block");
        helper.assertValueEqual(GeneratedChunkSearch.savedBiome(saved, palettes, -2, top, -2),
                chunk.getBiome(-2, top, -2), "adjacent biome in the same quart");

        // A structure is identified by its key under starts. An empty start has no pieces.
        var village = BuiltinStructures.VILLAGE_PLAINS.identifier();
        var start = new CompoundTag();
        saved.getCompoundOrEmpty("structures").getCompoundOrEmpty("starts").put(village.toString(), start);
        helper.assertFalse(GeneratedChunkSearch.hasStart(saved, village), "empty structure start");
        var pieces = new ListTag();
        pieces.add(new CompoundTag());
        start.put("Children", pieces);
        helper.assertValueEqual(GeneratedChunkSearch.savedMatch(saved, tag -> GeneratedChunkSearch.hasStart(tag, village)),
                Match.HIT, "structure start keyed by registry id");

        saved.store("status", ChunkStatus.CODEC, ChunkStatus.STRUCTURE_STARTS);
        helper.assertValueEqual(GeneratedChunkSearch.savedMatch(saved, tag -> GeneratedChunkSearch.hasStart(tag, village)),
                Match.ABSENT, "a partial chunk must stay outside the generated scope");
        helper.succeed();
    }
}
