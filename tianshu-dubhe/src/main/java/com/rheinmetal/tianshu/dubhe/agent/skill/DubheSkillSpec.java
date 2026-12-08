package com.rheinmetal.tianshu.dubhe.agent.skill;

import com.google.gson.JsonObject;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What the agent reads before deciding whether to call a skill (G45).
 *
 * <p>A spec is data: the agent's directory is built from these fields, and adding a skill never changes the loop.
 * The description is written for the agent (what it can do), never for the player.</p>
 *
 * <p>Only what the loop actually reads lives here. Tier, visibility and retry used to be fields too, but nothing
 * consulted them: the tier that governs a call is the caller's ({@link com.rheinmetal.tianshu.api.tool.ToolCaller}),
 * a skill is never published (G66), and a failure ends the task rather than being retried behind the model's back.
 * A declaration nobody reads is worse than no declaration — it promises behaviour the runtime does not have.</p>
 *
 * @param id          stable identifier, lowercase, used in diagnostics and {@code skillsUsed}
 * @param description one sentence for the agent directory
 * @param inputSchema JSON Schema for the arguments the agent fills in
 * @param budget      per-invocation ceiling; the only mandatory field, because a skill without one is a bug
 */
public record DubheSkillSpec(
        String id,
        String description,
        JsonObject inputSchema,
        DubheSkillBudget budget
) {

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9._-]{0,63}");
    private static final int MAX_DESCRIPTION = 200;

    public DubheSkillSpec {
        id = id == null ? "" : id.trim();
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("skill id must match " + ID.pattern() + ": " + id);
        }
        description = description == null ? "" : description.trim();
        if (description.isEmpty()) {
            throw new IllegalArgumentException("skill " + id + " needs a description for the agent directory");
        }
        if (description.length() > MAX_DESCRIPTION) {
            throw new IllegalArgumentException(
                    "skill " + id + " description exceeds " + MAX_DESCRIPTION + " characters");
        }
        inputSchema = inputSchema == null ? emptySchema() : inputSchema.deepCopy();
        budget = Objects.requireNonNull(budget, "budget");
    }

    public static JsonObject emptySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        return schema;
    }

    /**
     * 归属的命名空间：id 第一个点之前那一段，没有点就是空（G76）。
     *
     * <p>多技能归组用**命名空间**而不是另建一层集合：`diplomacy.bargain` 与 `diplomacy.threat` 同属
     * `diplomacy`，看 id 就知道归哪一组，不需要第二张表去维护成员关系。完整 id 仍是唯一键——
     * 组只是读法，不是容器。</p>
     */
    public String namespace() {
        int dot = id.indexOf('.');
        return dot <= 0 ? "" : id.substring(0, dot);
    }

    public static Builder builder(String id, String description) {
        return new Builder(id, description);
    }

    /** Fluent construction; only {@code budget} has no default, because a skill without a ceiling is a bug. */
    public static final class Builder {

        private final String id;
        private final String description;
        private JsonObject inputSchema;
        private DubheSkillBudget budget;

        private Builder(String id, String description) {
            this.id = id;
            this.description = description;
        }

        public Builder inputSchema(JsonObject value) {
            this.inputSchema = value;
            return this;
        }

        public Builder budget(DubheSkillBudget value) {
            this.budget = value;
            return this;
        }

        public DubheSkillSpec build() {
            return new DubheSkillSpec(id, description, inputSchema, budget);
        }
    }
}