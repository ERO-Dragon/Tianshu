package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Objects;

/**
 * Watching the world while a node is running.
 *
 * <p>A guard looks once, before the node starts. A watch looks <em>during</em>: the node is dispatched, and while it is
 * in flight the executor asks a read-only capability whether the thing the plan cares about has happened — the health
 * that dropped too far, the slot that filled up. When it answers {@code fired}, the node is asked to stop and the run
 * goes to the node the plan named for that case.</p>
 *
 * <p>The probe decides what "fired" means; the plan only names it and hands it arguments. That is deliberate: the
 * question "what can be watched" is then answered by a published capability with its own permissions and its own
 * document, instead of by a condition language inside the workflow module that would have to grow a value kind for
 * every state source. A probe answers, as its result, an object with {@code "fired": true} when the state has
 * appeared.</p>
 *
 * <p>Polling runs on the server tick heartbeat, because the state being watched usually changes on the server thread;
 * a run that declares a watch in a runtime without that heartbeat is refused with a reason instead of being polled
 * from an arbitrary thread. A probe costs one call per tick and does not spend the run's steps — it is bookkeeping, not
 * a node.</p>
 */
public record NodeWatch(CapabilityId probe, JsonObject probeArgs) {

    public NodeWatch {
        Objects.requireNonNull(probe, "probe");
        probeArgs = probeArgs == null ? new JsonObject() : probeArgs.deepCopy();
    }

    public JsonObject probeArgs() {
        return probeArgs.deepCopy();
    }

    /** Watches a probe that needs no arguments. */
    public static NodeWatch of(String probe) {
        return new NodeWatch(CapabilityId.parse(probe), new JsonObject());
    }

    /** Watches a probe that has to be told what to look at. */
    public static NodeWatch of(String probe, JsonObject args) {
        return new NodeWatch(CapabilityId.parse(probe), args);
    }

    /** True when this answer says the watch fired. */
    static boolean firedIn(JsonObject answer) {
        if (answer == null) {
            return false;
        }
        JsonElement ok = answer.get("ok");
        if (ok == null || !ok.isJsonPrimitive() || !ok.getAsJsonPrimitive().isBoolean() || !ok.getAsBoolean()) {
            return false;
        }
        JsonElement result = answer.has("result") ? answer.get("result") : answer;
        if (result == null || !result.isJsonObject()) {
            return false;
        }
        JsonElement fired = result.getAsJsonObject().get("fired");
        return fired != null && fired.isJsonPrimitive() && fired.getAsJsonPrimitive().isBoolean()
                && fired.getAsBoolean();
    }
}