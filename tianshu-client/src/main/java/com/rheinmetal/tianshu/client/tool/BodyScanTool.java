package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.entity.EntityQueryPort;
import com.rheinmetal.tianshu.api.entity.ScanRequest;
import com.rheinmetal.tianshu.api.entity.ScanResult;
import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;

/**
 * Looks around an actor for nearby blocks or entities by id, tag, or entity UUID.
 *
 * <p>Read-only. A call must name at least one filter; there is no "give me everything" mode. The adapter limits
 * block positions examined and entity candidates collected, orders hits by distance, and reports whether an
 * incomplete scan could have omitted a closer match.</p>
 */
public final class BodyScanTool implements TianshuTool<BodyScanTool.Args, ScanResult> {

    public static final ToolId ID = ToolId.of("minecraft", "entity.scan");

    public record Args(String body, int radius, int limit, int candidateBudget, String blocks, String entities,
                       String pageToken) {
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
        return "Scans nearby blocks or entities by exact id, #tag, or entity UUID. Observed hits are distance-sorted and paged. Check each coverage field's mayOmitCloserResults value before treating a hit as the nearest match.";
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return ScanResult.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        properties.add("body", BodyToolSchemas.body());
        properties.add("radius", BodyToolSchemas.integer("Radius in blocks; defaults to 8, clamped by the server"));
        properties.add("limit", BodyToolSchemas.integer("Maximum results per kind; defaults to 64 and is capped at 256"));
        properties.add("candidateBudget", BodyToolSchemas.integer("Maximum block positions examined or matching in-range entities collected per requested kind; the server spatial index may inspect additional nearby entities; defaults to 4096 and is capped at 8192"));
        properties.add("blocks", BodyToolSchemas.text("Optional block id such as minecraft:stone, or block tag such as #minecraft:logs. Provide blocks or entities, or both."));
        properties.add("entities", BodyToolSchemas.text("Optional entity type id, entity UUID, or entity type tag such as #minecraft:skeletons. Provide entities or blocks, or both."));
        properties.add("pageToken", BodyToolSchemas.text("Non-empty token from the previous page to continue that scan snapshot. An empty token means there is no next page."));
        return BodyToolSchemas.object(properties);
    }

    @Override
    public CompletableFuture<ScanResult> invoke(ToolContext context, Args args) {
        String blocks = args == null || args.blocks() == null ? "" : args.blocks().trim();
        String entities = args == null || args.entities() == null ? "" : args.entities().trim();
        if (blocks.isEmpty() && entities.isEmpty()) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS,
                    "entity.scan needs a block or entity filter"));
        }
        ToolCaller caller = context.caller();
        ActorScope scope = ActorScope.body(caller, args == null ? null : args.body());
        if (scope.refusal().isPresent()) {
            return CompletableFuture.failedFuture(scope.refusal().get());
        }
        int radius = args == null || args.radius() <= 0
                ? ScanRequest.DEFAULT_RADIUS
                : Math.min(args.radius(), ScanRequest.MAX_RADIUS);
        int limit = args == null || args.limit() <= 0
                ? ScanRequest.DEFAULT_LIMIT
                : Math.min(args.limit(), ScanRequest.MAX_LIMIT);
        int candidateBudget = args == null || args.candidateBudget() <= 0
                ? ScanRequest.DEFAULT_CANDIDATE_BUDGET
                : Math.min(args.candidateBudget(), ScanRequest.MAX_CANDIDATE_BUDGET);
        String pageToken = args == null || args.pageToken() == null ? "" : args.pageToken().trim();
        ActorRef actor = scope.actor();
        return TianshuRuntimePorts.find(EntityQueryPort.class)
                .map(port -> port.scan(actor, new ScanRequest(radius, limit, candidateBudget, blocks, entities,
                        pageToken)))
                .orElseGet(() -> CompletableFuture.failedFuture(new ToolException(ToolError.UNAVAILABLE,
                        "world scanning is only available on the server")));
    }
}
