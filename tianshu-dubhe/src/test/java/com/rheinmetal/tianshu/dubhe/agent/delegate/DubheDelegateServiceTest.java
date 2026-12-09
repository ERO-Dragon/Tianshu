package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.api.LogSink;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentContextBudget;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguage;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguageProvider;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentEntry;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentTranscript;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunTermination;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRequestHandler;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventAppend;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 委派骨架：立即返回 ticket、Work 请求的形状、结论与失败都投递、5 秒复用与 taskId 幂等（§5 / §6）。
 *
 * <p><b>驱动纪律</b>（本类踩过的坑，写死在这里）：run 必须跑在<b>自己的线程</b>上。若在测试线程里内联跑
 * run，run 会阻塞等一个"只有测试线程返回后才可能回灌"的结果，于是每个用例白等 Work 的 120s 挂钟——
 * 测试结论全变成 {@code ABORT_TIMEOUT}，整套 {@code check} 被拖到十分钟。内联不是"跑得快"，而是把事件
 * 通路拆掉（§12.8 同款约束）。</p>
 *
 * <p>因此这里的时序是：{@code delegate} 在测试线程返回 → 测试线程把 run 交给一条守护线程 → 等请求出现 →
 * 测试线程回灌结果 → {@link com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepSignal} 用事件唤醒
 * 循环线程。没有 50ms 轮询累积，也没有任何真实 120s 等待：{@code await} 的 5s 只是失败保护，正常路径是
 * 毫秒级。</p>
 */
class DubheDelegateServiceTest {

    @Test
    void delegateReturnsImmediatelyAndTheRunSendsOneComplexRequest() {
        Fixture fixture = new Fixture();

        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");

        assertNotNull(ticket);
        assertEquals(1, fixture.pendingRuns.size(), "ticket 登记后立即返回，检索交给后台 run（§5.1 ⑤）");
        assertTrue(fixture.requests.isEmpty(), "返回时不得阻塞在任何检索 I/O 上");
        assertTrue(fixture.deliveries.get(0).isAck(), "先给回执（§6.2 两条不同资源键）");
        assertEquals(DubheDelegateOutcomeKind.ACK_SPEECH_KEY, fixture.deliveries.get(0).utteranceKey());

        fixture.driveRun();
        fixture.awaitRequest();

        LLMPromptRequestPayload request = fixture.lastRequest();
        assertEquals(DubheDelegateAgentModel.TEMPERATURE, request.sampling().temperature(),
                "Work 请求自带采样温度（§3.2）");
        assertEquals(DubheDelegateAgentModel.MAX_TOKENS, request.maxTokens());
        assertTrue(request.requestId().startsWith("dubhe.agent."));
        assertEquals(ticket.taskId(), fixture.taskOf(request.requestId()));

        fixture.answer("{\"result\":\"铁砧可以修复工具。\"}");
        fixture.awaitTerminalDelivery(ticket);
    }

    @Test
    void aBlockOnlyReportIsSpokenAsItsHumanReason() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "暮色森林怎么进", "");
        fixture.driveRun();
        fixture.awaitRequest();

        fixture.answer("{\"block\":\"我没查到暮色森林的进入方式。\"}");
        fixture.awaitTerminalDelivery(ticket);

        assertEquals(DubheRunTermination.COMPLETED, ticket.termination());
        assertEquals("我没查到暮色森林的进入方式。", ticket.reportText());
    }

    @Test
    void okConclusionIsAppendedAsAnEventAndDeliveredOnce() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");
        fixture.driveRun();
        fixture.awaitRequest();

        fixture.answer("{\"result\":\"铁砧可以修复工具。\"}");
        fixture.awaitTerminalDelivery(ticket);

        assertEquals(DubheRunTermination.COMPLETED, ticket.termination());
        assertEquals(1, fixture.ledger.size(), "每个 taskId 恰好一条终态（A4）");
        DubheDelegateEventLedger.Entry entry = fixture.ledger.find(ticket.taskId());
        assertEquals(DubheDelegateOutcomeKind.OK, entry.kind());
        assertEquals("铁砧可以修复工具。", entry.text());
        assertTrue(entry.appendedToHistory());

        assertEquals(1, fixture.appends.size(), "② <event> 追加必达");
        assertEquals("铁砧可以修复工具。", fixture.appends.get(0).text(), "历史条目就是生产者渲染的那句话，AX 不再加前缀");

        DubheDelegateDelivery last = fixture.lastDelivery();
        assertEquals(DubheDelegateOutcomeKind.OK, last.kind());
        assertEquals("铁砧可以修复工具。", last.text());
        assertNull(last.utteranceKey(), "结论播报读正文本身，不再二次改写（§6.2）");
    }

    @Test
    void failedResultIsStillDeliveredWithItsFallbackKey() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");
        fixture.driveRun();
        fixture.awaitRequest();

        fixture.failResult("LLM_TIMEOUT", "boom");
        fixture.awaitTerminalDelivery(ticket);

        assertEquals(DubheRunTermination.FAILED, ticket.termination());
        assertEquals(1, fixture.ledger.size(), "失败也必须登记一条（A4）");
        assertEquals(DubheDelegateOutcomeKind.FAILED, fixture.ledger.find(ticket.taskId()).kind());
        assertEquals(1, fixture.appends.size(), "失败也必须写 <event>，否则玩家永远等不到回应");
        assertEquals("delegate_failed", fixture.appends.get(0).text(), "正文为空的终态回落 kind 代码，历史不留空行");

        DubheDelegateDelivery last = fixture.lastDelivery();
        assertEquals("dubhe.runtime.delegate.failed", last.utteranceKey());
        assertTrue(last.text().isEmpty());
    }

    @Test
    void replayInsideTheWindowDoesNotStartASecondRun() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket first = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");
        DubheDelegateTicket second = fixture.service.delegate(DubheScope.unknown(), "session", " 铁砧怎么修复工具？ ", "");

        assertEquals(first.taskId(), second.taskId());
        assertEquals(1, fixture.submittedRuns.get(), "5 秒窗口内复用既有 ticket，不新建 Run（A7）");
        assertEquals(1, fixture.pendingRuns.size(), "只有第一次真的把 run 交给了提交器");
        assertEquals(2, fixture.deliveries.size(), "复用也补一条回执，玩家感知一致（§5.2 步骤 ④）");
        assertTrue(fixture.deliveries.get(1).isAck());
    }

    @Test
    void replayOfATerminalTicketRepublichesTheConclusionWithoutASecondEvent() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");
        fixture.driveRun();
        fixture.awaitRequest();
        fixture.answer("{\"result\":\"铁砧可以修复工具。\"}");
        fixture.awaitTerminalDelivery(ticket);

        DubheDelegateTicket again = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");

        assertEquals(ticket.taskId(), again.taskId());
        assertEquals(1, fixture.submittedRuns.get(), "复用不得再起一个 Run");
        assertEquals(1, fixture.ledger.size(), "复用不得写第二条终态（A4）");
        assertEquals(1, fixture.appends.size(), "复用也不重复追加 <event>");
        assertEquals("铁砧可以修复工具。", fixture.lastDelivery().text());
    }

    @Test
    void outsideTheWindowStartsASecondRun() {
        Fixture fixture = new Fixture();
        DubheDelegateTicket first = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");
        fixture.clock.addAndGet(DubheDelegateRegistry.DEFAULT_REPLAY_WINDOW_MILLIS + 1L);

        DubheDelegateTicket second = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");

        assertNotEquals(first.taskId(), second.taskId());
        assertEquals(2, fixture.submittedRuns.get(), "窗口外一律新建——没有键级去重（§5.4）");
    }

    @Test
    void rejectedLaneWritesTheFailedTerminalInsteadOfLeavingTheTicketPending() {
        Fixture fixture = new Fixture();
        fixture.rejectRuns = true;

        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "铁砧怎么修复工具", "");

        assertEquals(DubheRunTermination.FAILED, ticket.termination());
        assertEquals(1, fixture.ledger.size(), "车道拒绝也要写终态（§5.2 步骤 ④ / §5.3）");
        assertEquals(DubheDelegateOutcomeKind.FAILED, fixture.ledger.find(ticket.taskId()).kind());
        assertEquals("dubhe.runtime.delegate.failed", fixture.lastDelivery().utteranceKey());
    }

    // ---------------------------------------------------------------- fixture

    @Test
    void agreeingToAFirstUseQuestionConfirmsTheTierAndRetriesTheSameQuestion() {
        com.rheinmetal.tianshu.dubhe.settings.DubheAutonomyConsent consent =
                new com.rheinmetal.tianshu.dubhe.settings.DubheAutonomyConsent(new ConsentStorage());
        consent.markPending(com.rheinmetal.tianshu.api.tool.ToolAutonomy.CONSERVATIVE);
        Fixture fixture = new Fixture(consent);

        DubheDelegateTicket first = fixture.service.delegate(DubheScope.unknown(), "session", "让女仆去砍树", "");
        DubheDelegateTicket retry = fixture.service.delegate(DubheScope.unknown(), "session", "同意", "");

        assertEquals("让女仆去砍树", retry.query(), "the agreement re-runs the question that asked for consent");
        assertEquals(first.taskId(), retry.resumes(), "a consent retry is a continuation, not a new question");
        assertEquals(false, consent.needsConsent(com.rheinmetal.tianshu.api.tool.ToolAutonomy.CONSERVATIVE));
        assertEquals(null, consent.pendingTier());
        assertEquals(2, fixture.pendingRuns.size());
    }

    private static final class ConsentStorage
            implements com.rheinmetal.tianshu.dubhe.settings.DubheAutonomyConsent.Storage {
        private final java.util.Map<String, String> values = new java.util.HashMap<>();

        @Override
        public String get(String key, String fallback) {
            return values.getOrDefault(key, fallback);
        }

        @Override
        public void set(String key, String value) {
            values.put(key, value);
        }
    }

    private static final class Fixture {
        /** 提交器收到的 run（由测试显式驱动，绝不内联跑）。 */
        private final List<Runnable> pendingRuns = new ArrayList<>();
        private final AtomicInteger submittedRuns = new AtomicInteger();
        private final List<LLMPromptRequestPayload> requests = new CopyOnWriteArrayList<>();
        private final List<DubheLlmRequestHandler> handlers = new CopyOnWriteArrayList<>();
        private final List<DubheEventAppend> appends = new CopyOnWriteArrayList<>();
        private final List<DubheDelegateDelivery> deliveries = new CopyOnWriteArrayList<>();
        private final DubheDelegateEventLedger ledger = new DubheDelegateEventLedger();
        private final AtomicLong clock = new AtomicLong(1_000L);
        private volatile boolean rejectRuns;
        private final DubheDelegateService service;

        private Fixture() {
            this(null);
        }

        private Fixture(com.rheinmetal.tianshu.dubhe.settings.DubheAutonomyConsent consent) {
            this.service = new DubheDelegateService(
                    (payload, handler, timeout) -> {
                        // Handler first: a reader that sees the request must also see its handler.
                        handlers.add(handler);
                        requests.add(payload);
                    },
                    new DubheDelegateRegistry(),
                    new DubheDelegatePromptRepository(DubhePromptLanguageProvider.fixed(DubhePromptLanguage.ZH_CN)),
                    null,
                    null,
                    null,
                    ledger,
                    append -> appends.add(append),
                    (taskId, task) -> {
                        if (rejectRuns) {
                            throw new RejectedExecutionException("lane saturated");
                        }
                        submittedRuns.incrementAndGet();
                        pendingRuns.add(task);
                    },
                    deliveries::add,
                    LogSink.NOOP,
                    clock::get,
                    consent
            );
        }

        /** 把待跑的 run 交给一条守护线程：run 必须与测试线程并行，否则事件通路永远等不到回灌。 */
        private void driveRun() {
            List<Runnable> pending = new ArrayList<>(pendingRuns);
            pendingRuns.clear();
            if (pending.isEmpty()) {
                org.junit.jupiter.api.Assertions.fail("no run was submitted");
            }
            Thread runner = new Thread(() -> pending.forEach(Runnable::run), "ax-delegate-test-run");
            runner.setDaemon(true);
            runner.start();
        }

        private void awaitRequest() {
            await(() -> !requests.isEmpty(), "the Work request to leave the run");
        }

        /**
         * 等到终态那一句真的交到播报出口。
         *
         * <p>{@code deliver} 的顺序是「写终态 → ① 登记 → ② 追加 → ③ 交句柄」，所以只等 {@code ticket.isTerminal()}
         * 会在 ③ 之前抢跑：那时 {@code lastDelivery()} 还是先前的回执，断言就会误判成
         * "失败没出声"。登记与追加都发生在 publish 之前，因此等句柄到达即可覆盖它们。</p>
         */
        private DubheDelegateDelivery awaitTerminalDelivery(DubheDelegateTicket ticket) {
            await(() -> terminalDeliveryOf(ticket) != null, "the terminal delivery");
            return terminalDeliveryOf(ticket);
        }

        private DubheDelegateDelivery terminalDeliveryOf(DubheDelegateTicket ticket) {
            for (DubheDelegateDelivery delivery : deliveries) {
                if (!delivery.isAck() && ticket.taskId().equals(delivery.taskId())) {
                    return delivery;
                }
            }
            return null;
        }

        private void answer(String modelText) {
            int index = requests.size() - 1;
            handlers.get(index).onResult(
                    LLMPromptResultPayload.completed(requests.get(index).requestId(), modelText));
        }

        private void failResult(String code, String message) {
            int index = requests.size() - 1;
            handlers.get(index).onResult(
                    LLMPromptResultPayload.failed(requests.get(index).requestId(), code, message));
        }

        private LLMPromptRequestPayload lastRequest() {
            return requests.get(requests.size() - 1);
        }

        private DubheDelegateDelivery lastDelivery() {
            return deliveries.get(deliveries.size() - 1);
        }

        private String taskOf(String requestId) {
            String rest = requestId.substring("dubhe.agent.".length());
            int stepSeparator = rest.lastIndexOf('.');
            return stepSeparator < 0 ? rest : rest.substring(0, stepSeparator);
        }
    }

    /** 失败保护，不是等待策略：正常路径由事件唤醒，毫秒级返回。 */
    private static void await(BooleanSupplier condition, String what) {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(5L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for " + what);
            }
        }
        fail("timed out waiting for " + what);
    }

    @Test
    void anAgreementResumesThePausedTaskAsANewTicket() {
        Fixture fixture = new Fixture();
        fixture.service.registry().pause(new DubhePausedTask(
                "dubhe.delegate.old", "session", DubheScope.unknown(), "暮色森林怎么进", "search",
                List.of(new DubheAgentEntry(DubheAgentEntry.Kind.BRIEF, "暮色森林怎么进")), null, 0, 1_000L));

        DubheDelegateTicket ticket = fixture.service.delegate(DubheScope.unknown(), "session", "继续", "");

        assertEquals("dubhe.delegate.old", ticket.resumes());
        assertEquals("暮色森林怎么进", ticket.query());
        assertEquals(1, fixture.pendingRuns.size(), "续跑同样交给后台车道");
    }

    @Test
    void pausingNeedsProgressAndRemainingResumes() {
        DubheAgentTranscript transcript = new DubheAgentTranscript(
                DubheAgentContextBudget.forWindow(32_768), "问题");
        assertFalse(DubheDelegateService.shouldPause(DubheRunTermination.ABORT_MAX_STEPS, transcript, 0));
        transcript.append(DubheAgentEntry.assistant("一步"));
        transcript.append(DubheAgentEntry.assistant("两步"));
        assertTrue(DubheDelegateService.shouldPause(DubheRunTermination.ABORT_MAX_STEPS, transcript, 0));
        assertFalse(DubheDelegateService.shouldPause(DubheRunTermination.ABORT_MAX_STEPS, transcript, 2));
        assertFalse(DubheDelegateService.shouldPause(DubheRunTermination.COMPLETED, transcript, 0));
    }
}
