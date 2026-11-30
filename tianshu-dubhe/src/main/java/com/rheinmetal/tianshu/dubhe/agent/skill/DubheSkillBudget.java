package com.rheinmetal.tianshu.dubhe.agent.skill;

/**
 * A skill's own ceiling for one invocation.
 *
 * <p>Budgets are declared per skill rather than globally (G46): a lookup may take seconds, while a memory pass can
 * take longer. The agent loop still enforces its whole-task step and wall-clock limits — this is only the timeout
 * the loop applies to a single call, so it stays one number.</p>
 *
 * @param timeoutMillis hard ceiling for one invocation, milliseconds
 */
public record DubheSkillBudget(long timeoutMillis) {

    public DubheSkillBudget {
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
    }

    public static DubheSkillBudget of(long timeoutMillis) {
        return new DubheSkillBudget(timeoutMillis);
    }
}