package com.rheinmetal.tianshu.api.tool;

import com.google.gson.JsonObject;

import java.util.Objects;

/**
 * The catalogue entry the conversation agent reads before calling a tool.
 *
 * <p>{@code argsSchema} is the JSON Schema of the argument object when the tool supplies one; the agent can still
 * use a tool without it (the description carries the shape), but a schema makes the call far more reliable.</p>
 *
 * @param timeoutMillis the policy's exact wait limit for one call
 * @param cancelable whether the tool supports stopping in-flight work
 */
public record ToolSpec(
        ToolId id,
        ToolCategory category,
        String description,
        JsonObject argsSchema,
        boolean enabled,
        long timeoutMillis,
        boolean cancelable
) {

    /** Existing catalogue producers get the default wait and make no cancellation promise. */
    public ToolSpec(ToolId id, ToolCategory category, String description, JsonObject argsSchema, boolean enabled) {
        this(id, category, description, argsSchema, enabled, ToolPolicy.DEFAULT_TIMEOUT_MILLIS, false);
    }

    public ToolSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(description, "description");
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        // Copied, not shared: the schema object belongs to the tool, and a consumer that edits the catalogue entry it
        // was handed would otherwise be editing the registered tool's schema.
        argsSchema = argsSchema == null ? null : argsSchema.deepCopy();
    }
}
