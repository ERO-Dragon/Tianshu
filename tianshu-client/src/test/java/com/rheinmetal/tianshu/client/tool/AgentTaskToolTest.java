package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.agent.AgentTaskRegistry;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentTaskToolTest {

    private static final ToolId START = ToolId.of("minecraft", "task.start");
    private static final ToolId TARGET = ToolId.of("test", "agent_task_target");

    @BeforeEach
    void registerTools() {
        ClientTools.register();
        TianshuTools.registerBuiltin(new ImmediateTool());
    }

    @AfterEach
    void cleanTools() {
        AgentTaskRegistry.clearForTests();
        TianshuTools.unregister(TARGET);
        ClientTools.unregisterForTests();
        TianshuTools.clearRateLimits();
    }

    @Test
    void startingATaskExplainsHowItsCompletionWillBeDelivered() throws Exception {
        JsonObject envelope = TianshuTools.callJson(START,
                        JsonParser.parseString("""
                                {"tool":"test:agent_task_target","args":{}}
                                """),
                        ToolCaller.agent(false), ToolSide.CLIENT)
                .get(2, TimeUnit.SECONDS);

        assertTrue(envelope.get("ok").getAsBoolean());
        assertEquals("caller_query",
                envelope.getAsJsonObject("result").get("completionDelivery").getAsString());
    }

    private static final class ImmediateTool implements TianshuTool<JsonObject, JsonObject> {

        @Override
        public ToolId id() {
            return TARGET;
        }

        @Override
        public ToolCategory category() {
            return ToolCategory.LOCAL;
        }

        @Override
        public String description() {
            return "Returns immediately for the task-start contract test.";
        }

        @Override
        public Type argsType() {
            return JsonObject.class;
        }

        @Override
        public Type resultType() {
            return JsonObject.class;
        }

        @Override
        public CompletableFuture<JsonObject> invoke(ToolContext context, JsonObject args) {
            return CompletableFuture.completedFuture(new JsonObject());
        }
    }
}
