package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.List;
import java.util.Objects;

/**
 * One public input of a published workflow.
 *
 * <p>The declaration is the only place an input is written down: the same record produces the tool's argument schema
 * (what the model reads), the check applied before the first step is dispatched, and the value a node binds when it
 * asks for {@code {"$input":"ore"}}. Three copies of "what does this workflow accept" is how a schema and its runtime
 * end up disagreeing, so there is one.</p>
 *
 * <p>Values are coerced, not guessed: a number arriving as {@code "8"} is accepted because models quote numbers, while
 * {@code "eight"} is refused with the input's name. A default makes an input optional by definition, and the two
 * cannot both be declared.</p>
 */
public record WorkflowInput(
        String name,
        Type type,
        boolean required,
        JsonElement defaultValue,
        List<String> allowed,
        String description) {

    /** The shapes a public input can take. */
    public enum Type {
        TEXT,
        INTEGER,
        NUMBER,
        BOOLEAN,
        JSON;

        String schemaName() {
            return switch (this) {
                case TEXT -> "string";
                case INTEGER -> "integer";
                case NUMBER -> "number";
                case BOOLEAN -> "boolean";
                case JSON -> null;
            };
        }
    }

    public WorkflowInput {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (name.isBlank()) {
            throw new IllegalArgumentException("a workflow input needs a name: nodes refer to it by name");
        }
        if (!name.equals(name.trim())) {
            throw new IllegalArgumentException("workflow input '" + name + "' has surrounding whitespace");
        }
        if (required && defaultValue != null) {
            throw new IllegalArgumentException("workflow input '" + name
                    + "' declares a default, so it is optional: say one or the other");
        }
        allowed = allowed == null ? List.of() : List.copyOf(allowed);
        if (!allowed.isEmpty() && (type == Type.BOOLEAN || type == Type.JSON)) {
            throw new IllegalArgumentException("workflow input '" + name + "' cannot list allowed values for " + type);
        }
        defaultValue = defaultValue == null ? null : coerce(name, type, defaultValue);
        allowed = allowed.stream().map(value -> coerce(name, type, new JsonPrimitive(value)).getAsString()).toList();
        if (!allowed.isEmpty() && defaultValue != null
                && !allowed.contains(defaultValue.getAsString())) {
            throw new IllegalArgumentException("workflow input '" + name + "' has a default that is not one of "
                    + allowed);
        }
        description = description == null ? "" : description;
    }

    public JsonElement defaultValue() {
        return defaultValue == null ? null : defaultValue.deepCopy();
    }

    /** A value the caller has to send. */
    public static WorkflowInput required(String name, Type type, String description) {
        return new WorkflowInput(name, type, true, null, List.of(), description);
    }

    /** A value the caller may leave out, with what the workflow uses instead. */
    public static WorkflowInput optional(String name, Type type, Object fallback, String description) {
        return new WorkflowInput(name, type, false, literal(fallback), List.of(), description);
    }

    /** A value the caller may leave out, chosen from a fixed set. */
    public static WorkflowInput choice(String name, List<String> allowed, String fallback, String description) {
        return new WorkflowInput(name, Type.TEXT, false, fallback == null ? null : new JsonPrimitive(fallback),
                allowed, description);
    }

    /** The schema fragment a tool advertises for this input. */
    public JsonObject schema() {
        JsonObject schema = new JsonObject();
        if (type.schemaName() != null) {
            schema.addProperty("type", type.schemaName());
        }
        if (!description.isBlank()) {
            schema.addProperty("description", description);
        }
        if (type == Type.JSON) {
            schema.addProperty("additionalProperties", true);
        }
        if (!allowed.isEmpty()) {
            JsonArray values = new JsonArray();
            allowed.forEach(option -> values.add(coerce(name, type, new JsonPrimitive(option))));
            schema.add("enum", values);
        }
        if (defaultValue != null) {
            schema.add("default", defaultValue.deepCopy());
        }
        return schema;
    }

    /**
     * The value this input takes for one call: the caller's value, coerced and checked, or the declared default.
     *
     * @throws IllegalArgumentException when a required input is missing, or the value cannot be read as its type
     */
    public JsonElement take(JsonObject args) {
        JsonElement given = args == null ? null : args.get(name);
        if (given == null || given.isJsonNull()) {
            if (defaultValue != null) {
                return defaultValue.deepCopy();
            }
            if (required) {
                throw new IllegalArgumentException("workflow input '" + name + "' is required (" + type + ")");
            }
            return null;
        }
        JsonElement coerced = coerce(name, type, given);
        if (!allowed.isEmpty() && !allowed.contains(coerced.getAsString())) {
            throw new IllegalArgumentException("workflow input '" + name + "' must be one of " + allowed
                    + ", not '" + coerced.getAsString() + "'");
        }
        return coerced;
    }

    private static JsonElement coerce(String name, Type type, JsonElement given) {
        if (type == Type.JSON) {
            return given.deepCopy();
        }
        if (type == Type.TEXT) {
            if (!given.isJsonPrimitive()) {
                throw new IllegalArgumentException("workflow input '" + name + "' must be text, not " + given);
            }
            return new JsonPrimitive(given.getAsString());
        }
        if (type == Type.BOOLEAN) {
            if (given.isJsonPrimitive() && given.getAsJsonPrimitive().isBoolean()) {
                return new JsonPrimitive(given.getAsBoolean());
            }
            if (given.isJsonPrimitive() && given.getAsJsonPrimitive().isString()) {
                String text = given.getAsString().trim();
                if (text.equalsIgnoreCase("true")) {
                    return new JsonPrimitive(true);
                }
                if (text.equalsIgnoreCase("false")) {
                    return new JsonPrimitive(false);
                }
            }
            throw new IllegalArgumentException("workflow input '" + name + "' must be true or false, not " + given);
        }
        if (given.isJsonPrimitive()) {
            try {
                var number = new java.math.BigDecimal(given.getAsString().trim());
                return type == Type.INTEGER ? new JsonPrimitive(number.longValueExact()) : new JsonPrimitive(number);
            } catch (NumberFormatException | ArithmeticException invalid) {
                // Report the same named binding error for numeric strings and JSON numbers.
            }
        }
        throw new IllegalArgumentException("workflow input '" + name + "' must be a "
                + (type == Type.INTEGER ? "whole number" : "number") + ", not " + given);
    }

    /** A default written in Java, in the shape its type expects. */
    private static JsonElement literal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JsonElement json) {
            return json;
        }
        if (value instanceof Number number) {
            return new JsonPrimitive(number);
        }
        if (value instanceof Boolean flag) {
            return new JsonPrimitive(flag);
        }
        return new JsonPrimitive(String.valueOf(value));
    }
}