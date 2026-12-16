package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.mc.storage.Tags;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** Read live full chunks or their saved data. Neither path requests a chunk ticket or runs world generation. */
final class GeneratedChunkSearch {
    private GeneratedChunkSearch() {}

    static WorldLocateSource.Search structure(ServerLevel level, BlockPos from, Structure structure,
                                              Identifier id, int radius) {
        return new LocateGridSearch(from.getX(), 0, from.getZ(), 0, 0, radius, "structure", id.toString(),
                (x, z) -> probe(level, new ChunkPos(x >> 4, z >> 4), chunk -> {
                    var start = chunk.getStartForStructure(structure);
                    return start != null && !start.getPieces().isEmpty();
                }, tag -> hasStart(tag, id)));
    }

    static boolean hasStart(CompoundTag chunk, Identifier id) {
        var starts = Tags.compound(Tags.compound(chunk, "structures"), "starts");
        var start = Tags.compound(starts, id.toString());
        return !Tags.list(start, "Children", Tag.TAG_COMPOUND).isEmpty();
    }

    static WorldLocateSource.Search biome(ServerLevel level, BlockPos from, ResourceKey<Biome> target, int radius) {
        var palettes = level.palettedContainerFactory();
        int y = from.getY();
        return new LocateGridSearch(from.getX(), y, from.getZ(), from.getX(), from.getZ(), radius, "biome",
                target.identifier().toString(), (x, z) -> probe(level, new ChunkPos(x >> 4, z >> 4),
                        chunk -> chunk.getBiome(x, y, z).is(target),
                        tag -> savedBiome(tag, palettes, x, y, z).is(target)));
    }

    /** Decode only the sampled section. Its biome palette stores the final biome at each block. */
    static Holder<Biome> savedBiome(CompoundTag chunk, PalettedContainerFactory palettes, int x, int y, int z) {
        int sectionY = SectionPos.blockToSectionCoord(y);
        for (Tag tag : Tags.list(chunk, "sections", Tag.TAG_COMPOUND)) {
            if (tag instanceof CompoundTag section && section.getByteOr("Y", (byte) 0) == sectionY
                    && section.get("biomes") instanceof CompoundTag data) {
                var biomes = palettes.biomeContainerCodec().parse(NbtOps.INSTANCE, data).getOrThrow();
                return biomes.get(SectionPos.sectionRelative(x), SectionPos.sectionRelative(y), SectionPos.sectionRelative(z));
            }
        }
        return palettes.defaultBiome();
    }

    private static CompletableFuture<LocateGridSearch.Match> probe(ServerLevel level, ChunkPos pos,
                                                                    Predicate<LevelChunk> live,
                                                                    Predicate<CompoundTag> saved) {
        var source = level.getChunkSource();
        LevelChunk chunk = source.getChunkNow(pos.x(), pos.z());
        if (chunk != null) {
            return CompletableFuture.completedFuture(match(live.test(chunk)));
        }
        var storage = source.chunkMap;
        var dimension = level.dimension();
        var generator = source.getGenerator().getTypeNameForDataFixer();
        return storage.read(pos).thenApplyAsync(optional -> {
            if (optional.isEmpty()) {
                return LocateGridSearch.Match.ABSENT;
            }
            CompoundTag tag = storage.upgradeChunkTag(optional.get(), -1,
                    ChunkMap.getChunkDataFixContextTag(dimension, generator),
                    SharedConstants.getCurrentVersion().dataVersion().version());
            return savedMatch(tag, saved);
        }, Util.backgroundExecutor());
    }

    static LocateGridSearch.Match savedMatch(CompoundTag chunk, Predicate<CompoundTag> saved) {
        if (SerializableChunkData.getChunkStatusFromTag(chunk) != ChunkStatus.FULL) {
            return LocateGridSearch.Match.ABSENT;
        }
        return match(saved.test(chunk));
    }

    private static LocateGridSearch.Match match(boolean found) {
        return found ? LocateGridSearch.Match.HIT : LocateGridSearch.Match.MISS;
    }
}
