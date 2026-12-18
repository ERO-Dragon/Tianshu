package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.ActorPosition;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.BlockHit;
import com.rheinmetal.tianshu.api.entity.EntityHit;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.GazeHit;
import com.rheinmetal.tianshu.api.entity.GazeRequest;
import com.rheinmetal.tianshu.api.entity.GazeResult;
import com.rheinmetal.tianshu.api.entity.GazeTargetKind;
import com.rheinmetal.tianshu.api.entity.ScanCoverage;
import com.rheinmetal.tianshu.api.entity.ScanCoverageStatus;
import com.rheinmetal.tianshu.api.entity.ScanRequest;
import com.rheinmetal.tianshu.api.entity.ScanResult;
import com.rheinmetal.tianshu.api.game.InventorySnapshot;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.mc.body.BodyRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiPredicate;

/** Server-authoritative, read-only perception for players and registered bodies. */
public final class BodyQuerySource implements EntityQueryPort {

    private static final long PAGE_TOKEN_TTL_MILLIS = 60_000L;
    private static final int MAX_PAGE_TOKENS = 128;
    private static final int MAX_GAZE_ENTITY_CANDIDATES = 8_192;
    private static final Direction[] BLOCK_SCAN_DIRECTIONS = Direction.values();

    private final MinecraftServer server;
    private final BodyRegistry bodies;
    private final LinkedHashMap<String, ScanPageCursor> scanPages = new LinkedHashMap<>();

    public BodyQuerySource(MinecraftServer server, BodyRegistry bodies) {
        this.server = server;
        this.bodies = bodies;
    }

    @Override
    public CompletableFuture<ScanResult> scan(ActorRef actor, ScanRequest request) {
        return CompletableFuture.supplyAsync(() -> scanNow(actor, request), server);
    }

    @Override
    public CompletableFuture<GazeResult> gaze(ActorRef actor, GazeRequest request) {
        return CompletableFuture.supplyAsync(() -> gazeNow(actor, request), server);
    }

    @Override
    public CompletableFuture<InventorySnapshot> inventory(ActorRef actor) {
        return CompletableFuture.supplyAsync(() -> inventoryNow(actor), server);
    }

    private ScanResult scanNow(ActorRef actor, ScanRequest request) {
        if (request == null) {
            throw invalidRequest("scan request is required");
        }
        ToolActor holder = resolve(actor);
        int radius = clamp(request.radius(), ScanRequest.MAX_RADIUS);
        int limit = clamp(request.limit(), ScanRequest.MAX_LIMIT);
        int budget = clamp(request.candidateBudget(), ScanRequest.MAX_CANDIDATE_BUDGET);
        ServerLevel level = holder.level();
        Vec3 origin = holder.position();
        BlockPos center = BlockPos.containing(origin);
        String dimension = level.dimension().location().toString();
        ScanQuery query = new ScanQuery(actor.kind(), actor.id(), dimension, radius, budget,
                request.blockFilter(), request.entityFilter());
        long now = System.currentTimeMillis();
        expirePageTokens(now);
        if (!request.pageToken().isBlank()) {
            return resumePage(request.pageToken(), query, limit, now);
        }

        ScanPart<BlockHit> blocks = request.wantsBlocks()
                ? blocks(level, center, origin, dimension, radius, budget, request.blockFilter())
                : ScanPart.empty();
        ScanPart<EntityHit> entities = request.wantsEntities()
                ? entities(holder, level, origin, dimension, radius, budget, request.entityFilter())
                : ScanPart.empty();

        ScanSnapshot snapshot = new ScanSnapshot(query, blocks.hits(), entities.hits(), blocks.coverage(),
                entities.coverage(), new ActorPosition(dimension, origin.x, origin.y, origin.z), now);
        return page(snapshot, 0, 0, limit, now);
    }

    private static ScanPart<BlockHit> blocks(ServerLevel level, BlockPos center, Vec3 origin,
                                             String dimension, int radius, int budget, String filter) {
        BlockFilter blockFilter = BlockFilter.parse(level, filter);
        List<BlockHit> found = new ArrayList<>();
        int examined = 0;
        boolean budgetReached = false;
        boolean unloadedAreaSkipped = false;
        double radiusSquared = (double) radius * radius;
        int minX = center.getX() - radius;
        int maxX = center.getX() + radius;
        int minY = Math.max(center.getY() - radius, level.getMinBuildHeight());
        int maxY = Math.min(center.getY() + radius, level.getMaxBuildHeight() - 1);
        if (minY > maxY) {
            return new ScanPart<>(List.of(), coverage(0, budget, false, false, false, false));
        }

        Comparator<BlockCandidate> nearestFirst = Comparator.comparingDouble(BlockCandidate::distanceSquared)
                .thenComparingInt(candidate -> candidate.position().getX())
                .thenComparingInt(candidate -> candidate.position().getY())
                .thenComparingInt(candidate -> candidate.position().getZ());
        PriorityQueue<BlockCandidate> pending = new PriorityQueue<>(nearestFirst);
        Set<BlockPos> queued = new HashSet<>();
        BlockPos start = new BlockPos(center.getX(), Math.max(minY, Math.min(center.getY(), maxY)), center.getZ());
        enqueueBlockCandidate(start, origin, radiusSquared, pending, queued);

        while (!pending.isEmpty()) {
            if (examined >= budget) {
                budgetReached = true;
                break;
            }
            BlockCandidate candidate = pending.remove();
            BlockPos position = candidate.position();
            examined++;
            if (!level.hasChunkAt(position)) {
                unloadedAreaSkipped = true;
            } else {
                BlockState state = level.getBlockState(position);
                if (!state.isAir() && blockFilter.matches(state)) {
                    ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    if (id != null) {
                        found.add(new BlockHit(id.toString(), dimension, position.getX(), position.getY(),
                                position.getZ(), Math.sqrt(candidate.distanceSquared())));
                    }
                }
            }

            for (Direction direction : BLOCK_SCAN_DIRECTIONS) {
                BlockPos adjacent = position.relative(direction);
                if (adjacent.getX() < minX || adjacent.getX() > maxX
                        || adjacent.getY() < minY || adjacent.getY() > maxY
                        || adjacent.getZ() < center.getZ() - radius || adjacent.getZ() > center.getZ() + radius) {
                    continue;
                }
                enqueueBlockCandidate(adjacent, origin, radiusSquared, pending, queued);
            }
        }

        found.sort(Comparator.comparingDouble(BlockHit::distance)
                .thenComparingInt(BlockHit::x)
                .thenComparingInt(BlockHit::y)
                .thenComparingInt(BlockHit::z));
        boolean resultLimitReached = found.size() > ScanRequest.MAX_RESULTS_PER_KIND;
        if (resultLimitReached) {
            found = new ArrayList<>(found.subList(0, ScanRequest.MAX_RESULTS_PER_KIND));
        }
        ScanCoverage coverage = coverage(examined, budget, budgetReached, resultLimitReached,
                unloadedAreaSkipped, unloadedAreaSkipped);
        return new ScanPart<>(List.copyOf(found), coverage);
    }

    private static void enqueueBlockCandidate(BlockPos position, Vec3 origin, double radiusSquared,
                                              PriorityQueue<BlockCandidate> pending, Set<BlockPos> queued) {
        if (!queued.add(position)) {
            return;
        }
        double dx = position.getX() + 0.5D - origin.x;
        double dy = position.getY() + 0.5D - origin.y;
        double dz = position.getZ() + 0.5D - origin.z;
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (distanceSquared <= radiusSquared) {
            pending.add(new BlockCandidate(position, distanceSquared));
        }
    }

    private static ScanPart<EntityHit> entities(ToolActor holder, ServerLevel level, Vec3 origin,
                                                String dimension, int radius, int budget, String filter) {
        EntityFilter entityFilter = EntityFilter.parse(level, filter);
        double radiusSquared = (double) radius * radius;
        AABB area = AABB.ofSize(origin, radius * 2.0D, radius * 2.0D, radius * 2.0D);
        List<Entity> candidates = new ArrayList<>(Math.min(budget + 1, 256));
        level.getEntities(EntityTypeTest.forClass(Entity.class), area,
                candidate -> !candidate.isRemoved() && candidate != holder.living()
                        && candidate.position().distanceToSqr(origin) <= radiusSquared
                        && entityFilter.matches(candidate),
                candidates, budget + 1);

        boolean budgetReached = candidates.size() > budget;
        int examined = Math.min(candidates.size(), budget);
        List<EntityHit> found = new ArrayList<>(Math.min(examined, ScanRequest.MAX_RESULTS_PER_KIND + 1));
        for (int index = 0; index < examined; index++) {
            Entity entity = candidates.get(index);
            ResourceLocation type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            found.add(new EntityHit(entity.getUUID().toString(), type == null ? "" : type.toString(), dimension,
                    entity.getX(), entity.getY(), entity.getZ(), Math.sqrt(entity.position().distanceToSqr(origin))));
        }
        found.sort(Comparator.comparingDouble(EntityHit::distance).thenComparing(EntityHit::entityId));
        boolean resultLimitReached = found.size() > ScanRequest.MAX_RESULTS_PER_KIND;
        if (resultLimitReached) {
            found = new ArrayList<>(found.subList(0, ScanRequest.MAX_RESULTS_PER_KIND));
        }
        boolean unloadedAreaSkipped = unloadedChunksSkipped(level, origin, radius);
        ScanCoverage coverage = coverage(examined, budget, budgetReached, resultLimitReached,
                unloadedAreaSkipped, budgetReached || unloadedAreaSkipped);
        return new ScanPart<>(List.copyOf(found), coverage);
    }

    private ScanResult resumePage(String token, ScanQuery query, int limit, long now) {
        ScanPageCursor cursor = scanPages.get(token);
        if (cursor == null) {
            throw new ToolException(ToolError.UNAVAILABLE, "the scan page has expired; run the scan again");
        }
        if (!cursor.snapshot().query().equals(query)) {
            throw invalidRequest("pageToken belongs to a different actor or scan query");
        }
        return page(cursor.snapshot(), cursor.blockOffset(), cursor.entityOffset(), limit, now);
    }

    private ScanResult page(ScanSnapshot snapshot, int blockOffset, int entityOffset, int limit, long now) {
        int blockEnd = Math.min(blockOffset + limit, snapshot.blocks().size());
        int entityEnd = Math.min(entityOffset + limit, snapshot.entities().size());
        String nextPageToken = "";
        if (blockEnd < snapshot.blocks().size() || entityEnd < snapshot.entities().size()) {
            nextPageToken = storePage(snapshot, blockEnd, entityEnd, now);
        }
        return new ScanResult(
                snapshot.blocks().subList(blockOffset, blockEnd),
                snapshot.entities().subList(entityOffset, entityEnd),
                snapshot.blockCoverage(), snapshot.entityCoverage(), nextPageToken,
                snapshot.origin(), snapshot.capturedAtMillis());
    }

    private String storePage(ScanSnapshot snapshot, int blockOffset, int entityOffset, long now) {
        String token = UUID.randomUUID().toString();
        scanPages.put(token, new ScanPageCursor(snapshot, blockOffset, entityOffset,
                now + PAGE_TOKEN_TTL_MILLIS));
        while (scanPages.size() > MAX_PAGE_TOKENS) {
            String oldest = scanPages.keySet().iterator().next();
            scanPages.remove(oldest);
        }
        return token;
    }

    private void expirePageTokens(long now) {
        scanPages.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
    }

    private GazeResult gazeNow(ActorRef actor, GazeRequest request) {
        if (request == null) {
            throw invalidRequest("gaze request is required");
        }
        ToolActor holder = resolve(actor);
        LivingEntity living = holder.living();
        if (living == null) {
            throw new ToolException(ToolError.UNSUPPORTED_ACTOR,
                    "the carrier does not expose a living view direction");
        }

        long capturedAtMillis = System.currentTimeMillis();
        double maxDistance = Math.min(request.maxDistance(), GazeRequest.MAX_DISTANCE);
        Vec3 start = living.getEyePosition();
        Vec3 requestedEnd = start.add(living.getViewVector(1.0F).scale(maxDistance));
        RaySegment loadedRay = loadedRay(holder.level(), start, requestedEnd);
        BlockHitResult blockHit = holder.level().clip(new ClipContext(
                start, loadedRay.end(), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, living));
        boolean hasBlockHit = blockHit.getType() != HitResult.Type.MISS;
        double nearestDistance = !hasBlockHit
                ? start.distanceTo(loadedRay.end())
                : start.distanceTo(blockHit.getLocation());
        GazeHit nearest = !hasBlockHit
                ? null
                : blockHit(blockHit, holder.level(), nearestDistance);

        Vec3 entityRayEnd = hasBlockHit ? blockHit.getLocation() : loadedRay.end();
        AABB rayArea = new AABB(start, entityRayEnd).inflate(1.0D);
        List<Entity> candidates = new ArrayList<>();
        holder.level().getEntities(EntityTypeTest.forClass(Entity.class), rayArea,
                candidate -> isGazeCandidate(candidate, living, start, entityRayEnd),
                candidates, MAX_GAZE_ENTITY_CANDIDATES + 1);
        if (candidates.size() > MAX_GAZE_ENTITY_CANDIDATES) {
            throw new ToolException(ToolError.UNAVAILABLE,
                    "the gaze ray contains too many entity candidates to resolve safely; shorten maxDistance and retry");
        }
        for (Entity candidate : candidates) {
            Vec3 hitPoint = gazeHitPoint(candidate, start, entityRayEnd);
            double distance = start.distanceTo(hitPoint);
            if (distance <= nearestDistance && (nearest == null || distance < nearestDistance)) {
                ResourceLocation type = BuiltInRegistries.ENTITY_TYPE.getKey(candidate.getType());
                if (type != null) {
                    nearestDistance = distance;
                    nearest = new GazeHit(GazeTargetKind.ENTITY, candidate.getUUID().toString(), type.toString(),
                            position(holder.level(), hitPoint), distance, null);
                }
            }
        }
        if (nearest == null && loadedRay.truncated()) {
            throw new ToolException(ToolError.UNAVAILABLE, "the gaze ray reaches an unloaded chunk before a target");
        }
        return nearest == null
                ? GazeResult.miss(capturedAtMillis)
                : GazeResult.hit(nearest, capturedAtMillis);
    }

    private static boolean isGazeCandidate(Entity candidate, LivingEntity observer, Vec3 start, Vec3 end) {
        return !candidate.isRemoved() && candidate != observer && candidate.isPickable()
                && gazeHitPoint(candidate, start, end) != null;
    }

    private static Vec3 gazeHitPoint(Entity candidate, Vec3 start, Vec3 end) {
        return candidate.getBoundingBox().inflate(candidate.getPickRadius()).clip(start, end).orElse(null);
    }

    private static GazeHit blockHit(BlockHitResult hit, ServerLevel level, double distance) {
        BlockPos pos = hit.getBlockPos();
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
        return new GazeHit(GazeTargetKind.BLOCK, id == null ? "" : id.toString(), "",
                position(level, hit.getLocation()), distance,
                new GazeHit.BlockCoordinates(pos.getX(), pos.getY(), pos.getZ()));
    }

    private static ActorPosition position(ServerLevel level, Vec3 position) {
        return new ActorPosition(level.dimension().location().toString(), position.x, position.y, position.z);
    }

    private static RaySegment loadedRay(ServerLevel level, Vec3 start, Vec3 end) {
        int y = BlockPos.containing(start).getY();
        return loadedRay(start, end,
                (chunkX, chunkZ) -> level.hasChunkAt(new BlockPos(chunkX << 4, y, chunkZ << 4)));
    }

    static RaySegment loadedRay(Vec3 start, Vec3 end, BiPredicate<Integer, Integer> isChunkLoaded) {
        BlockPos startBlock = BlockPos.containing(start);
        int startChunkX = startBlock.getX() >> 4;
        int startChunkZ = startBlock.getZ() >> 4;
        if (!isChunkLoaded.test(startChunkX, startChunkZ)) {
            return new RaySegment(start, true);
        }

        double deltaX = end.x - start.x;
        double deltaZ = end.z - start.z;
        int chunkX = startChunkX;
        int chunkZ = startChunkZ;
        int stepX = Double.compare(deltaX, 0.0D);
        int stepZ = Double.compare(deltaZ, 0.0D);
        double nextX = nextChunkBoundary(start.x, deltaX, chunkX);
        double nextZ = nextChunkBoundary(start.z, deltaZ, chunkZ);
        double stepProgressX = deltaX == 0.0D ? Double.POSITIVE_INFINITY : 16.0D / Math.abs(deltaX);
        double stepProgressZ = deltaZ == 0.0D ? Double.POSITIVE_INFINITY : 16.0D / Math.abs(deltaZ);

        while (true) {
            double crossing = Math.min(nextX, nextZ);
            if (crossing > 1.0D) {
                return new RaySegment(end, false);
            }

            boolean crossesX = nextX <= crossing;
            boolean crossesZ = nextZ <= crossing;
            if (crossesX) {
                chunkX += stepX;
                nextX += stepProgressX;
            }
            if (crossesZ) {
                chunkZ += stepZ;
                nextZ += stepProgressZ;
            }

            if (!isChunkLoaded.test(chunkX, chunkZ)) {
                double safeProgress = Math.max(0.0D, crossing - 1.0E-7D);
                return new RaySegment(start.lerp(end, safeProgress), true);
            }
        }
    }

    private static double nextChunkBoundary(double start, double delta, int chunk) {
        if (delta > 0.0D) {
            return ((chunk + 1.0D) * 16.0D - start) / delta;
        }
        if (delta < 0.0D) {
            return (chunk * 16.0D - start) / delta;
        }
        return Double.POSITIVE_INFINITY;
    }

    private InventorySnapshot inventoryNow(ActorRef actor) {
        ToolActor holder = resolve(actor);
        Container inventory = holder.inventory();
        if (inventory == null) {
            throw new ToolException(ToolError.UNAVAILABLE, "that agent body has no inventory");
        }
        if (holder.living() == null) {
            throw new ToolException(ToolError.UNAVAILABLE, "that agent body is no longer in the world");
        }
        return InventorySnapshots.of(inventory, holder.living(), activeSlot(holder, actor));
    }

    private ToolActor resolve(ActorRef actor) {
        if (actor == null) {
            throw invalidRequest("actor is required");
        }
        return ToolActors.resolve(server, actor).orElseThrow(() -> absent(actor));
    }

    private int activeSlot(ToolActor holder, ActorRef actor) {
        if (actor.kind() == ActorRef.Kind.BODY) {
            return bodies.activeSlot(actor.id());
        }
        return holder.living() instanceof ServerPlayer player ? player.getInventory().selected : -1;
    }

    private static ScanCoverage coverage(int examined, int budget, boolean budgetReached,
                                         boolean resultLimitReached, boolean unloadedAreaSkipped,
                                         boolean mayOmitCloserResults) {
        boolean complete = !budgetReached && !resultLimitReached && !unloadedAreaSkipped;
        return new ScanCoverage(complete ? ScanCoverageStatus.COMPLETE : ScanCoverageStatus.PARTIAL,
                examined, budget, budgetReached, resultLimitReached, unloadedAreaSkipped, mayOmitCloserResults);
    }

    private static boolean unloadedChunksSkipped(ServerLevel level, Vec3 origin, int radius) {
        int centerY = BlockPos.containing(origin).getY();
        int minChunkX = BlockPos.containing(origin.x - radius, origin.y, origin.z).getX() >> 4;
        int maxChunkX = BlockPos.containing(origin.x + radius, origin.y, origin.z).getX() >> 4;
        int minChunkZ = BlockPos.containing(origin.x, origin.y, origin.z - radius).getZ() >> 4;
        int maxChunkZ = BlockPos.containing(origin.x, origin.y, origin.z + radius).getZ() >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                double minX = chunkX * 16.0D;
                double minZ = chunkZ * 16.0D;
                double dx = distanceToInterval(origin.x, minX, minX + 16.0D);
                double dz = distanceToInterval(origin.z, minZ, minZ + 16.0D);
                if (dx * dx + dz * dz > (double) radius * radius) {
                    continue;
                }
                if (!level.hasChunkAt(new BlockPos(chunkX << 4, centerY, chunkZ << 4))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double distanceToInterval(double value, double minimum, double maximum) {
        if (value < minimum) {
            return minimum - value;
        }
        if (value > maximum) {
            return value - maximum;
        }
        return 0.0D;
    }

    private static int clamp(int value, int max) {
        return Math.max(1, Math.min(value, max));
    }

    private static ToolException invalidRequest(String message) {
        return new ToolException(ToolError.INVALID_ARGS, message);
    }

    private static ToolException absent(ActorRef actor) {
        return new ToolException(ToolError.UNAVAILABLE, actor.kind() == ActorRef.Kind.BODY
                ? "the agent body is not present"
                : "the player is not online");
    }

    private record ScanPart<T>(List<T> hits, ScanCoverage coverage) {
        private static <T> ScanPart<T> empty() {
            return new ScanPart<>(List.of(), ScanCoverage.notRequested());
        }
    }

    private record BlockCandidate(BlockPos position, double distanceSquared) {
    }

    private record ScanQuery(ActorRef.Kind actorKind, String actorId, String dimension, int radius, int candidateBudget,
                             String blockFilter, String entityFilter) {
    }

    private record ScanSnapshot(ScanQuery query, List<BlockHit> blocks, List<EntityHit> entities,
                                ScanCoverage blockCoverage, ScanCoverage entityCoverage, ActorPosition origin,
                                long capturedAtMillis) {
    }

    private record ScanPageCursor(ScanSnapshot snapshot, int blockOffset, int entityOffset,
                                  long expiresAtMillis) {
    }

    record RaySegment(Vec3 end, boolean truncated) {
    }

    private record BlockFilter(ResourceLocation id, TagKey<Block> tag) {
        private static BlockFilter parse(ServerLevel level, String raw) {
            if (raw.startsWith("#")) {
                ResourceLocation id = ResourceLocation.tryParse(raw.substring(1));
                if (id == null) {
                    throw invalidRequest("invalid block tag: " + raw);
                }
                TagKey<Block> tag = TagKey.create(Registries.BLOCK, id);
                if (level.registryAccess().registryOrThrow(Registries.BLOCK).getTag(tag).isEmpty()) {
                    throw invalidRequest("unknown block tag: " + raw);
                }
                return new BlockFilter(null, tag);
            }
            ResourceLocation id = ResourceLocation.tryParse(raw);
            if (id == null || !level.registryAccess().registryOrThrow(Registries.BLOCK).containsKey(id)) {
                throw invalidRequest("unknown block id: " + raw);
            }
            return new BlockFilter(id, null);
        }

        private boolean matches(BlockState state) {
            if (tag != null) {
                return state.is(tag);
            }
            ResourceLocation actual = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            return id != null && id.equals(actual);
        }
    }

    private record EntityFilter(ResourceLocation type, TagKey<EntityType<?>> tag, UUID uuid) {
        private static EntityFilter parse(ServerLevel level, String raw) {
            UUID uuid = parseUuid(raw);
            if (uuid != null) {
                return new EntityFilter(null, null, uuid);
            }
            if (raw.startsWith("#")) {
                ResourceLocation id = ResourceLocation.tryParse(raw.substring(1));
                if (id == null) {
                    throw invalidRequest("invalid entity tag: " + raw);
                }
                TagKey<EntityType<?>> tag = TagKey.create(Registries.ENTITY_TYPE, id);
                if (level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).getTag(tag).isEmpty()) {
                    throw invalidRequest("unknown entity tag: " + raw);
                }
                return new EntityFilter(null, tag, null);
            }
            ResourceLocation type = ResourceLocation.tryParse(raw);
            if (type == null || !level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).containsKey(type)) {
                throw invalidRequest("unknown entity type id: " + raw);
            }
            return new EntityFilter(type, null, null);
        }

        private boolean matches(Entity entity) {
            if (uuid != null) {
                return uuid.equals(entity.getUUID());
            }
            if (tag != null) {
                return entity.getType().is(tag);
            }
            ResourceLocation actual = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            return type != null && type.equals(actual);
        }

        private static UUID parseUuid(String raw) {
            try {
                return UUID.fromString(raw);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }
}
