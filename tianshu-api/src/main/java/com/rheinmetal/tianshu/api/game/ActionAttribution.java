package com.rheinmetal.tianshu.api.game;

/** How the facts in an action report can be attributed to the operation. */
public enum ActionAttribution {
    /** The operation directly observed its effects. */
    EXACT,

    /** Observed changes can include other activity during the action. */
    PARTIAL,

    /** A required observation was unavailable. Missing facts cannot be treated as zero changes. */
    UNKNOWN
}
