package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 委派注册表：<b>只做 5 秒复用窗口，不做键级去重</b>（设计 §5.4，v2/D2 定案）。
 *
 * <p>{@code replayKey = sha256(normalize(query))}，窗口内出现<b>逐字节相同</b>的 query 就复用既有 ticket，
 * 不新建 Run（A7）。它防的只有一件事——模型同一轮调了两次 delegate，或相邻两轮被重复触发；它
 * <b>不是</b>去重机制，也<b>不构成任何跨轮记忆</b>（§5.4 纪律 1–3）。因此本类：</p>
 * <ul>
 *   <li>不落盘、不进记忆、不进事件线（纯内存态，随会话丢弃）；</li>
 *   <li>不复用记忆侧的 {@code idempotencyKey}（A9）；</li>
 *   <li>窗口外一律新建 Run，不与"结论是否还在上下文里"发生关系。</li>
 * </ul>
 *
 * <p>规范化与 03 文档 D6 同源：NFC → 去全部空白与全半角差异 → 去句末标点 → 英文小写化。刻意<b>不做</b>
 * 同义改写、向量相似与拼音归一——那会把两个不同的问题合成一个。</p>
 */
public final class DubheDelegateRegistry {

    /** 5s 复用窗口（§5.4 / A.2：可配置项 {@code replayWindowMs}，此处为默认值）。 */
    public static final long DEFAULT_REPLAY_WINDOW_MILLIS = 5_000L;

    /**
     * 每会话保留的 ticket 上限。
     *
     * <p>注册表纯内存态且随会话丢弃，但长会话里终态 ticket 会一直累积；超过上限时<b>只淘汰最旧的终态
     * ticket</b>，绝不淘汰未终态的那一个（淘汰活 ticket 会让投递丢失，A4 破）。16 远大于 5s 窗口内可能
     * 产生的数量，因此不影响复用判定。</p>
     */
    public static final int MAX_RETAINED_TICKETS_PER_SESSION = 16;

    /** 暂停任务的存活时间：超过它就当作玩家已经走开。 */
    public static final long PAUSED_TTL_MILLIS = 300_000L;

    private static final String TASK_ID_PREFIX = "dubhe.delegate.";
    private static final String TASK_ID_SEPARATOR = "-";
    private static final int TASK_ID_KEY_CHARS = 10;

    /** 句末标点：规范化时从尾部剥掉（§5.4 的 normalize）。 */
    private static final String TRAILING_PUNCTUATION = "。！？；.!?;，,、";

    private final long replayWindowMillis;
    private final Map<String, List<DubheDelegateTicket>> ticketsBySession = new LinkedHashMap<>();
    /** 每个会话最近一个暂停任务；只保留一个，玩家换话题即丢弃（G48）。 */
    private final Map<String, DubhePausedTask> pausedBySession = new LinkedHashMap<>();
    private long sequence;

    public DubheDelegateRegistry() {
        this(DEFAULT_REPLAY_WINDOW_MILLIS);
    }

    public DubheDelegateRegistry(long replayWindowMillis) {
        if (replayWindowMillis <= 0L) {
            throw new IllegalArgumentException("replayWindowMillis must be positive");
        }
        this.replayWindowMillis = replayWindowMillis;
    }

    public long replayWindowMillis() {
        return replayWindowMillis;
    }

    /** {@link #open} 的结果：新建还是复用，调用方据此决定要不要真的起 Run。 */
    public record Reservation(DubheDelegateTicket ticket, boolean created) {
        public Reservation {
            Objects.requireNonNull(ticket, "ticket");
        }
    }

    /**
     * §5.4 的 {@code onDelegate}：窗口内命中同 {@code replayKey} 就复用，否则新建。
     *
     * <p>同步块保证"查窗口 + 建 ticket"是原子的：两个并发委派不可能同时看不到对方而各建一个 Run。</p>
     */
    public synchronized Reservation open(DubheScope scope, String sessionId, String query, long nowMillis) {
        return open(scope, sessionId, query, nowMillis, "");
    }

    /**
     * 同上；{@code resumes} 非空表示这是一次续跑：它不复用旧票据，而是新建一张并记下被续跑的 taskId（G48）。
     */
    public synchronized Reservation open(
            DubheScope scope, String sessionId, String query, long nowMillis, String resumes) {
        return open(scope, sessionId, query, nowMillis, resumes, "");
    }

    /** 同上；{@code specialist} 是 Chat 在委托时点名的专席，空串表示没点名（G96）。 */
    public synchronized Reservation open(
            DubheScope scope, String sessionId, String query, long nowMillis, String resumes, String specialist) {
        String effectiveSession = sessionId == null ? "" : sessionId;
        String effectiveResumes = resumes == null ? "" : resumes.trim();
        String replayKey = replayKey(query);
        List<DubheDelegateTicket> sessionTickets = ticketsBySession.computeIfAbsent(effectiveSession, key -> new ArrayList<>());
        if (effectiveResumes.isEmpty()) {
            for (int index = sessionTickets.size() - 1; index >= 0; index--) {
                DubheDelegateTicket candidate = sessionTickets.get(index);
                if (!candidate.replayKey().equals(replayKey)) {
                    continue;
                }
                if (nowMillis - candidate.createdAtMillis() > replayWindowMillis) {
                    continue;
                }
                return new Reservation(candidate, false);
            }
        }
        sequence++;
        DubheDelegateTicket ticket = new DubheDelegateTicket(
                TASK_ID_PREFIX + keyPrefix(replayKey) + TASK_ID_SEPARATOR + sequence,
                replayKey,
                effectiveSession,
                query == null ? "" : query.trim(),
                scope,
                nowMillis,
                effectiveResumes,
                specialist
        );
        sessionTickets.add(ticket);
        prune(sessionTickets);
        return new Reservation(ticket, true);
    }


    /** The most recent ticket's question in this session; the consent retry re-runs exactly that question. */
    public synchronized String lastQuery(String sessionId) {
        List<DubheDelegateTicket> sessionTickets = ticketsBySession.get(sessionId == null ? "" : sessionId);
        if (sessionTickets == null || sessionTickets.isEmpty()) {
            return "";
        }
        return sessionTickets.get(sessionTickets.size() - 1).query();
    }
    /** The most recent ticket id in this session; a consent retry points at it through {@code resumes}. */
    public synchronized String lastTaskId(String sessionId) {
        List<DubheDelegateTicket> sessionTickets = ticketsBySession.get(sessionId == null ? "" : sessionId);
        if (sessionTickets == null || sessionTickets.isEmpty()) {
            return "";
        }
        return sessionTickets.get(sessionTickets.size() - 1).taskId();
    }
    /** 记下最近一个暂停任务，覆盖同会话旧值。 */
    public synchronized void pause(DubhePausedTask task) {
        if (task == null) {
            return;
        }
        pausedBySession.put(task.sessionId(), task);
    }

    /** 该会话可续跑的暂停任务；过期即丢弃并返回 {@code null}。 */
    public synchronized DubhePausedTask paused(String sessionId, long nowMillis) {
        String key = sessionId == null ? "" : sessionId;
        DubhePausedTask task = pausedBySession.get(key);
        if (task == null) {
            return null;
        }
        if (nowMillis - task.createdAtMillis() > PAUSED_TTL_MILLIS) {
            pausedBySession.remove(key);
            return null;
        }
        return task;
    }

    /** 玩家换话题、任务完成或取消时丢弃暂停任务。 */
    public synchronized void clearPaused(String sessionId) {
        pausedBySession.remove(sessionId == null ? "" : sessionId);
    }

    /** 按 taskId 查 ticket（投递与测试用）。 */
    public synchronized DubheDelegateTicket find(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        for (List<DubheDelegateTicket> sessionTickets : ticketsBySession.values()) {
            for (DubheDelegateTicket ticket : sessionTickets) {
                if (ticket.taskId().equals(taskId)) {
                    return ticket;
                }
            }
        }
        return null;
    }

    /** 该会话当前保留的 ticket 数（观测与测试用）。 */
    public synchronized int retainedCount(String sessionId) {
        List<DubheDelegateTicket> sessionTickets = ticketsBySession.get(sessionId == null ? "" : sessionId);
        return sessionTickets == null ? 0 : sessionTickets.size();
    }

    /**
     * 该作用域内尚未终结的 ticket，按创建时间升序。
     *
     * <p>提示词里的在办事项只读这里：它回答"我答应过什么、还在办"，不携带任何结论或材料（A2）。
     * 作用域而不是会话作为键，是因为一轮装配拿得到 {@code DubheScope}，拿不到传输层会话 id。</p>
     */
    public synchronized List<DubheDelegateTicket> inFlight(DubheScope scope) {
        DubheScope target = scope == null ? DubheScope.unknown() : scope;
        List<DubheDelegateTicket> open = new ArrayList<>();
        for (List<DubheDelegateTicket> sessionTickets : ticketsBySession.values()) {
            for (DubheDelegateTicket ticket : sessionTickets) {
                if (!ticket.isTerminal() && target.equals(ticket.scope())) {
                    open.add(ticket);
                }
            }
        }
        open.sort(Comparator.comparingLong(DubheDelegateTicket::createdAtMillis));
        return List.copyOf(open);
    }

    /** 会话结束丢弃（§5.3 丢弃语义 / §6.2 会话结束丢弃队列）。 */
    public synchronized void clearSession(String sessionId) {
        ticketsBySession.remove(sessionId == null ? "" : sessionId);
    }

    /** {@code replayKey = sha256(normalize(query))}（§5.4）。空白 query 也返回一个稳定键，便于复用判定。 */
    public static String replayKey(String query) {
        return sha256Hex(normalize(query));
    }

    /** §5.4 的 {@code normalize}：NFC → 去空白与全半角差异 → 去句末标点 → 英文小写化。 */
    public static String normalize(String query) {
        String text = query == null ? "" : Normalizer.normalize(query, Normalizer.Form.NFC);
        StringBuilder folded = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current == '\u3000') {
                continue;
            }
            if (current >= '\uFF01' && current <= '\uFF5E') {
                current = (char) (current - 0xFEE0);
            }
            if (Character.isWhitespace(current)) {
                continue;
            }
            folded.append(current);
        }
        int end = folded.length();
        while (end > 0 && TRAILING_PUNCTUATION.indexOf(folded.charAt(end - 1)) >= 0) {
            end--;
        }
        return folded.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private static void prune(List<DubheDelegateTicket> sessionTickets) {
        while (sessionTickets.size() > MAX_RETAINED_TICKETS_PER_SESSION) {
            int victim = -1;
            for (int index = 0; index < sessionTickets.size(); index++) {
                if (sessionTickets.get(index).isTerminal()) {
                    victim = index;
                    break;
                }
            }
            if (victim < 0) {
                return;
            }
            sessionTickets.remove(victim);
        }
    }

    private static String keyPrefix(String replayKey) {
        return replayKey.length() <= TASK_ID_KEY_CHARS ? replayKey : replayKey.substring(0, TASK_ID_KEY_CHARS);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte current : hash) {
                hex.append(Character.forDigit((current >> 4) & 0xF, 16));
                hex.append(Character.forDigit(current & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required for the delegate replay key", unavailable);
        }
    }
}
