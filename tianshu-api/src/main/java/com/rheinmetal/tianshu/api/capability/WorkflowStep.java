package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One node of a published workflow: what to call, with which arguments, and what to write into local state afterwards.
 *
 * <p>The node carries a <strong>name</strong> because data binding has to be able to say "the field of the node that
 * scanned" — an index would break the moment a step is inserted, while a name survives reordering and is what an error
 * message can print. A name is optional to write: a step that nobody refers to gets {@code step1}, {@code step2}… in
 * declaration order.</p>
 *
 * <p>{@code update} is the only way a value survives into a later round: reading a node result directly after a jump
 * would read the previous scan, so a plan that loops writes what it means to keep. The update runs immediately after
 * the node's own result is recorded, in this run's local state.</p>
 */
public record WorkflowStep(
        String name,
        CapabilityId capability,
        Map<String, WorkflowValue> args,
        Map<String, WorkflowValue> update,
        List<WorkflowRoute> routes,
        WorkflowCondition guard,
        String skipTo,
        int timeoutSeconds,
        NodeWatch watch,
        int expectedSeconds) {

    public WorkflowStep {
        Objects.requireNonNull(capability, "capability");
        name = name == null ? "" : name.trim();
        args = ordered(args);
        update = ordered(update);
        routes = routes == null ? List.of() : List.copyOf(routes);
        guard = guard == null ? WorkflowCondition.always() : guard;
        skipTo = skipTo == null ? "" : skipTo.trim();
        if (timeoutSeconds < 0) {
            throw new IllegalArgumentException("node '" + name + "' declares a negative timeout");
        }
        if (expectedSeconds < 0) {
            throw new IllegalArgumentException("node '" + name + "' declares a negative cost");
        }
    }

    /** The nine-field form: a step whose author did not say how long it should take. */
    public WorkflowStep(String name, CapabilityId capability, Map<String, WorkflowValue> args,
                        Map<String, WorkflowValue> update, List<WorkflowRoute> routes, WorkflowCondition guard,
                        String skipTo, int timeoutSeconds, NodeWatch watch) {
        this(name, capability, args, update, routes, guard, skipTo, timeoutSeconds, watch, 0);
    }

    /** A step with no arguments, for the common "just run it" case. */
    public static WorkflowStep of(CapabilityId capability) {
        return new WorkflowStep("", capability, Map.of(), Map.of(), List.of(), WorkflowCondition.always(), "", 0, null);
    }

    /** A step with no arguments, for the common "just run it" case. */
    public static WorkflowStep of(String capability) {
        return of(CapabilityId.parse(capability));
    }

    /** A step with no arguments under a name other steps can refer to. */
    public static WorkflowStep of(String name, String capability) {
        return new WorkflowStep(name, CapabilityId.parse(capability), Map.of(), Map.of(), List.of(), WorkflowCondition.always(), "", 0, null);
    }

    /** A step written the short way: a constant argument list. */
    public WorkflowStep(CapabilityId capability, JsonObject args) {
        this("", capability, constants(args), Map.of(), List.of(), WorkflowCondition.always(), "", 0, null);
    }

    public WorkflowStep withName(String nodeName) {
        return new WorkflowStep(nodeName, capability, args, update, routes, guard, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    public WorkflowStep withArg(String key, WorkflowValue value) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(args);
        next.put(key, value);
        return new WorkflowStep(name, capability, next, update, routes, guard, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    public WorkflowStep withArg(String key, Object literal) {
        return withArg(key, new WorkflowValue.Literal(literalOf(literal)));
    }

    public WorkflowStep withArgs(JsonObject values) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(args);
        constants(values).forEach(next::put);
        return new WorkflowStep(name, capability, next, update, routes, guard, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    /**
     * How long this node should take, as its author expects it.
     *
     * <p>An estimate, not a limit: it is what lets the runtime refuse a step that cannot fit in the remaining time
     * <em>before</em> spending that time on it. Without it the only honest thing a runtime can do is wait out its
     * whole budget and then say the run ran out of time.</p>
     */
    public WorkflowStep costing(int seconds) {
        return new WorkflowStep(name, capability, args, update, routes, guard, skipTo, timeoutSeconds, watch, seconds);
    }

    /** Adds one route; the order they are added in is the priority they are tried in. */
    public WorkflowStep withRoute(WorkflowRoute route) {
        List<WorkflowRoute> next = new java.util.ArrayList<>(routes);
        next.add(route);
        return new WorkflowStep(name, capability, args, update, next, guard, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    /** Jumps to {@code to} when {@code condition} holds, before the fallback. */
    public WorkflowStep withRoute(String to, WorkflowCondition condition) {
        return withRoute(WorkflowRoute.when(to, condition));
    }

    /** The fallback route: nothing after it needs a condition. */
    public WorkflowStep thenGoTo(String to) {
        return withRoute(WorkflowRoute.always(to));
    }

    /** Ends the run after this node. */
    public WorkflowStep thenEnd() {
        return withRoute(WorkflowRoute.end());
    }

    /**
     * Guards the node with a condition checked before it is dispatched, and a place to go when it does not hold.
     *
     * <p>This is the "look before you act" half of interruption: a plan that checks the world at the node boundary
     * needs no event subscription, and a mining loop that starts with "is the inventory full" is exactly this shape.</p>
     */
    public WorkflowStep guardedBy(WorkflowCondition condition, String skipTo) {
        return new WorkflowStep(name, capability, args, update, routes, condition, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    /**
     * Watches the world while this node runs, and leaves for {@code skipTo} when the watch fires.
     *
     * <p>The destination is the node's {@code skipTo}, the same one its guard uses: one answer to "where do we go when
     * we leave this node early", whoever asked for it.</p>
     */
    public WorkflowStep watchedBy(NodeWatch watched) {
        return new WorkflowStep(name, capability, args, update, routes, guard, skipTo, timeoutSeconds, watched, expectedSeconds);
    }

    /** True when this node is watched while it runs. */
    public boolean watched() {
        return watch != null;
    }

    /** The node may take at most this long; zero means "whatever the action itself allows". */
    public WorkflowStep withTimeout(int seconds) {
        return new WorkflowStep(name, capability, args, update, routes, guard, skipTo, seconds, watch, expectedSeconds);
    }

    /** True when this node is checked before it runs. */
    public boolean guarded() {
        return !(guard instanceof WorkflowCondition.Always);
    }

    /** True when this node declares its own successors rather than relying on declaration order. */
    public boolean routed() {
        return !routes.isEmpty();
    }

    public WorkflowStep withUpdate(String local, WorkflowValue value) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(update);
        next.put(local, value);
        return new WorkflowStep(name, capability, args, next, routes, guard, skipTo, timeoutSeconds, watch, expectedSeconds);
    }

    /** Every node this step reads a field from. */
    public List<String> readsNodes() {
        return args.values().stream().map(WorkflowValue::nodeName).filter(Objects::nonNull).distinct().toList();
    }

    /** Every public input this step reads. */
    public List<String> readsInputs() {
        return args.values().stream().map(WorkflowValue::inputName).filter(Objects::nonNull).distinct().toList();
    }

    /** Every local this step reads. */
    public List<String> readsLocals() {
        return args.values().stream().map(WorkflowValue::localName).filter(Objects::nonNull).distinct().toList();
    }

    private static Map<String, WorkflowValue> ordered(Map<String, WorkflowValue> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static Map<String, WorkflowValue> constants(JsonObject values) {
        Map<String, WorkflowValue> parsed = new LinkedHashMap<>();
        if (values == null) {
            return parsed;
        }
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            parsed.put(entry.getKey(), WorkflowValue.parse(entry.getValue()));
        }
        return parsed;
    }

    private static JsonElement literalOf(Object value) {
        if (value instanceof JsonElement json) {
            return json;
        }
        if (value instanceof Number number) {
            return new com.google.gson.JsonPrimitive(number);
        }
        if (value instanceof Boolean flag) {
            return new com.google.gson.JsonPrimitive(flag);
        }
        if (value == null) {
            return com.google.gson.JsonNull.INSTANCE;
        }
        return new com.google.gson.JsonPrimitive(String.valueOf(value));
    }
}