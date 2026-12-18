package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/**
 * What to look at: a radius around the actor, bounded result collection, and a filter per kind.
 *
 * <p>A blank filter means "do not scan that kind" — there is no implicit "everything" mode. The adapter must clamp
 * radius, result count, and candidate budget, and report any area it could not inspect. For entity scans, the
 * candidate budget limits matching entities collected from the spatial query, not every entity examined internally
 * by the game's spatial index.</p>
 */
public record ScanRequest(int radius, int limit, int candidateBudget, String blockFilter, String entityFilter,
                          String pageToken) {

    public static final int DEFAULT_RADIUS = 8;
    public static final int MAX_RADIUS = 16;
    public static final int DEFAULT_LIMIT = 64;
    public static final int MAX_LIMIT = 256;
    public static final int DEFAULT_CANDIDATE_BUDGET = 4096;
    public static final int MAX_CANDIDATE_BUDGET = 8192;
    public static final int MAX_RESULTS_PER_KIND = 256;

    /** Keeps source and binary callers using the original request shape working. */
    public ScanRequest(int radius, int limit, String blockFilter, String entityFilter) {
        this(radius, limit, DEFAULT_CANDIDATE_BUDGET, blockFilter, entityFilter, "");
    }

    public ScanRequest(int radius, int limit, int candidateBudget, String blockFilter, String entityFilter) {
        this(radius, limit, candidateBudget, blockFilter, entityFilter, "");
    }

    public ScanRequest {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius must be positive: " + radius);
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive: " + limit);
        }
        if (candidateBudget <= 0) {
            throw new IllegalArgumentException("candidateBudget must be positive: " + candidateBudget);
        }
        Objects.requireNonNull(blockFilter, "blockFilter");
        Objects.requireNonNull(entityFilter, "entityFilter");
        blockFilter = blockFilter.trim();
        entityFilter = entityFilter.trim();
        if (blockFilter.isBlank() && entityFilter.isBlank()) {
            throw new IllegalArgumentException("at least one scan filter is required");
        }
        pageToken = pageToken == null ? "" : pageToken.trim();
        if (pageToken.length() > 64) {
            throw new IllegalArgumentException("pageToken is too long");
        }
    }

    public boolean wantsBlocks() {
        return !blockFilter.isBlank();
    }

    public boolean wantsEntities() {
        return !entityFilter.isBlank();
    }
}
