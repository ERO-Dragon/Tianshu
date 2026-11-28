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
        Map<String, WorkflowValue> update) {

    public WorkflowStep {
        Objects.requireNonNull(capability, "capability");
        name = name == null ? "" : name.trim();
        args = ordered(args);
        update = ordered(update);
    }

    /** A step with no arguments, for the common "just run it" case. */
    public static WorkflowStep of(CapabilityId capability) {
        return new WorkflowStep("", capability, Map.of(), Map.of());
    }

    /** A step with no arguments, for the common "just run it" case. */
    public static WorkflowStep of(String capability) {
        return of(CapabilityId.parse(capability));
    }

    /** A step with no arguments under a name other steps can refer to. */
    public static WorkflowStep of(String name, String capability) {
        return new WorkflowStep(name, CapabilityId.parse(capability), Map.of(), Map.of());
    }

    /** A step written the short way: a constant argument list. */
    public WorkflowStep(CapabilityId capability, JsonObject args) {
        this("", capability, constants(args), Map.of());
    }

    public WorkflowStep withName(String nodeName) {
        return new WorkflowStep(nodeName, capability, args, update);
    }

    public WorkflowStep withArg(String key, WorkflowValue value) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(args);
        next.put(key, value);
        return new WorkflowStep(name, capability, next, update);
    }

    public WorkflowStep withArg(String key, Object literal) {
        return withArg(key, new WorkflowValue.Literal(literalOf(literal)));
    }

    public WorkflowStep withArgs(JsonObject values) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(args);
        constants(values).forEach(next::put);
        return new WorkflowStep(name, capability, next, update);
    }

    public WorkflowStep withUpdate(String local, WorkflowValue value) {
        Map<String, WorkflowValue> next = new LinkedHashMap<>(update);
        next.put(local, value);
        return new WorkflowStep(name, capability, args, next);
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