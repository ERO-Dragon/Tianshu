package com.rheinmetal.tianshu.api.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.StopRequestStatus;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolCallHandle;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolConcurrency;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import com.rheinmetal.tianshu.api.tool.ToolId;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * Tracks explicitly detached tool calls for one caller identity.
 *
 * <p>Tasks remain ordinary tool calls: permission, capability visibility, autonomy, timeout and execution policy are
 * checked by {@link TianshuTools}. This registry only gives a caller a stable id for later inspection, stopping and
 * retrieval. Completed envelopes are retained in a bounded process-wide store.</p>
 */
public final class AgentTaskRegistry {

    private static final int MAX_RETAINED_TASKS = 512;
    private static final int MAX_RETAINED_PER_CALLER = 64;
    private static final int MAX_ACTIVE_PER_CALLER = ToolConcurrency.MAX_IN_FLIGHT_PER_CALLER;
    private static final int MAX_RETAINED_RESULT_CHARS = 32_767;
    private static final long RETAINED_RESULT_MILLIS = 120_000L;

    private record Owner(ToolCaller.Identity caller, ToolSide side) {
    }

    private static final class Entry {
        private final String id;
        private final Owner owner;
        private final ToolId tool;
        private final long startedAtMillis;
        private final long startedAtNanos;
        private ToolCallHandle handle;
        private JsonObject envelope;
        private long completedAtMillis;
        private StopRequestStatus lastStopRequest;

        private Entry(String id, Owner owner, ToolId tool, ToolCallHandle handle) {
            this.id = id;
            this.owner = owner;
            this.tool = tool;
            this.handle = handle;
            this.startedAtMillis = System.currentTimeMillis();
            this.startedAtNanos = System.nanoTime();
        }

        private boolean complete() {
            return envelope != null;
        }

        private AgentTask snapshot() {
            return new AgentTask(id, tool, startedAtMillis,
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos),
                    complete(), lastStopRequest);
        }
    }

    private static final LinkedHashMap<String, Entry> TASKS = new LinkedHashMap<>();

    private AgentTaskRegistry() {
    }

    /** Starts a normal registered tool call and returns its task id without waiting for its result. */
    public static AgentTask start(ToolId tool, JsonElement args, ToolCaller caller, ToolSide side) {
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(side, "side");
        Owner owner = new Owner(caller.identity(), side);
        Entry entry;
        synchronized (TASKS) {
            evictCompleted(null);
            evictCompleted(owner);
            long active = TASKS.values().stream().filter(task -> task.owner.equals(owner) && !task.complete()).count();
            if (active >= MAX_ACTIVE_PER_CALLER) {
                throw new ToolException(ToolError.BUSY, "the caller already has the maximum number of active tasks");
            }
            makeRoom(owner);
            String id = UUID.randomUUID().toString();
            ToolCallHandle handle = TianshuTools.callHandled(tool, args == null ? new JsonObject() : args.deepCopy(),
                    caller, side);
            entry = new Entry(id, owner, tool, handle);
            TASKS.put(id, entry);
        }
        Entry captured = entry;
        entry.handle.result().whenComplete((result, failure) -> complete(captured, result, failure));
        return entry.snapshot();
    }

    /** Lists active and retained completed tasks belonging to exactly this caller and side. */
    public static List<AgentTask> list(ToolCaller caller, ToolSide side) {
        Owner owner = owner(caller, side);
        synchronized (TASKS) {
            evictCompleted(owner);
            return TASKS.values().stream().filter(task -> task.owner.equals(owner))
                    .map(Entry::snapshot).sorted(Comparator.comparingLong(AgentTask::startedAtMillis).reversed())
                    .toList();
        }
    }

    /** Returns a task only to the caller identity and side that started it. */
    public static Optional<AgentTask> inspect(String id, ToolCaller caller, ToolSide side) {
        Owner owner = owner(caller, side);
        synchronized (TASKS) {
            evictCompleted(owner);
            Entry entry = TASKS.get(id);
            return entry == null || !entry.owner.equals(owner) ? Optional.empty() : Optional.of(entry.snapshot());
        }
    }

    /** Requests cooperative stopping and preserves the original result future. */
    public static Optional<StopRequestStatus> stop(String id, ToolCaller caller, ToolSide side) {
        Owner owner = owner(caller, side);
        Entry entry;
        ToolCallHandle handle;
        synchronized (TASKS) {
            evictCompleted(owner);
            entry = TASKS.get(id);
            if (entry == null || !entry.owner.equals(owner)) {
                return Optional.empty();
            }
            if (entry.complete()) {
                entry.lastStopRequest = StopRequestStatus.ALREADY_FINISHED;
                return Optional.of(StopRequestStatus.ALREADY_FINISHED);
            }
            handle = entry.handle;
        }
        StopRequestStatus status = handle.requestStopStatus();
        synchronized (TASKS) {
            if (TASKS.get(id) == entry) {
                entry.lastStopRequest = status;
            }
        }
        return Optional.of(status);
    }

    /** Reads the original envelope when complete. An empty result means unknown or still running. */
    public static Optional<AgentTaskResult> result(String id, ToolCaller caller, ToolSide side) {
        Owner owner = owner(caller, side);
        synchronized (TASKS) {
            evictCompleted(owner);
            Entry entry = TASKS.get(id);
            if (entry == null || !entry.owner.equals(owner) || !entry.complete()) {
                return Optional.empty();
            }
            return Optional.of(new AgentTaskResult(entry.snapshot(), entry.envelope));
        }
    }

    private static Owner owner(ToolCaller caller, ToolSide side) {
        return new Owner(Objects.requireNonNull(caller, "caller").identity(),
                Objects.requireNonNull(side, "side"));
    }

    private static void complete(Entry entry, JsonObject result, Throwable failure) {
        JsonObject envelope = result == null ? errorEnvelope(failure) : result.deepCopy();
        if (envelope.toString().getBytes(StandardCharsets.UTF_8).length > MAX_RETAINED_RESULT_CHARS) {
            envelope = errorEnvelope(new IllegalStateException("task result exceeded the retention limit"));
        }
        synchronized (TASKS) {
            entry.handle = null;
            if (TASKS.get(entry.id) == entry) {
                entry.envelope = envelope;
                entry.completedAtMillis = System.currentTimeMillis();
            }
        }
    }

    private static JsonObject errorEnvelope(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause == null || cause.getMessage() == null || cause.getMessage().isBlank()
                ? "the task ended without a result" : cause.getMessage();
        JsonObject envelope = new JsonObject();
        envelope.addProperty("ok", false);
        envelope.addProperty("code", ToolError.FAILED.name());
        envelope.addProperty("message", message);
        return envelope;
    }

    private static void evictCompleted(Owner owner) {
        long now = System.currentTimeMillis();
        TASKS.values().removeIf(task -> task.complete()
                && task.completedAtMillis + RETAINED_RESULT_MILLIS <= now
                && (owner == null || task.owner.equals(owner)));
        long retained = TASKS.values().stream().filter(task -> task.owner.equals(owner) && task.complete()).count();
        while (retained >= MAX_RETAINED_PER_CALLER) {
            String oldest = oldestCompleted(owner);
            if (oldest == null) {
                return;
            }
            TASKS.remove(oldest);
            retained--;
        }
    }

    private static void makeRoom(Owner owner) {
        while (TASKS.size() >= MAX_RETAINED_TASKS) {
            String oldest = oldestCompleted(null);
            if (oldest == null) {
                throw new ToolException(ToolError.BUSY,
                        "the task registry is full while all retained tasks are active");
            }
            TASKS.remove(oldest);
        }
        long retained = TASKS.values().stream().filter(task -> task.owner.equals(owner)).count();
        while (retained >= MAX_RETAINED_PER_CALLER) {
            String oldest = oldestCompleted(owner);
            if (oldest == null) {
                throw new ToolException(ToolError.BUSY, "the caller has no free task history slot");
            }
            TASKS.remove(oldest);
            retained--;
        }
    }

    private static String oldestCompleted(Owner owner) {
        for (Entry entry : TASKS.values()) {
            if (entry.complete() && (owner == null || entry.owner.equals(owner))) {
                return entry.id;
            }
        }
        return null;
    }

    /** Clears state between isolated tests. Active calls are asked to stop before their entries are removed. */
    public static void clearForTests() {
        List<ToolCallHandle> handles;
        synchronized (TASKS) {
            handles = TASKS.values().stream().map(entry -> entry.handle)
                    .filter(Objects::nonNull).toList();
            TASKS.clear();
        }
        handles.forEach(ToolCallHandle::requestStopStatus);
    }
}
