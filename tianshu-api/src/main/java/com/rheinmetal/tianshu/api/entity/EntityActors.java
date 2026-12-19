package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.tool.ServerBodyAutonomyCeiling;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** The platform-facing registry of agent-body providers. */
public final class EntityActors {

    private static final List<EntityProvider> PROVIDERS = new CopyOnWriteArrayList<>();

    private EntityActors() {
    }

    public static Runnable register(EntityProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("provider is required");
        }
        PROVIDERS.add(provider);
        return () -> PROVIDERS.remove(provider);
    }

    public static Optional<EntityActor> resolve(String bodyId) {
        return lookup(bodyId).map(Entry::body);
    }

    record Entry(EntityProvider provider, EntityActor body) {
        EntityActions handlers() {
            return provider.actions(body.id()).orElseThrow(() ->
                    new ToolException(ToolError.UNAVAILABLE, "this body has no action handlers"));
        }

        void require(EntityCapability capability) {
            capabilityRefusal(body, capability).ifPresent(error -> { throw error; });
        }

        boolean permits(EntityCapability capability) {
            return capabilityRefusal(body, capability).isEmpty();
        }
    }

    private static Optional<Entry> lookup(String bodyId) {
        if (bodyId != null && !bodyId.isBlank()) {
            for (EntityProvider provider : PROVIDERS) {
                var body = provider.resolve(bodyId);
                if (body.isPresent()) {
                    return Optional.of(new Entry(provider, body.get()));
                }
            }
        }
        return Optional.empty();
    }

    /** Every live body every provider knows about; empty when no adapter has installed a body registry. */
    public static List<EntityActor> list() {
        List<EntityActor> bodies = new java.util.ArrayList<>();
        for (EntityProvider provider : PROVIDERS) {
            bodies.addAll(provider.all());
        }
        return List.copyOf(bodies);
    }

    /** Only expose the body an action on the same id would reach, with that provider's access policy. */
    public static List<EntityActor> list(ToolCaller caller) {
        Objects.requireNonNull(caller, "caller");
        List<EntityActor> visible = new java.util.ArrayList<>();
        for (EntityProvider provider : PROVIDERS) {
            for (EntityActor candidate : provider.all()) {
                lookup(candidate.id())
                        .filter(entry -> entry.provider() == provider && refusal(caller, entry).isEmpty())
                        .map(Entry::body)
                        .ifPresent(visible::add);
            }
        }
        return List.copyOf(visible);
    }

    /** Every operation resolves the current provider and verifies the caller against the bound target. */
    public static BodyActions actions(ActorRef actor) {
        return new BodyActions(actor);
    }

    /** Resolve aliases and check access against the same provider before keying an operation or subscription. */
    public static ActorRef reference(ToolCaller caller, String bodyId) {
        Entry entry = authorized(ActorRef.body(bodyId, caller));
        return ActorRef.body(entry.body().id(), caller);
    }

    static Entry authorized(ActorRef actor) {
        var entry = lookup(actor.id()).orElseThrow(() -> new ToolException(ToolError.UNAVAILABLE,
                "agent body " + actor.id() + " is not present"));
        refusal(actor.caller(), entry).ifPresent(error -> { throw error; });
        return entry;
    }

    public static Optional<ToolException> checkAccess(ToolCaller caller, String bodyId) {
        if (caller == null || bodyId == null || bodyId.isBlank()) {
            return Optional.of(BodyFailure.CONTROLLER_REQUIRED.exception());
        }
        var entry = lookup(bodyId);
        if (entry.isEmpty()) {
            return Optional.of(new ToolException(ToolError.UNAVAILABLE, "agent body " + bodyId + " is not present"));
        }
        return refusal(caller, entry.get());
    }

    private static Optional<ToolException> refusal(ToolCaller caller, Entry entry) {
        EntityActor body = entry.body();
        if (caller.kind() == ToolCaller.Kind.PLAYER) {
            return entry.provider().checkAccess(caller, body.id());
        }
        if (caller.kind() == ToolCaller.Kind.BODY && !body.id().equals(caller.id())) {
            return Optional.of(BodyFailure.SELF_ONLY.exception());
        }
        try {
            BodyController controller = caller.kind() == ToolCaller.Kind.BODY ? caller.controller()
                    : BodyController.forRequest(caller.id(), caller);
            return controller.refusal(body.ownerModule(), body.ownerPlayer());
        } catch (BodyToolException invalidCaller) {
            return Optional.of(invalidCaller);
        }
    }

    /**
     * Empty when the actor may perform {@code capability}; otherwise the error a caller should surface.
     *
     * <p>A player is never checked here — game-side permission belongs to the player path. A body must still be
     * present and must declare the capability: the platform refuses instead of trying an action the body cannot
     * perform.</p>
     */
    public static Optional<ToolException> checkCapability(ActorRef actor, EntityCapability capability) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(capability, "capability");
        if (actor.kind() != ActorRef.Kind.BODY) {
            return Optional.empty();
        }
        EntityActor body = resolve(actor.id()).orElse(null);
        if (body == null) {
            return Optional.of(new ToolException(ToolError.UNAVAILABLE,
                    "agent body " + actor.id() + " is not present"));
        }
        return capabilityRefusal(body, capability);
    }

    private static Optional<ToolException> capabilityRefusal(EntityActor body, EntityCapability capability) {
        if (!body.capabilities().contains(capability)) {
            return Optional.of(new ToolException(ToolError.UNSUPPORTED_ACTOR,
                    "agent body " + body.id() + " cannot " + capability.name().toLowerCase(Locale.ROOT)));
        }
        if (!ServerBodyAutonomyCeiling.current().permits(body.requiredAutonomy(capability))) {
            return Optional.of(BodyFailure.AUTONOMY_DENIED.exception());
        }
        return Optional.empty();
    }

    public static void clearForTests() {
        PROVIDERS.clear();
    }
}
