package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.capability.skill.SkillReferences;
import com.rheinmetal.tianshu.api.tool.BodyAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCatalogEntry;
import com.rheinmetal.tianshu.api.tool.CancellationSignal;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolPolicy;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import com.rheinmetal.tianshu.api.tool.ToolSpec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The capability table: one registry for tools, skills, resources, prompts and connectors (and whatever kind a
 * provider introduces next).
 *
 * <p>The table holds descriptors and handlers, never content. A consumer asks what exists, renders what it
 * understands, and calls back by id; the provider executes. Tools are mirrored here from {@link TianshuTools} so a
 * single query can see every capability, but tool execution still goes through the tool registry — one executor,
 * one policy path.</p>
 *
 * <p>Consumer-facing rules stay here rather than in every AI module: permission, side reachability and timeouts are
 * checked once at invocation.</p>
 *
 * <p>State is one immutable table per revision, swapped atomically. A consumer that reads the revision and the rows
 * must not see them disagree, and the earlier shape — a mutable map beside a separate counter — allowed exactly that:
 * a describe() call took the counter, another thread registered something, and the document claimed a version older
 * than its own content.</p>
 */
public final class CapabilityCatalog {

    static final long DEFAULT_TIMEOUT_MILLIS = 5_000L;

    /**
     * A consumer's view of the table: the revision and the rows it belongs to, read as one.
     *
     * @param revision    monotonic change counter, taken at the same instant as {@code descriptors}
     * @param descriptors every row, ordered by id
     */
    public record Snapshot(long revision, List<CapabilityDescriptor> descriptors) {
    }

    public record RegisteredTool(CapabilityDescriptor descriptor, TianshuTool<?, ?> tool) {
        public boolean enabled() {
            return descriptor.enabled();
        }
    }

    private record Entry(CapabilityDescriptor descriptor, CapabilityHandler handler, TianshuTool<?, ?> tool,
                         ToolPolicy policy, WorkflowBudget.Estimate budget) implements WorkflowBudget.Dependency {
        @Override
        public WorkflowDeclaration workflow() {
            return tool instanceof WorkflowTool workflow ? workflow.declaration() : null;
        }

        @Override
        public long timeoutMillis() {
            return policy == null ? timeoutOf(descriptor) : policy.timeoutMillis();
        }

        private Entry resolve(WorkflowBudget estimates) {
            WorkflowDeclaration plan = workflow();
            if (plan == null) {
                return this;
            }
            var next = estimates.estimate(plan);
            if (next.equals(budget)) {
                return this;
            }
            ToolPolicy resolved = policy.withTimeout(next.callLimitMillis());
            JsonObject attributes = descriptor.attributes();
            describeWaiting(resolved, attributes);
            return new Entry(descriptor.withAttributes(attributes), handler, tool, resolved, next);
        }
    }

    /** The stored state: what a consumer sees, plus the handlers it may not. */
    private static final class Table {
        private final long revision;
        private final List<CapabilityDescriptor> descriptors;
        private final Map<CapabilityId, Entry> entries;

        private Table(long revision, List<CapabilityDescriptor> descriptors, Map<CapabilityId, Entry> entries) {
            this.revision = revision;
            this.descriptors = descriptors;
            this.entries = entries;
        }

        private static Table empty() {
            return new Table(0L, List.of(), Map.of());
        }

        private Table with(Entry added) {
            Map<CapabilityId, Entry> next = new LinkedHashMap<>(entries);
            next.put(added.descriptor().id(), added);
            return revised(next);
        }

        private Table without(CapabilityId id) {
            Map<CapabilityId, Entry> next = new LinkedHashMap<>(entries);
            next.remove(id);
            return revised(next);
        }

        /** Publish derived policy together with its dependencies, including late registrations and removals. */
        private Table revised(Map<CapabilityId, Entry> next) {
            var estimates = new WorkflowBudget(next::get);
            next.replaceAll((id, entry) -> entry.resolve(estimates));
            return new Table(revision + 1, ordered(next), Map.copyOf(next));
        }

        private Table cleared() {
            return new Table(revision + 1, List.of(), Map.of());
        }

        private static List<CapabilityDescriptor> ordered(Map<CapabilityId, Entry> entries) {
            List<CapabilityDescriptor> rows = new ArrayList<>(entries.size());
            for (Entry entry : entries.values()) {
                rows.add(entry.descriptor());
            }
            rows.sort(Comparator.comparing(CapabilityDescriptor::id));
            return List.copyOf(rows);
        }
    }

    private static final AtomicReference<Table> TABLE = new AtomicReference<>(Table.empty());
    private static final List<CapabilityChange.Listener> LISTENERS = new CopyOnWriteArrayList<>();

    /**
     * Where non-tool handlers run.
     *
     * <p>A handler is allowed to be synchronous — {@code TextCapabilityProvider} and
     * {@code SkillFileProvider} all do their I/O before returning a future — and the five-second budget could not
     * bound that, because {@code orTimeout} only governs a future that already exists. Running the invocation here
     * makes the budget real: the caller gets its future immediately, and a handler stuck on a dead socket costs a
     * worker instead of the game thread.</p>
     *
     * <p>Bounded, not cached: a caller that times out leaves its worker behind, so an unbounded pool let a slow device
     * turn repeated timeouts into unbounded threads. A fixed pool caps how many can be stuck at once; the rest wait in
     * a queue that the same five-second budget covers, because the timeout starts when the future is created.</p>
     */
    private static final ThreadPoolExecutor HANDLERS = new ThreadPoolExecutor(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            30L, TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(64),
            runnable -> {
                Thread thread = new Thread(runnable, "tianshu-capability");
                thread.setDaemon(true);
                return thread;
            },
            // A full queue means every worker is stuck on something; answering "busy" immediately is better than
            // letting the caller wait out its own timeout behind work that will not start.
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    /** How many handlers are executing or waiting; a diagnostic for "the table is stuck behind a slow provider". */
    public static int handlerQueueDepth() {
        return HANDLERS.getQueue().size();
    }

    private CapabilityCatalog() {
    }

    /** Publishes a non-tool capability. Tools register through {@link TianshuTools#register}. */
    public static void register(CapabilityDescriptor descriptor, CapabilityHandler handler) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(handler, "handler");
        if (descriptor.kind().isTool()) {
            throw new IllegalArgumentException("tools are registered through TianshuTools, not the capability table");
        }
        timeoutOf(descriptor);
        add(new Entry(descriptor, handler, null, null, null));
    }

    public static final class DuplicateCapabilityException extends IllegalArgumentException {
        private DuplicateCapabilityException(CapabilityId id) {
            super("capability " + id + " is already registered");
        }
    }

    private static void add(Entry entry) {
        CapabilityDescriptor descriptor = entry.descriptor();
        Table current;
        Table next;
        do {
            current = TABLE.get();
            Entry existing = current.entries.get(descriptor.id());
            if (existing != null) {
                if (entry.tool() != null && existing.tool() == entry.tool()
                        && descriptor.provider().equals(existing.descriptor().provider())
                        && descriptor.sharing().equals(existing.descriptor().sharing())) {
                    return;
                }
                throw new DuplicateCapabilityException(descriptor.id());
            }
            next = current.with(entry);
        } while (!TABLE.compareAndSet(current, next));
        notifyListeners(CapabilityChange.Action.ADDED, next.entries.get(descriptor.id()).descriptor());
        notifyWorkflowChanges(current, next);
    }

    /** Removes a capability; the entry disappears from every consumer's view immediately. */
    public static void unregister(CapabilityId id) {
        remove(id, null, false);
    }

    public static boolean removeTool(ToolId id, TianshuTool<?, ?> expected) {
        return remove(CapabilityId.of(id.namespace(), id.name()), expected, true);
    }

    public static RegisteredTool registeredTool(ToolId id) {
        Entry entry = TABLE.get().entries.get(CapabilityId.of(id.namespace(), id.name()));
        return entry == null || entry.tool() == null ? null : new RegisteredTool(entry.descriptor(), entry.tool());
    }

    public record SessionView(long revision, List<CapabilityDescriptor> capabilities, List<ToolSpec> tools) {}

    public static SessionView view(ToolCaller caller, ToolSide side) {
        Table table;
        CapabilitySubscription rule;
        long revision;
        synchronized (CapabilitySubscriptions.class) {
            table = TABLE.get();
            rule = CapabilitySubscriptions.ruleFor(caller.id());
            revision = table.revision + CapabilitySubscriptions.revision();
        }
        var allowed = TianshuTools.autonomyFor(side, caller);
        List<CapabilityDescriptor> rows = new ArrayList<>();
        List<ToolSpec> tools = new ArrayList<>();
        for (var row : table.descriptors) {
            if (!CapabilityExposure.exposed(row, caller, side, allowed, rule)) {
                continue;
            }
            rows.add(row);
            Entry entry = table.entries.get(row.id());
            var tool = entry.tool();
            if (tool != null) {
                ToolPolicy policy = entry.policy();
                tools.add(new ToolSpec(tool.id(), tool.category(), tool.description(), tool.argsSchema(),
                        row.enabled(), policy.timeoutMillis(), policy.cancelable()));
            }
        }
        return new SessionView(revision, List.copyOf(rows), List.copyOf(tools));
    }

    /** Compact server catalogue shared by login, refresh and change-driven pushes. */
    public static List<ToolCatalogEntry> serverTools(ToolCaller caller) {
        var table = TABLE.get();
        var allowed = TianshuTools.autonomyFor(ToolSide.SERVER, caller);
        var rule = CapabilitySubscriptions.ruleFor(caller.id());
        return table.descriptors.stream()
                .filter(row -> row.side() == ToolSide.SERVER && table.entries.get(row.id()).tool() != null)
                .filter(row -> CapabilityExposure.exposed(row, caller, ToolSide.SERVER, allowed, rule))
                .map(row -> new ToolCatalogEntry(row.id().toString(), row.enabled()))
                .toList();
    }

    public static Runnable subscribe(ToolCaller caller, ToolSide side, CapabilityChange.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        Runnable rows = subscribe(change -> {
            if (CapabilityExposure.exposed(change.descriptor(), caller, side, TianshuTools.autonomyFor(side, caller),
                    CapabilitySubscriptions.ruleFor(caller.id()))) {
                listener.onChange(change);
            }
        });
        Runnable rules = CapabilitySubscriptions.observe(caller.id(), (before, after) -> {
            var allowed = TianshuTools.autonomyFor(side, caller);
            for (var row : list()) {
                boolean was = CapabilityExposure.exposed(row, caller, side, allowed, before);
                boolean now = CapabilityExposure.exposed(row, caller, side, allowed, after);
                if (was != now) {
                    listener.onChange(new CapabilityChange(now ? CapabilityChange.Action.ADDED : CapabilityChange.Action.REMOVED, row));
                }
            }
        });
        return () -> {
            rules.run();
            rows.run();
        };
    }

    /**
     * Subscribes to in-process changes and returns the unsubscriber. A listener must not throw across the registry;
     * a throwing listener is isolated so one consumer cannot break registration for everyone else.
     */
    public static Runnable subscribe(CapabilityChange.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** Monotonic change counter: consumers can poll it and refresh their view when it moves. */
    public static long revision() {
        return TABLE.get().revision;
    }

    /** The revision and the rows it belongs to, read as one. */
    public static Snapshot snapshot() {
        Table table = TABLE.get();
        return new Snapshot(table.revision, table.descriptors);
    }

    public static Optional<CapabilityDescriptor> find(CapabilityId id) {
        Entry entry = TABLE.get().entries.get(id);
        return entry == null ? Optional.empty() : Optional.of(entry.descriptor());
    }

    public static List<CapabilityDescriptor> list() {
        return TABLE.get().descriptors;
    }

    public static List<CapabilityDescriptor> list(CapabilityKind kind) {
        return list().stream().filter(descriptor -> descriptor.kind().equals(kind)).toList();
    }

    /**
     * Invokes one capability and returns the tool/agent envelope
     * ({@code {"ok":true,...}} / {@code {"ok":false,"code":...}}).
     *
     * <p>The handler runs on {@link #HANDLERS}, not on the calling thread: see that field's note on why the timeout
     * only means something this way.</p>
     */
    public static CompletableFuture<JsonObject> invoke(CapabilityId id, JsonObject args, ToolCaller caller,
                                                       ToolSide side) {
        return invoke(id, args, caller, side, CancellationSignal.NEVER);
    }

    static CompletableFuture<JsonObject> invoke(CapabilityId id, JsonObject args, ToolCaller caller,
                                                ToolSide side, CancellationSignal cancellation) {
        return invoke(id, args, caller, side, cancellation, null);
    }

    /**
     * Invokes one capability as a node of a larger run.
     *
     * <p>The budget is handed to the tool layer so a node that is itself a workflow spends the caller's remaining
     * steps instead of opening a fresh account — the reason a plan of plans cannot multiply its own bound.</p>
     */
    static CompletableFuture<JsonObject> invoke(CapabilityId id, JsonObject args, ToolCaller caller,
                                                ToolSide side, CancellationSignal cancellation,
                                                com.rheinmetal.tianshu.api.tool.RunBudget budget) {
        return invokeEntry(TABLE.get().entries.get(id), id, args, caller, side, cancellation, budget);
    }

    /** Binds an observation to a read-only provider. A replaced registration cannot inherit the pending watch. */
    static CapabilityHandler readProbe(CapabilityId id, ToolCaller caller, ToolSide side,
                                       com.rheinmetal.tianshu.api.tool.RunBudget budget) {
        Entry entry = TABLE.get().entries.get(id);
        if (entry == null || !CapabilityAccess.visibleTo(entry.descriptor(), caller)) {
            throw new IllegalArgumentException("unknown observation capability " + id);
        }
        boolean readOnly;
        if (entry.tool() != null) {
            readOnly = switch (entry.tool().category()) {
                case LOCAL, SERVER_READ, BODY_READ -> true;
                case SERVER_WRITE, BODY_WRITE -> false;
            };
        } else {
            JsonElement declared = entry.descriptor().attributes().get("readOnly");
            readOnly = declared != null && declared.isJsonPrimitive() && declared.getAsJsonPrimitive().isBoolean()
                    && declared.getAsBoolean();
        }
        if (!readOnly) {
            throw new IllegalArgumentException("observation requires a read-only capability: " + id);
        }
        return (context, args) -> TABLE.get().entries.get(id) == entry
                ? invokeEntry(entry, id, args, caller, side, context.cancellation(), budget)
                : CompletableFuture.completedFuture(error("UNAVAILABLE", "observation provider changed: " + id));
    }

    private static CompletableFuture<JsonObject> invokeEntry(Entry entry, CapabilityId id, JsonObject args,
                                                             ToolCaller caller, ToolSide side,
                                                             CancellationSignal cancellation,
                                                             com.rheinmetal.tianshu.api.tool.RunBudget budget) {
        if (entry == null) {
            return CompletableFuture.completedFuture(error("UNKNOWN_CAPABILITY", "no capability named " + id));
        }
        CapabilityDescriptor descriptor = entry.descriptor();
        if (!CapabilityAccess.visibleTo(descriptor, caller)) {
            // Same answer as "no such capability": a caller that cannot see it must not learn that it exists. The
            // catalogue filters what a module can see, so invoking what it cannot see is a bug on its side, not a
            // permission it can argue with.
            return CompletableFuture.completedFuture(error("UNKNOWN_CAPABILITY", "no capability named " + id));
        }
        if (descriptor.permission() == ToolPermission.OPERATOR && !caller.operator()) {
            return CompletableFuture.completedFuture(error("NO_PERMISSION", id + " needs an operator"));
        }
        if (descriptor.side() == ToolSide.SERVER && side == ToolSide.CLIENT && !TianshuTools.serverAvailable()) {
            return CompletableFuture.completedFuture(error("UNSUPPORTED_SIDE",
                    id + " needs the Tianshu server component"));
        }
        if (entry.tool() != null) {
            return TianshuTools.callRegisteredJson(entry.tool(), args, caller, side, cancellation, budget);
        }
        CapabilityHandler handler = entry.handler();
        JsonObject safeArgs = args == null ? new JsonObject() : args;
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        CapabilityContext context = new CapabilityContext(caller, side,
                () -> answer.isDone() || cancellation.isCancelled());
        AtomicReference<CompletableFuture<JsonObject>> pending = new AtomicReference<>();
        FutureTask<Void> invocation = new FutureTask<>(() -> {
            if (cancellation.isCancelled()) {
                answer.complete(error("CANCELLED", "the capability call was cancelled"));
            }
            if (answer.isDone()) {
                return null;
            }
            try {
                var response = Objects.requireNonNull(handler.invoke(context, safeArgs));
                pending.set(response);
                if (answer.isDone()) {
                    response.cancel(true);
                } else {
                    response.whenComplete((value, failure) -> {
                        if (failure == null) {
                            answer.complete(Objects.requireNonNullElseGet(value,
                                    () -> error("FAILED", "the capability produced no answer")));
                        } else {
                            answer.completeExceptionally(failure);
                        }
                    });
                }
            } catch (Throwable failure) {
                answer.completeExceptionally(failure);
            }
            return null;
        });
        try {
            HANDLERS.execute(invocation);
        } catch (java.util.concurrent.RejectedExecutionException saturated) {
            return CompletableFuture.completedFuture(error("BUSY", id + " is waiting behind slow providers"));
        }
        return answer.orTimeout(timeoutOf(descriptor), TimeUnit.MILLISECONDS).handle((value, failure) -> {
            if (failure instanceof TimeoutException) {
                invocation.cancel(true);
                HANDLERS.remove(invocation);
                var response = pending.get();
                if (response != null) {
                    response.cancel(true);
                }
            }
            return failure == null ? value : failureOf(failure);
        });
    }

    /** Resolves a tool attachment on the same bounded pool used for other file-backed content. */
    public static CompletableFuture<Optional<SkillReferences.Document>> readToolDocument(CapabilityId id, ToolCaller caller) {
        try {
            return CompletableFuture.supplyAsync(() -> find(id)
                    .filter(row -> row.kind().isTool() && CapabilityAccess.visibleTo(row, caller))
                    .flatMap(row -> SkillReferences.of(id)), HANDLERS);
        } catch (java.util.concurrent.RejectedExecutionException saturated) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.BUSY, "document reader is busy"));
        }
    }

    /** Kernel use: mirrors one tool into the table. Not part of the consumer contract. */
    public static void publishTool(TianshuTool<?, ?> tool, String provider, CapabilitySharing sharing) {
        Objects.requireNonNull(tool, "tool");
        JsonObject attributes = new JsonObject();
        sharing.into(attributes);
        if (tool.argsSchema() != null) {
            attributes.add("argsSchema", strictSchema(tool.argsSchema()));
        }
        attributes.addProperty("category", tool.category().name().toLowerCase(java.util.Locale.ROOT));
        ToolPolicy policy = tool.policy();
        attributes.addProperty("enabled", policy.enabledByDefault());
        describeAutonomy(tool, attributes);
        describeWaiting(policy, attributes);
        CapabilityDescriptor descriptor = new CapabilityDescriptor(
                CapabilityId.parse(tool.id().toString()),
                CapabilityKind.TOOL,
                CapabilityBinding.LOCAL,
                tool.description(),
                tool.executionSide(),
                policy.permission(),
                provider,
                attributes
        );
        add(new Entry(descriptor, null, tool, policy, null));
    }

    static void describeAutonomy(TianshuTool<?, ?> tool, JsonObject attributes) {
        var required = Objects.requireNonNull(tool.requiredAutonomy(), "requiredAutonomy");
        if (required.getClass() != tool.category().defaultAutonomy().getClass()) {
            throw new IllegalArgumentException(tool.id() + " declares an autonomy tier incompatible with " + tool.category());
        }
        if (required instanceof ToolAutonomy player) {
            attributes.addProperty("autonomy", player.name());
        } else if (required instanceof BodyAutonomy body) {
            attributes.addProperty("bodyAutonomy", body.name());
        }
    }

    static WorkflowBudget.Estimate budgetFor(WorkflowDeclaration plan) {
        Table table = TABLE.get();
        Entry entry = table.entries.get(plan.id());
        if (entry != null && entry.workflow() == plan) {
            return entry.budget();
        }
        // Direct runs can supply their own declaration, including one with the id of an installed plan.
        return new WorkflowBudget(table.entries::get).estimate(plan);
    }

    private static void describeWaiting(ToolPolicy policy, JsonObject attributes) {
        attributes.addProperty("timeoutMillis", policy.timeoutMillis());
        attributes.addProperty("waitLimitSeconds", 1L + (policy.timeoutMillis() - 1L) / 1_000L);
        attributes.addProperty("cancelable", policy.cancelable());
    }

    static void publishWorkflow(CapabilityDescriptor descriptor, WorkflowTool tool) {
        add(new Entry(descriptor, null, tool, tool.basePolicy(), null));
    }

    /**
     * The schema a consumer sees, with the strictness the validator applies made explicit.
     *
     * <p>{@link com.rheinmetal.tianshu.api.tool.ToolArgumentValidator} refuses undeclared fields unless a schema opts
     * out with {@code additionalProperties: true}. Publishing the same rule here keeps the document a model reads and
     * the check the call really performs from telling two different stories — the mismatch that let an undeclared
     * argument pass silently for as long as nobody looked.</p>
     */
    private static JsonObject strictSchema(JsonObject schema) {
        JsonObject copy = schema.deepCopy();
        if (!copy.has("properties") || copy.has("additionalProperties")) {
            return copy;
        }
        JsonElement type = copy.get("type");
        if (type != null && type.isJsonPrimitive() && !"object".equals(type.getAsString())) {
            return copy;
        }
        copy.addProperty("additionalProperties", false);
        return copy;
    }

    /** Kernel use: keeps the mirrored tool's enabled flag in step with {@link TianshuTools}. */
    public static void setToolEnabled(ToolId id, boolean enabled) {
        setToolEnabled(id, null, enabled);
    }

    public static void setToolEnabled(TianshuTool<?, ?> expected, boolean enabled) {
        setToolEnabled(expected.id(), expected, enabled);
    }

    private static void setToolEnabled(ToolId id, TianshuTool<?, ?> expected, boolean enabled) {
        CapabilityId capabilityId = CapabilityId.parse(id.toString());
        while (true) {
            Table current = TABLE.get();
            Entry entry = current.entries.get(capabilityId);
            if (entry == null || entry.tool() == null || (expected != null && entry.tool() != expected)) {
                return;
            }
            JsonObject attributes = entry.descriptor().attributes();
            if (attributes.has("enabled") && attributes.get("enabled").getAsBoolean() == enabled) {
                return;
            }
            attributes.addProperty("enabled", enabled);
            CapabilityDescriptor updated = entry.descriptor().withAttributes(attributes);
            Table next = current.with(new Entry(updated, entry.handler(), entry.tool(), entry.policy(), entry.budget()));
            if (TABLE.compareAndSet(current, next)) {
                notifyListeners(CapabilityChange.Action.UPDATED, updated);
                return;
            }
        }
    }

    /** Tests only. */
    public static void clear() {
        Table removed;
        Table empty;
        do {
            removed = TABLE.get();
            empty = removed.cleared();
        } while (!TABLE.compareAndSet(removed, empty));
        // The table is empty before anyone is told about it: a listener that consults the registry while handling
        // REMOVED used to find the very entry it was being told had gone.
        for (CapabilityDescriptor descriptor : removed.descriptors) {
            notifyListeners(CapabilityChange.Action.REMOVED, descriptor);
        }
    }

    private static boolean remove(CapabilityId id, TianshuTool<?, ?> expected, boolean toolOnly) {
        Table current;
        Table next;
        Entry entry;
        do {
            current = TABLE.get();
            entry = current.entries.get(id);
            if (entry == null || (toolOnly && entry.tool() == null) || (expected != null && entry.tool() != expected)) {
                return false;
            }
            next = current.without(id);
        } while (!TABLE.compareAndSet(current, next));
        notifyListeners(CapabilityChange.Action.REMOVED, entry.descriptor());
        notifyWorkflowChanges(current, next);
        return true;
    }

    private static void notifyWorkflowChanges(Table before, Table after) {
        if (LISTENERS.isEmpty()) {
            return;
        }
        for (var row : after.descriptors) {
            Entry previous = before.entries.get(row.id());
            if (previous != null && previous.budget() != null && previous.descriptor() != row
                    && previous.timeoutMillis() != after.entries.get(row.id()).timeoutMillis()) {
                notifyListeners(CapabilityChange.Action.UPDATED, row);
            }
        }
    }

    private static void notifyListeners(CapabilityChange.Action action, CapabilityDescriptor descriptor) {
        for (CapabilityChange.Listener listener : LISTENERS) {
            try {
                listener.onChange(new CapabilityChange(action, descriptor));
            } catch (RuntimeException ignored) {
                // A consumer's bug must not break registration for everyone else.
            }
        }
    }

    private static long timeoutOf(CapabilityDescriptor descriptor) {
        JsonObject attributes = descriptor.attributes();
        JsonElement value = attributes.get("timeoutMillis");
        if (value == null) {
            return DEFAULT_TIMEOUT_MILLIS;
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                long millis = value.getAsBigDecimal().longValueExact();
                if (millis > 0) {
                    return millis;
                }
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw new IllegalArgumentException("invalid timeoutMillis on " + descriptor.id(), invalid);
            }
        }
        throw new IllegalArgumentException("timeoutMillis must be a positive integer on " + descriptor.id());
    }

    private static JsonObject failureOf(Throwable failure) {
        return TianshuTools.failureEnvelope(failure);
    }

    private static JsonObject error(String code, String message) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", false);
        envelope.addProperty("code", code);
        envelope.addProperty("message", message == null ? code : message);
        return envelope;
    }
}
