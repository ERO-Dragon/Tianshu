package com.rheinmetal.tianshu.dubhe.agent.skill.capability;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.agent.AgentSession;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillBudget;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillSpec;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 能力面的两条信封工具：先读说明，再照说明调（G91）。
 *
 * <p>能力本身不进工具目录——目录里永远只有这两条，能力有多少个都不涨。说明走舟楫的文档阅读器
 * （{@code minecraft:capability.read}）：不给 id 列出当前可见的能力，给 id 读那一条。可见性由**订阅**决定，
 * 这里不另设名单——同一份订阅既管工具列表也管文档阅读，两处不会打架。</p>
 */
public final class DubheCapabilityTools {

    public static final String READ_ID = "read";
    public static final String CALL_ID = "call";

    /** 舟楫自带的能力阅读器；它对模组常驻可见，不看订阅。 */
    static final ToolId READER = ToolId.parse("minecraft:capability.read");

    private DubheCapabilityTools() {
    }

    public static List<DubheSkill> skills(Supplier<ToolCaller> caller) {
        return List.of(read(caller), call(caller));
    }

    static DubheSkill read(Supplier<ToolCaller> caller) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("id", property("string", "能力 id；不给就列出当前可见的能力"));
        properties.add("page", property("integer", "长文档的页码，从 1 开始"));
        schema.add("properties", properties);

        DubheSkillSpec spec = DubheSkillSpec.builder(READ_ID, "查能力：不给 id 列清单，给 id 读它的调用说明")
                .inputSchema(schema)
                .budget(DubheSkillBudget.of(20_000L))
                .build();
        return new DubheSkill(spec, (context, args) -> forward(caller, READER, args));
    }

    static DubheSkill call(Supplier<ToolCaller> caller) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("id", property("string", "能力 id，必须带命名空间，例如 minecraft:container.inspect"));
        properties.add("args", property("object", "照那条能力的说明填；没有参数就省略"));
        schema.add("properties", properties);
        schema.add("required", stringArray("id"));

        DubheSkillSpec spec = DubheSkillSpec.builder(CALL_ID, "执行一个能力；参数照 read 回来的说明抄")
                .inputSchema(schema)
                .budget(DubheSkillBudget.of(60_000L))
                .build();
        return new DubheSkill(spec, (context, args) -> forward(caller, target(args), argumentObject(args)));
    }

    private static ToolId target(JsonObject args) {
        String id = text(args, "id");
        try {
            return ToolId.parse(id);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static JsonObject argumentObject(JsonObject args) {
        JsonElement given = args == null ? null : args.get("args");
        if (given == null || given.isJsonNull()) {
            return new JsonObject();
        }
        if (given.isJsonObject()) {
            return given.getAsJsonObject();
        }
        if (given.isJsonPrimitive() && given.getAsJsonPrimitive().isString()) {
            // 模型偶尔把 args 写成一段 JSON 文本；解析得开就当对象用，解析不开交给调用方报错。
            try {
                JsonElement parsed = JsonParser.parseString(given.getAsString());
                return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
            } catch (RuntimeException ignored) {
                return new JsonObject();
            }
        }
        return new JsonObject();
    }

    private static CompletableFuture<JsonObject> forward(
            Supplier<ToolCaller> caller, ToolId id, JsonObject args) {
        if (id == null) {
            return CompletableFuture.completedFuture(failed("BAD_ID", "能力 id 必须写成 命名空间:名字"));
        }
        try {
            AgentSession session = AgentSession.client(caller.get());
            return session.call(id, args);
        } catch (RuntimeException rejected) {
            return CompletableFuture.completedFuture(failed("CALL_FAILED", rejected.getMessage()));
        }
    }

    private static String text(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return "";
        }
        return args.get(key).getAsString().trim();
    }

    private static JsonObject property(String type, String description) {
        JsonObject property = new JsonObject();
        property.addProperty("type", type);
        property.addProperty("description", description);
        return property;
    }

    private static JsonArray stringArray(String... values) {
        JsonArray array = new JsonArray();
        for (String value : values) {
            array.add(value);
        }
        return array;
    }

    private static JsonObject failed(String reason, String message) {
        JsonObject failed = new JsonObject();
        failed.addProperty("outcome", "FAILED");
        failed.addProperty("reason", reason);
        if (message != null && !message.isBlank()) {
            failed.addProperty("block", message);
        }
        return failed;
    }
}