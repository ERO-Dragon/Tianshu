package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Where one node argument comes from.
 *
 * <p>A workflow argument is either a constant written into the declaration or a reference to something the run has:
 * {@code {"$input":"ore"}}, {@code {"$node":"scan","$field":"target"}} or {@code {"$local":"harvested"}}. The reference
 * form is deliberately a <em>value</em> and not a string to be interpolated: a template language would arrive next
 * (arithmetic, functions, conditionals) and with it a parser, a type system and no tooling. Arithmetic belongs in a
 * capability, which is callable, testable and published like anything else.</p>
 *
 * <p>The {@code $} prefix is what tells a reference from a literal object: a real argument is free to be
 * {@code {"facing":"north"}}, while any object that carries a {@code $}-key must be one of the three shapes here.
 * Parsing is strict, so a misspelled key is a declaration error at install time rather than a literal that silently
 * travels to the game.</p>
 */
public sealed interface WorkflowValue {

    /** The value itself, copied so a caller cannot mutate the declaration through it. */
    record Literal(JsonElement value) implements WorkflowValue {
        public Literal {
            Objects.requireNonNull(value, "value");
            value = value.deepCopy();
        }

        public JsonElement value() {
            return value.deepCopy();
        }
    }

    /** A public input of this workflow, by name. */
    record FromInput(String input) implements WorkflowValue {
        public FromInput {
            Objects.requireNonNull(input, "input");
        }
    }

    /**
     * A path into an earlier node's result: a field, or a field then an index then a field.
     *
     * <p>The node is named and not indexed so a plan stays readable and survives reordering. The path exists because
     * the interesting data is rarely at the top level — a scan answers with a list of hits, and a mining plan wants the
     * first hit's coordinates. A numeric segment indexes a list; everything else is a key.</p>
     */
    record FromNode(String node, List<String> path) implements WorkflowValue {
        public FromNode {
            Objects.requireNonNull(node, "node");
            path = path == null ? List.of() : List.copyOf(path);
            if (path.isEmpty()) {
                throw new IllegalArgumentException("a $node reference needs a $field");
            }
        }
    }

    /** A whole local or a path into a value written by a node update or an event transition. */
    record FromLocal(String local, List<String> path) implements WorkflowValue {
        public FromLocal {
            Objects.requireNonNull(local, "local");
            path = path == null ? List.of() : List.copyOf(path);
        }

        public FromLocal(String local) {
            this(local, List.of());
        }
    }

    static WorkflowValue constant(JsonElement value) {
        return new Literal(value);
    }

    static WorkflowValue constant(String value) {
        return new Literal(new com.google.gson.JsonPrimitive(value));
    }

    static WorkflowValue constant(Number value) {
        return new Literal(new com.google.gson.JsonPrimitive(value));
    }

    static WorkflowValue constant(boolean value) {
        return new Literal(new com.google.gson.JsonPrimitive(value));
    }

    /** A reference to a public input. */
    static WorkflowValue input(String name) {
        return new FromInput(name);
    }

    /** A field of {@code node}'s result. */
    static WorkflowValue nodeField(String node, String field) {
        return new FromNode(node, java.util.List.of(field));
    }

    /** A path into a node's result, one segment at a time. */
    static WorkflowValue nodePath(String node, String... segments) {
        return new FromNode(node, java.util.List.of(segments));
    }

    /** A value read out of local state. */
    static WorkflowValue local(String name) {
        return new FromLocal(name);
    }

    /** A path into a local, using the same field names and array indexes as a node result. */
    static WorkflowValue localPath(String name, String... segments) {
        return new FromLocal(name, List.of(segments));
    }

    /**
     * Reads one argument as written in a declaration.
     *
     * @throws IllegalArgumentException when the object looks like a reference but is not one of the three shapes
     */
    static WorkflowValue parse(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return new Literal(element == null ? com.google.gson.JsonNull.INSTANCE : element);
        }
        JsonObject object = element.getAsJsonObject();
        boolean reference = object.keySet().stream().anyMatch(key -> key.startsWith("$"));
        if (!reference) {
            return new Literal(object);
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!entry.getKey().startsWith("$")) {
                throw new IllegalArgumentException("a workflow reference cannot mix $ keys with literal keys ("
                        + object.keySet() + ")");
            }
        }
        if (object.has("$input")) {
            requireOnly(object, "$input");
            return new FromInput(text(object, "$input"));
        }
        if (object.has("$node")) {
            requireOnly(object, "$node", "$field");
            if (!object.has("$field")) {
                throw new IllegalArgumentException("a $node reference needs a $field: {\"$node\":\"scan\","
                        + "\"$field\":\"target\"}");
            }
            return new FromNode(text(object, "$node"), pathOf(object.get("$field")));
        }
        if (object.has("$local")) {
            requireOnly(object, "$local", "$field");
            return new FromLocal(text(object, "$local"), object.has("$field") ? pathOf(object.get("$field")) : List.of());
        }
        throw new IllegalArgumentException("unknown workflow reference " + object.keySet()
                + ": use $input, $node+$field or $local");
    }

    /** The input name this value reads, or null. */
    default String inputName() {
        return this instanceof FromInput from ? from.input() : null;
    }

    /** The node this value reads, or null. */
    default String nodeName() {
        return this instanceof FromNode from ? from.node() : null;
    }

    /** The local this value reads, or null. */
    default String localName() {
        return this instanceof FromLocal from ? from.local() : null;
    }

    private static void requireOnly(JsonObject object, String... allowed) {
        for (String key : object.keySet()) {
            if (!java.util.List.of(allowed).contains(key)) {
                throw new IllegalArgumentException("workflow reference " + object.keySet()
                        + " carries " + key + ", which does not belong with " + java.util.List.of(allowed));
            }
        }
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) {
            throw new IllegalArgumentException("workflow reference " + key + " needs a name, not " + value);
        }
        return value.getAsString();
    }

    /** A field written as one name, or as the steps into a nested result. */
    private static java.util.List<String> pathOf(JsonElement field) {
        if (field.isJsonPrimitive() && field.getAsJsonPrimitive().isString()) {
            return java.util.List.of(field.getAsString());
        }
        if (field.isJsonArray() && !field.getAsJsonArray().isEmpty()) {
            java.util.List<String> path = new java.util.ArrayList<>();
            for (JsonElement step : field.getAsJsonArray()) {
                if (!step.isJsonPrimitive() || (!step.getAsJsonPrimitive().isString()
                        && !step.getAsJsonPrimitive().isNumber())) {
                    throw new IllegalArgumentException("a $field path takes names and list indexes, not " + step);
                }
                path.add(step.getAsString());
            }
            return java.util.List.copyOf(path);
        }
        throw new IllegalArgumentException("a $field takes a name or a list of steps, not " + field);
    }
}
