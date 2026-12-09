package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;

import java.util.List;

/**
 * Chat 唯一的工具：把一件事交给执行层，并点名交给哪本说明书（G96）。
 *
 * <p>为什么是工具而不是文本标签：标签要自己解析、流式时还要把半截标记从语音里摘掉、玩家输入里也得剥。
 * 一个机制能替掉三个机制时，就应该替掉——工具调用本来就是协议的一部分，标签是我们自己发明的方言。</p>
 *
 * <p>为什么专席由 Chat 点名：它看得到整段对话，比一个只看一句话的小分类器更清楚玩家要什么，而且少一次
 * 模型调用。点错了还有转交兜底（G84）。</p>
 */
public final class DubheDelegationTool {

    /** 工具名：模型在 toolCalls 里回的就是它。 */
    public static final String NAME = "delegate";

    /** 目标太长说明这根本不是一件事，而是把整段对话塞进来；截断而不是拒绝，避免整轮作废。 */
    private static final int MAX_GOAL_CHARS = 400;

    private DubheDelegationTool() {
    }

    /** 一本可交付的说明书：id 进枚举，description 进工具描述，两者都由已加载的技能包给出。 */
    public record Target(String id, String description) {
        public Target {
            id = id == null ? "" : id.trim();
            description = description == null ? "" : description.trim();
        }
    }

    /** 模型这次点名了什么：目标非空才算一次委托。 */
    public record Call(String goal, String specialist) {
        public Call {
            goal = goal == null ? "" : goal.trim();
            specialist = specialist == null ? "" : specialist.trim();
        }
    }

    public static LLMToolSpecPayload spec(List<Target> targets) {
        List<Target> known = targets == null ? List.of() : List.copyOf(targets);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("goal", property("string", "要办的那件事，一句话，用玩家自己的说法"));
        properties.add("specialist", specialistProperty(known));
        schema.add("properties", properties);
        JsonArray required = new JsonArray();
        required.add("goal");
        required.add("specialist");
        schema.add("required", required);
        return new LLMToolSpecPayload(NAME, describe(known), schema.toString());
    }

    /** 读一条终值里的委托；没有委托就是 null（这一轮只是说话）。 */
    public static Call read(LLMPromptResultPayload payload) {
        if (payload == null || !payload.isCompleted()) {
            return null;
        }
        for (LLMToolCallPayload call : payload.toolCalls()) {
            if (call == null || !NAME.equals(call.name())) {
                continue;
            }
            JsonObject arguments = arguments(call.argumentsJson());
            String goal = text(arguments, "goal");
            if (goal.isEmpty()) {
                continue;
            }
            if (goal.length() > MAX_GOAL_CHARS) {
                goal = goal.substring(0, MAX_GOAL_CHARS);
            }
            return new Call(goal, text(arguments, "specialist"));
        }
        return null;
    }

    private static String describe(List<Target> targets) {
        StringBuilder description = new StringBuilder("把一件事交给执行层去办。");
        if (!targets.isEmpty()) {
            description.append("specialist 选一本说明书：");
            for (int index = 0; index < targets.size(); index++) {
                Target target = targets.get(index);
                if (index > 0) {
                    description.append("；");
                }
                description.append(target.id()).append('（').append(target.description()).append('）');
            }
            description.append("。");
        }
        description.append("只在真的要动手时调用；随口聊两句不要调用。");
        return description.toString();
    }

    private static JsonObject specialistProperty(List<Target> targets) {
        JsonObject property = property("string", "交给哪本说明书；从枚举里选一个");
        JsonArray values = new JsonArray();
        targets.forEach(target -> values.add(target.id()));
        property.add("enum", values);
        return property;
    }

    private static JsonObject arguments(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new JsonObject();
        }
        try {
            return JsonParser.parseString(argumentsJson).getAsJsonObject();
        } catch (RuntimeException malformed) {
            return new JsonObject();
        }
    }

    private static String text(JsonObject body, String key) {
        if (body == null || !body.has(key) || body.get(key).isJsonNull()) {
            return "";
        }
        return body.get(key).getAsString().trim();
    }

    private static JsonObject property(String type, String description) {
        JsonObject property = new JsonObject();
        property.addProperty("type", type);
        property.addProperty("description", description);
        return property;
    }
}