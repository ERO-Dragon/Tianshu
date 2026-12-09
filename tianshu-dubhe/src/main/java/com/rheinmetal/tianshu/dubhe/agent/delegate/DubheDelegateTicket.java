package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunTermination;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;

import java.util.Objects;

/**
 * 一次委派的 ticket（设计 §5.3）。
 *
 * <p>状态机：{@code PENDING → RUNNING → 终态}。终态<b>只允许写一次</b>（§5.3 "终态不可变"、A4"恰好一条"），
 * 由 {@link #terminate(DubheRunTermination, String)} 的 CAS 保证；重复写返回 {@code false} 而不是抛异常，
 * 因为投递路径上"晚到的第二个终态"是常态（复用命中、车道拒绝与回调竞速）。</p>
 *
 * <p>{@code resumes} 指向被续跑的那个 ticket：续跑是新票据，旧票据停在 {@code PAUSED}，两者通过它关联（G48）。</p>
 *
 * <p>ticket 同时是 §6.3 事件线的 {@code taskId} 持有者——它是<b>投递</b>的幂等主键，与"同一个问题问过几次"
 * 无关（§5.4 A9）。</p>
 */
public final class DubheDelegateTicket {

    /** ticket 生命周期状态（§5.3）。 */
    public enum State {
        PENDING,
        RUNNING,
        TERMINAL
    }

    private final String taskId;
    private final String replayKey;
    private final String sessionId;
    private final String query;
    private final DubheScope scope;
    private final long createdAtMillis;
    private final String resumes;

    private volatile State state = State.PENDING;
    private volatile DubheRunTermination termination;
    private volatile String reportText = "";
    private final String specialist;

    DubheDelegateTicket(
            String taskId,
            String replayKey,
            String sessionId,
            String query,
            DubheScope scope,
            long createdAtMillis,
            String resumes,
            String specialist
    ) {
        this.taskId = Objects.requireNonNull(taskId, "taskId");
        this.replayKey = Objects.requireNonNull(replayKey, "replayKey");
        this.sessionId = sessionId == null ? "" : sessionId;
        this.query = Objects.requireNonNull(query, "query");
        this.scope = scope == null ? DubheScope.unknown() : scope;
        this.createdAtMillis = createdAtMillis;
        this.resumes = resumes == null ? "" : resumes.trim();
        this.specialist = specialist == null ? "" : specialist.trim();
    }

    public String taskId() {
        return taskId;
    }

    public String replayKey() {
        return replayKey;
    }

    public String sessionId() {
        return sessionId;
    }

    public String query() {
        return query;
    }

    public DubheScope scope() {
        return scope;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    /** 被续跑的那个 ticket id；普通委派为空串。 */
    public String resumes() {
        return resumes;
    }

    /** Chat 在委托时点名的专席；空串表示没点名，按花名册的兜底走（G96）。 */
    public String specialist() {
        return specialist;
    }

    public State state() {
        return state;
    }

    public boolean isTerminal() {
        return state == State.TERMINAL;
    }

    /** 终态；未终态时为 {@code null}。 */
    public DubheRunTermination termination() {
        return termination;
    }

    /** 已投递的那一句话；未终态或失败终态时为空串。 */
    public String reportText() {
        return reportText;
    }

    /** {@code PENDING → RUNNING}；非 PENDING 时返回 {@code false}（说明已被别的路径推走）。 */
    synchronized boolean markRunning() {
        if (state != State.PENDING) {
            return false;
        }
        state = State.RUNNING;
        return true;
    }

    /**
     * 写终态：恰好一次。
     *
     * @return {@code true} 表示本次写入生效；{@code false} 表示已有终态（A4：同一 taskId 只登记一条）
     */
    synchronized boolean terminate(DubheRunTermination termination, String reportText) {
        if (termination == null || state == State.TERMINAL) {
            return false;
        }
        this.termination = termination;
        this.reportText = reportText == null ? "" : reportText;
        this.state = State.TERMINAL;
        return true;
    }
}
