package com.rheinmetal.tianshu.api.tool;

import com.rheinmetal.tianshu.api.assembly.TianshuRuntimePorts;

/**
 * The two switches every NPC in this session answers to: survival actions and cheat actions.
 *
 * <p>Two switches, not one per tool: which tier an action belongs to is the body provider's declaration
 * ({@link com.rheinmetal.tianshu.api.entity.EntityActor#requiredAutonomy}), and finer control per tool belongs to the
 * exposure surface — a tool whose description is not handed out is a tool nobody can be asked to call. A third switch
 * would be a second place deciding the same thing.</p>
 *
 * <p>Survival defaults to allowed and cheat to refused: a body walking and mining needs no operator decision, while
 * teleporting or running commands does.</p>
 */
@FunctionalInterface
public interface ServerBodyAutonomyCeiling {

    /** Whether an action of this tier may run right now. */
    boolean permits(BodyAutonomy required);

    /** The switches a server has when nobody registered any: native abilities on, privileged ones off. */
    ServerBodyAutonomyCeiling DEFAULT = required -> required != BodyAutonomy.CHEAT;

    static ServerBodyAutonomyCeiling current() {
        return TianshuRuntimePorts.find(ServerBodyAutonomyCeiling.class).orElse(DEFAULT);
    }

    /** Convenience for the one question most callers have. */
    static boolean allows(BodyAutonomy required) {
        return current().permits(required);
    }

    /** A policy from two independent switches, for a host that keeps them as booleans. */
    static ServerBodyAutonomyCeiling of(boolean survival, boolean cheat) {
        return required -> required == BodyAutonomy.CHEAT ? cheat : survival;
    }
}