package com.rheinmetal.tianshu.api.entity;

import java.util.List;
import java.util.Objects;

/**
 * One page of scan hits, with per-kind coverage and the origin of the captured scan snapshot.
 *
 * <p>Legacy constructors do not supply an origin. Call {@link #hasOrigin()} before reading it.</p>
 */
public record ScanResult(
        List<BlockHit> blocks,
        List<EntityHit> entities,
        ScanCoverage blockCoverage,
        ScanCoverage entityCoverage,
        String nextPageToken,
        ActorPosition origin,
        long capturedAtMillis
) {

    /** Keeps callers using the original result shape working. The origin is absent for these legacy results. */
    public ScanResult(List<BlockHit> blocks, List<EntityHit> entities) {
        this(blocks, entities, ScanCoverage.unknown(), ScanCoverage.unknown(), "", null, 0L);
    }

    /** Keeps callers using the previous result shape working. The origin is absent for these legacy results. */
    public ScanResult(List<BlockHit> blocks, List<EntityHit> entities, ScanCoverage blockCoverage,
                      ScanCoverage entityCoverage) {
        this(blocks, entities, blockCoverage, entityCoverage, "", null, 0L);
    }

    public ScanResult {
        Objects.requireNonNull(blocks, "blocks");
        Objects.requireNonNull(entities, "entities");
        Objects.requireNonNull(blockCoverage, "blockCoverage");
        Objects.requireNonNull(entityCoverage, "entityCoverage");
        nextPageToken = nextPageToken == null ? "" : nextPageToken.trim();
        blocks = List.copyOf(blocks);
        entities = List.copyOf(entities);
        capturedAtMillis = Math.max(0L, capturedAtMillis);
    }

    /** Whether this result includes a sampled origin position. */
    public boolean hasOrigin() {
        return origin != null;
    }
}
