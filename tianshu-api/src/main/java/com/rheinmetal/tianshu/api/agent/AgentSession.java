package com.rheinmetal.tianshu.api.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityChange;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.capability.CapabilityExposure;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityKind;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCallHandle;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolConcurrency;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolSpec;
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The stable entry point an agent uses: discovery, JSON invocation, capability reads, cancellation and change
 * subscription. It composes the existing platform pieces and carries no Minecraft, loader or feature types.
 *
 * <p>This is deliberately a facade, not a second registry: everything here delegates to {@link TianshuTools} and
 * {@link CapabilityCatalog}, so an agent and a mod see exactly the same policy, limits and error envelopes.</p>
 */
public final class AgentSession {

    /** Bumped for incompatible changes to {@link #describe()}. */
    public static final String PROTOCOL = "tianshu.agent/1";

    private static final List<String> WAIT_FIELDS = List.of("timeoutMillis", "waitLimitSeconds", "cancelable");

    private final ToolCaller caller;
    private final ToolSide side;

    private AgentSession(ToolCaller caller, ToolSide side) {
        this.caller = Objects.requireNonNull(caller, "caller");
        this.side = Objects.requireNonNull(side, "side");
    }

    public static AgentSession client(ToolCaller caller) {
        return new AgentSession(caller, ToolSide.CLIENT);
    }

    public static AgentSession server(ToolCaller caller) {
        return new AgentSession(caller, ToolSide.SERVER);
    }

    public ToolCaller caller() {
        return caller;
    }

    public ToolSide side() {
        return side;
    }

    /** Tools this caller can actually call on this side, already filtered by permission and enablement. */
    public List<ToolSpec> tools() {
        return TianshuTools.catalog(caller, side);
    }

    /** Tool, skill, resource and prompt rows the caller may see; connectors are not exposed. */
    public List<CapabilityDescriptor> capabilities() {
        return CapabilityExposure.exposed(caller, side);
    }

    /** One machine-readable contract an external agent can fetch before its first call. */
    public JsonObject describe() {
        // One read of the table, so the revision the document quotes is the revision its rows came from.
        var table = CapabilityCatalog.view(caller, side);
        JsonObject document = new JsonObject();
        document.addProperty("protocol", PROTOCOL);
        document.addProperty("revision", table.revision());
        JsonObject identity = new JsonObject();
        identity.addProperty("kind", caller.kind().name());
        identity.addProperty("id", caller.id());
        identity.addProperty("operator", caller.operator());
        document.add("caller", identity);
        document.addProperty("side", side.name());

        JsonObject limits = new JsonObject();
        limits.addProperty("maxPending", ToolConcurrency.MAX_PENDING);
        limits.addProperty("maxInFlightPerCaller", ToolConcurrency.MAX_IN_FLIGHT_PER_CALLER);
        document.add("limits", limits);

        JsonArray toolRows = new JsonArray();
        for (ToolSpec spec : table.tools()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", spec.id().toString());
            row.addProperty("category", spec.category().name());
            row.addProperty("description", spec.description());
            row.addProperty("enabled", spec.enabled());
            row.addProperty("timeoutMillis", spec.timeoutMillis());
            row.addProperty("cancelable", spec.cancelable());
            if (spec.argsSchema() != null) {
                row.add("argsSchema", spec.argsSchema());
            }
            toolRows.add(row);
        }
        document.add("tools", toolRows);

        JsonArray capabilityRows = new JsonArray();
        for (CapabilityDescriptor row : table.capabilities()) {
            JsonObject object = new JsonObject();
            object.addProperty("id", row.id().toString());
            object.addProperty("kind", row.kind().toString());
            object.addProperty("binding", row.binding().toString());
            object.addProperty("description", row.description());
            object.addProperty("permission", row.permission().name());
            // Present for tools; an agent needs "exists but is switched off" to be distinguishable from "absent".
            JsonObject attributes = row.attributes();
            object.addProperty("enabled", enabledOf(attributes));
            if (row.kind().isTool() || CapabilityKind.WORKFLOW.equals(row.kind())) {
                for (String field : WAIT_FIELDS) {
                    if (attributes.has(field)) {
                        object.add(field, attributes.get(field));
                    }
                }
            }
            capabilityRows.add(object);
        }
        document.add("capabilities", capabilityRows);
        return document;
    }

    /** Calls a tool and returns the standard envelope; errors are values, not dropped futures. */
    public CompletableFuture<JsonObject> call(ToolId id, JsonElement args) {
        return TianshuTools.callJson(ToolId.of(id.namespace(), id.name()), args, caller, side);
    }

    /** Same call with a handle for {@link ToolCallHandle#requestStop()} and the original action's receipt. */
    public ToolCallHandle callHandled(ToolId id, JsonElement args) {
        return TianshuTools.callHandled(id, args, caller, side);
    }

    /** Starts a tool call under this caller's identity and keeps its result available by task id. */
    public AgentTask startTask(ToolId id, JsonElement args) {
        return AgentTaskRegistry.start(id, args, caller, side);
    }

    /** Active and retained tasks started by this caller on this side. */
    public List<AgentTask> tasks() {
        return AgentTaskRegistry.list(caller, side);
    }

    /** Inspects a task started by this caller on this side. */
    public Optional<AgentTask> task(String id) {
        return AgentTaskRegistry.inspect(id, caller, side);
    }

    /** Requests cooperative stopping of a task started by this caller on this side. */
    public Optional<StopRequestStatus> stopTask(String id) {
        return AgentTaskRegistry.stop(id, caller, side);
    }

    /** Reads the original tool envelope after a task completes. */
    public Optional<AgentTaskResult> taskResult(String id) {
        return AgentTaskRegistry.result(id, caller, side);
    }

    /**
     * Reads a capability by id: a tool goes through the tool path (schema and policy apply); a skill, resource or
     * prompt goes through the capability table and returns its text envelope.
     */
    public CompletableFuture<JsonObject> read(CapabilityId id, JsonObject args) {
        CapabilityDescriptor descriptor = CapabilityCatalog.find(id).orElse(null);
        if (descriptor != null && descriptor.kind().isTool()) {
            return TianshuTools.callJson(ToolId.of(id.namespace(), id.name()), args, caller, side);
        }
        return CapabilityCatalog.invoke(id, args, caller, side);
    }

    /** Subscribes to in-process capability changes; the returned runnable unsubscribes. */
    public Runnable onChange(CapabilityChange.Listener listener) {
        return CapabilityCatalog.subscribe(caller, side, listener);
    }

    /** Best effort, as documented on {@link ToolCallHandle#cancel}. */
    public boolean cancel(String requestId) {
        return side == ToolSide.CLIENT && TianshuTools.cancel(requestId, caller);
    }

    /** {@code attributes.enabled} when a tool published one; anything else means "not switched off". */
    private static boolean enabledOf(JsonObject attributes) {
        JsonElement value = attributes.get("enabled");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            return true;
        }
        return value.getAsBoolean();
    }
}
