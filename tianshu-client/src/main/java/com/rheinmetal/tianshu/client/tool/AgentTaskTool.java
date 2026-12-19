package com.rheinmetal.tianshu.client.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.agent.AgentTask;
import com.rheinmetal.tianshu.api.agent.AgentTaskRegistry;
import com.rheinmetal.tianshu.api.agent.AgentTaskResult;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.ToolCategory;
import com.rheinmetal.tianshu.api.tool.ToolContext;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Model-facing controls for tool calls deliberately started as background tasks. */
final class AgentTaskTool implements TianshuTool<AgentTaskTool.Args, JsonObject> {

    enum Operation {
        START("task.start", "Starts a tracked tool call and returns immediately. The platform does not push completion. "
                + "The caller must query minecraft:task.result when ready."),
        LIST("task.list", "Lists this caller's active and retained tool tasks."),
        INSPECT("task.inspect", "Reads the state and elapsed time of one of this caller's tasks."),
        STOP("task.stop", "Requests cooperative stopping of one of this caller's tasks."),
        RESULT("task.result", "Reads the original tool result after a task finishes.");

        private final ToolId id;
        private final String description;

        Operation(String name, String description) {
            this.id = ToolId.of("minecraft", name);
            this.description = description;
        }
    }

    record Args(String tool, JsonObject args, String taskId) {
    }

    private static final Set<ToolId> CONTROL_TOOLS = Set.of(
            Operation.START.id, Operation.LIST.id, Operation.INSPECT.id, Operation.STOP.id, Operation.RESULT.id);

    private final Operation operation;

    private static final List<TianshuTool<?, ?>> ALL = createAll();

    private static List<TianshuTool<?, ?>> createAll() {
        java.util.ArrayList<TianshuTool<?, ?>> tools = new java.util.ArrayList<>();
        for (Operation operation : Operation.values()) {
            tools.add(new AgentTaskTool(operation));
        }
        return List.copyOf(tools);
    }

    private AgentTaskTool(Operation operation) {
        this.operation = operation;
    }

    static List<TianshuTool<?, ?>> all() {
        return ALL;
    }

    @Override
    public ToolId id() {
        return operation.id;
    }

    @Override
    public ToolCategory category() {
        // The selected tool is checked again under its own full policy before it starts.
        return ToolCategory.LOCAL;
    }

    @Override
    public String description() {
        return operation.description;
    }

    @Override
    public Type argsType() {
        return Args.class;
    }

    @Override
    public Type resultType() {
        return JsonObject.class;
    }

    @Override
    public JsonObject argsSchema() {
        JsonObject properties = new JsonObject();
        switch (operation) {
            case START -> {
                properties.add("tool", BodyToolSchemas.text("Registered tool id, such as minecraft:entity.mine"));
                JsonObject nestedArgs = new JsonObject();
                nestedArgs.addProperty("type", "object");
                nestedArgs.addProperty("description", "Arguments matching the selected tool's schema");
                properties.add("args", nestedArgs);
                return BodyToolSchemas.object(properties, "tool", "args");
            }
            case INSPECT, STOP, RESULT -> properties.add("taskId", BodyToolSchemas.text("Task id"));
            case LIST -> {
            }
        }
        return switch (operation) {
            case START -> throw new AssertionError("start schema returned above");
            case LIST -> BodyToolSchemas.object(properties);
            case INSPECT, STOP, RESULT -> BodyToolSchemas.object(properties, "taskId");
        };
    }

    @Override
    public CompletableFuture<JsonObject> invoke(ToolContext context, Args args) {
        try {
            return CompletableFuture.completedFuture(switch (operation) {
                case START -> start(context, args);
                case LIST -> list(context);
                case INSPECT -> inspect(context, taskId(args));
                case STOP -> stop(context, taskId(args));
                case RESULT -> result(context, taskId(args));
            });
        } catch (ToolException failure) {
            return CompletableFuture.failedFuture(failure);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(new ToolException(ToolError.INVALID_ARGS, invalid.getMessage()));
        }
    }

    private static JsonObject start(ToolContext context, Args args) {
        if (args == null || args.tool() == null || args.tool().isBlank() || args.args() == null) {
            throw new ToolException(ToolError.INVALID_ARGS, "task.start requires a tool id and its argument object");
        }
        ToolId target;
        try {
            target = ToolId.parse(args.tool());
        } catch (IllegalArgumentException invalid) {
            throw new ToolException(ToolError.INVALID_ARGS, "task.start requires a namespaced tool id");
        }
        if (CONTROL_TOOLS.contains(target)) {
            throw new ToolException(ToolError.INVALID_ARGS, "task controls cannot be started as nested tasks");
        }
        AgentTask task = AgentTaskRegistry.start(target, args.args(), context.caller(), context.side());
        JsonObject response = taskView(task);
        response.addProperty("completionDelivery", "caller_query");
        return response;
    }

    private static JsonObject list(ToolContext context) {
        JsonObject response = new JsonObject();
        JsonArray tasks = new JsonArray();
        AgentTaskRegistry.list(context.caller(), context.side()).forEach(task -> tasks.add(taskView(task)));
        response.add("tasks", tasks);
        return response;
    }

    private static JsonObject inspect(ToolContext context, String id) {
        return AgentTaskRegistry.inspect(id, context.caller(), context.side())
                .map(task -> {
                    JsonObject response = taskView(task);
                    response.addProperty("found", true);
                    return response;
                })
                .orElseGet(() -> missing(id));
    }

    private static JsonObject stop(ToolContext context, String id) {
        var status = AgentTaskRegistry.stop(id, context.caller(), context.side());
        if (status.isEmpty()) {
            return missing(id);
        }
        JsonObject response = inspect(context, id);
        response.addProperty("stopRequest", status.get().name());
        return response;
    }

    private static JsonObject result(ToolContext context, String id) {
        var task = AgentTaskRegistry.inspect(id, context.caller(), context.side());
        if (task.isEmpty()) {
            return missing(id);
        }
        JsonObject response = taskView(task.get());
        response.addProperty("found", true);
        var completed = AgentTaskRegistry.result(id, context.caller(), context.side());
        if (completed.isPresent()) {
            AgentTaskResult taskResult = completed.get();
            response.add("result", taskResult.envelope());
            JsonElement ok = taskResult.envelope().get("ok");
            if (ok != null && ok.isJsonPrimitive() && ok.getAsJsonPrimitive().isBoolean()) {
                response.addProperty("succeeded", ok.getAsBoolean());
            }
        } else {
            response.addProperty("resultAvailable", false);
        }
        return response;
    }

    private static String taskId(Args args) {
        if (args == null || args.taskId() == null || args.taskId().isBlank()) {
            throw new ToolException(ToolError.INVALID_ARGS, "a task id is required");
        }
        return args.taskId().strip();
    }

    private static JsonObject taskView(AgentTask task) {
        JsonObject response = new JsonObject();
        response.addProperty("taskId", task.id());
        response.addProperty("tool", task.tool().toString());
        response.addProperty("state", task.complete() ? "COMPLETED" : "RUNNING");
        response.addProperty("startedAtMillis", task.startedAtMillis());
        response.addProperty("elapsedMillis", task.elapsedMillis());
        if (task.lastStopRequest() != null) {
            response.addProperty("lastStopRequest", task.lastStopRequest().name());
        }
        return response;
    }

    private static JsonObject missing(String id) {
        JsonObject response = new JsonObject();
        response.addProperty("found", false);
        response.addProperty("taskId", id);
        return response;
    }
}
