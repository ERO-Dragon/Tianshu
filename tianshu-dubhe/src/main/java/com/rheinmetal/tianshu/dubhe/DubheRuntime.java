package com.rheinmetal.tianshu.dubhe;

import com.rheinmetal.tianshu.api.assembly.InputSignals;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateDelivery;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateService;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmPrimitiveClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRagClient;
import com.rheinmetal.tianshu.dubhe.core.maintenance.DubheRuntimeMaintenanceCoordinator;
import com.rheinmetal.tianshu.dubhe.dialogue.activity.DubheActivityLog;
import com.rheinmetal.tianshu.dubhe.dialogue.gamecontext.DubheDynamicFactClient;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheDialogueGateway;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTurnOrchestrator;
import com.rheinmetal.tianshu.dubhe.module.memory.DubheMemorySystem;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurn;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRecentDialogueSystem;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventAppend;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventText;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheFailureCause;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryEntry;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryLedger;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryService;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubheGameEventService;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScopeProvider;

import java.util.Objects;

/**
 * 一次装配的产物：已经连好线的运行时图，加上对它的几个动作。
 *
 * <p>为什么把这些组件收在一个对象里而不是留在模块的字段上：它们同生同灭——一起被装配出来，
 * 一起被拆掉。留在模块上时，模块就同时成了"生命周期"和"运行时容器"两件事，
 * 而停机时那串"逐个判空再置空"正是这种混装的症状。</p>
 *
 * <p>这里没有懒加载也没有反向依赖：装配把图建好交给它，它只负责用和拆。
 * 入站路由通过 {@link #dialogueGateway()} / {@link #turnOrchestrator()} 这些读口拿它需要的那几件，
 * 而不是持有整张图。</p>
 */
final class DubheRuntime {

    /** 装配好的组件。顺序没有语义，只求一屏能看完。 */
    record Parts(
            DubheScopeProvider scopeProvider,
            DubheMemorySystem memorySystem,
            DubheRecentDialogueSystem recentDialogue,
            DubheDialogueGateway dialogueGateway,
            DubheTurnOrchestrator turnOrchestrator,
            DubheDelegateService delegateService,
            DubheGameEventService gameEventService,
            DubheRetryService retryService,
            DubheActivityLog activityLog,
            DubheRuntimeMaintenanceCoordinator maintenanceCoordinator,
            DubheLlmClient llmClient,
            DubheLlmPrimitiveClient retrievalClient,
            DubheLlmPrimitiveClient maintenanceClient,
            DubheLlmRagClient ragClient,
            DubheDynamicFactClient dynamicFactClient,
            InputSignals.Subscription textInputSubscription,
            DubheParticipantRegistrar participantRegistrar,
            ModuleServiceRegistry services
    ) {
    }

    private final DubheRuntimeInputs inputs;
    private final Parts parts;
    private boolean stopped;

    DubheRuntime(DubheRuntimeInputs inputs, Parts parts) {
        this.inputs = Objects.requireNonNull(inputs, "inputs");
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    // ---- 入站路由的读口：只给需要的，不给整张图 ----

    DubheDialogueGateway dialogueGateway() {
        return parts.dialogueGateway();
    }

    DubheTurnOrchestrator turnOrchestrator() {
        return parts.turnOrchestrator();
    }

    DubheGameEventService gameEventService() {
        return parts.gameEventService();
    }

    DubheMemorySystem memorySystem() {
        return parts.memorySystem();
    }

    // ---- 运行时动作 ----

    /** 可写的当前作用域；没有存档、没有世界或世界只读时为 {@code null}。 */
    DubheScope currentWritableScope() {
        return writableScope(parts.scopeProvider(), parts.memorySystem());
    }

    /**
     * 当前作用域，不管能不能写。
     *
     * <p>入站投递要先判作用域存在与否，再判可写性：两者回答的问题不同，混成一个会分不清
     * "没有世界"和"这一局不准写"。</p>
     */
    DubheScope scope() {
        return parts.scopeProvider() == null ? null : parts.scopeProvider().currentScope();
    }

    /** 一条事件句进近期对话窗口，成为下一轮的 {@code world_event} 轮次。 */
    void appendHistoryEvent(DubheEventAppend append) {
        appendHistoryEvent(parts.scopeProvider(), parts.memorySystem(), parts.recentDialogue(), append);
    }

    /** 第三方说的话并进近期对话上下文（不占会话、不调模型）。 */
    void recordUtterance(DubheScope scope, DubheRawTurn turn) {
        recordUtterance(parts.recentDialogue(), scope, turn);
    }

    /** 玩家自己开口之前，把事件层压着的话按到达顺序先落成历史。 */
    void flushHeldEventsBeforeUserTurn() {
        DubheGameEventService events = parts.gameEventService();
        if (events != null) {
            events.beforeUserTurn(System.currentTimeMillis());
        }
    }

    /** 启动清理：最后一轮若是没人答的提问，撤掉它。 */
    void pruneUnansweredTail() {
        DubheRecentDialogueSystem dialogue = parts.recentDialogue();
        DubheScope scope = currentWritableScope();
        if (dialogue == null || scope == null) {
            return;
        }
        if (dialogue.pruneUnansweredTail(scope)) {
            DubheActivityLog log = parts.activityLog();
            if (log != null) {
                log.add("history_pruned", "");
            }
        }
    }

    void sweepExpired() {
        parts.llmClient().sweepExpired();
        parts.retrievalClient().sweepExpired();
        parts.maintenanceClient().sweepExpired();
        parts.ragClient().sweepExpired();
    }

    /**
     * 拆掉这次装配。
     *
     * <p>顺序有讲究：服务先撤（停掉的模块不该还能按类型被找到），事件层最先停（它手里压着的话要落成历史），
     * 然后才是输入信号、轮次管道、维护协调、检查点。</p>
     */
    void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        ModuleServiceRegistry services = parts.services();
        if (services != null) {
            unregister(services, DubheActivityLog.class, parts.activityLog());
            unregister(services, DubheRetryService.class, parts.retryService());
            unregister(services, DubheDelegateService.class, parts.delegateService());
            unregister(services, DubheGameEventService.class, parts.gameEventService());
        }
        if (parts.gameEventService() != null) {
            parts.gameEventService().stop(System.currentTimeMillis());
        }
        if (parts.textInputSubscription() != null) {
            parts.textInputSubscription().close();
        }
        if (parts.turnOrchestrator() != null) {
            parts.turnOrchestrator().stop();
        }
        if (parts.maintenanceCoordinator() != null) {
            parts.maintenanceCoordinator().stop();
        }
        if (parts.recentDialogue() != null) {
            parts.recentDialogue().checkpointAll();
        }
        parts.llmClient().clear();
        parts.retrievalClient().clear();
        parts.maintenanceClient().clear();
        parts.ragClient().clear();
        parts.dynamicFactClient().clear();
        if (parts.participantRegistrar() != null) {
            parts.participantRegistrar().unregister();
        }
    }

    // ---- 静态形式：装配过程中图还没成形，这些动作先以函数形式传给被装配的对象 ----

    static DubheScope writableScope(DubheScopeProvider scopeProvider, DubheMemorySystem memorySystem) {
        if (memorySystem == null || scopeProvider == null) {
            return null;
        }
        DubheScope scope = scopeProvider.currentScope();
        return scope != null && scope.writable() ? scope : null;
    }

    static void appendHistoryEvent(DubheScopeProvider scopeProvider, DubheMemorySystem memorySystem,
                                   DubheRecentDialogueSystem recentDialogue, DubheEventAppend append) {
        DubheScope scope = writableScope(scopeProvider, memorySystem);
        if (scope == null || recentDialogue == null || append == null) {
            return;
        }
        String content = append.text();
        if (content.isBlank()) {
            return;
        }
        recentDialogue.append(scope, DubheRawTurn.worldEvent(scope, content, System.currentTimeMillis()));
    }

    static void recordUtterance(DubheRecentDialogueSystem recentDialogue, DubheScope scope, DubheRawTurn turn) {
        if (scope == null || turn == null || recentDialogue == null) {
            return;
        }
        recentDialogue.append(scope, turn);
    }

    /** 委派回执/终态的播报：日志留痕，语音交给注入的通道，这一层从不起措辞。 */
    static void publishDelegateDelivery(DubheRuntimeInputs inputs, DubheDelegateDelivery delivery) {
        if (delivery == null) {
            return;
        }
        inputs.env().logs().info("dubhe.delegate.speech_pending task=" + delivery.taskId()
                + (delivery.utteranceKey() == null ? "" : " key=" + delivery.utteranceKey())
                + (delivery.isAck() ? " ack=true" : " kind=" + delivery.kind().code()));
        if (inputs.delegateSpeech() != null) {
            inputs.delegateSpeech().publish(delivery);
        }
    }

    /** IA 显示这个 participant 用的名字：界面文本，来自语言分片。 */
    static String participantDisplayName(DubheRuntimeInputs inputs) {
        return inputs.eventTexts().render(DubheEventText.of(DubheParticipantRegistrar.DISPLAY_NAME_KEY));
    }

    /** 记忆维护失败：记进账本；重试它就是再触发一次维护。 */
    static void recordFailedMaintenance(DubheFailureCause cause, DubheActivityLog log,
                                        DubheRetryLedger ledger,
                                        DubheScope scope) {
        if (cause == null || cause == DubheFailureCause.CANCELLED) {
            return;
        }
        if (log != null) {
            log.add("memory_failed", cause.code());
        }
        if (ledger == null || scope == null) {
            return;
        }
        ledger.record(scope, DubheRetryEntry
                .memoryMaintenance(scope, cause, cause.code(), System.currentTimeMillis()));
    }

    private static <T> void unregister(ModuleServiceRegistry services, Class<T> type, T instance) {
        if (instance != null) {
            services.unregister(type, instance);
        }
    }
}