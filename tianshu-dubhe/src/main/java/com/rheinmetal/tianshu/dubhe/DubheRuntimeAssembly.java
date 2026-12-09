package com.rheinmetal.tianshu.dubhe;

import com.rheinmetal.tianshu.api.assembly.InputSignals;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRuntimeContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleServiceRegistry;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextBudget;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextCollector;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheMemoryWindowPolicy;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheRuntimeLlmBudgetResolver;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateEventLedger;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegatePromptRepository;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateRegistry;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateService;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegationTool;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheSpecialistCatalogue;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheLlmAgentCompactor;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmPrimitiveClient;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmPromptRequestBuilder;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRagClient;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentContextBudget;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillRegistry;
import com.rheinmetal.tianshu.dubhe.agent.skill.book.DubheBookSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.definition.DubheSkillPackageResourceLoader;
import com.rheinmetal.tianshu.dubhe.agent.skill.host.DubheHostToolSkills;
import com.rheinmetal.tianshu.dubhe.agent.skill.capability.DubheCapabilityTools;
import com.rheinmetal.tianshu.dubhe.agent.skill.notes.DubheNotesSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.relay.DubheRelaySkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.wiki.DubheWikiSkill;
import com.rheinmetal.tianshu.dubhe.core.maintenance.DubheRuntimeMaintenanceCoordinator;
import com.rheinmetal.tianshu.dubhe.dialogue.activity.DubheActivityLog;
import com.rheinmetal.tianshu.dubhe.dialogue.currentinput.DubheDialogueInputMapper;
import com.rheinmetal.tianshu.dubhe.dialogue.currentinput.DubheInputNormalizer;
import com.rheinmetal.tianshu.dubhe.dialogue.gamecontext.DubheDynamicFactClient;
import com.rheinmetal.tianshu.dubhe.dialogue.gamecontext.DubheDynamicKnowledgeFormatter;
import com.rheinmetal.tianshu.dubhe.dialogue.gamecontext.DubheGameContextKnowledgePlanner;
import com.rheinmetal.tianshu.dubhe.dialogue.gamecontext.DubheSharedKnowledgePlanner;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheOutputProcessor;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubhePresenceReplyOutput;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheReplyTextRepository;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePendingWorkPromptContributor;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptContributor;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptOrchestrator;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptResourceRepository;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheAccessController;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheDialogueGateway;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheSessionController;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTurnActivityRecorder;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTurnOrchestrator;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTurnStatusPublisher;
import com.rheinmetal.tianshu.dubhe.module.memory.DubheMemorySystem;
import com.rheinmetal.tianshu.dubhe.module.memory.maintenance.DubheMemoryMaintenanceService;
import com.rheinmetal.tianshu.dubhe.module.memory.maintenance.DubheMemoryTaskPromptRepository;
import com.rheinmetal.tianshu.dubhe.module.memory.retrieval.DubheMemoryRetriever;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRawTurnCheckpointStore;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRecentDialogueSystem;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventSettings;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventSpeechSink;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheFailureCause;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryLedger;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryLedgerStore;
import com.rheinmetal.tianshu.dubhe.shared.failure.DubheRetryService;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubheGameEventService;
import com.rheinmetal.tianshu.dubhe.shared.scope.DefaultDubheScopeProvider;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScopeProvider;
import com.rheinmetal.tianshu.dubhe.shared.storage.DubheJsonStore;
import com.rheinmetal.tianshu.dubhe.shared.storage.DubheStorageLayout;
import com.rheinmetal.tianshu.presence.PresenceReplyPublisher;

import java.util.ArrayList;
import java.util.List;

/**
 * 天枢的一次装配：把内存、近期对话、提示词、代理、输出、事件、委派这一整张图连起来。
 *
 * <p>它是一段直线：只建对象、只接线，不判断业务、不读设置（设置由传入的 inputs 提供）。
 * 所有局部变量都留在方法里，装配完成才一次性交给 {@link DubheRuntime}——这样半途抛异常时
 * 不会留下一个"装了一半"的模块：要么拿到可用的运行时，要么什么都没有。</p>
 *
 * <p>为什么单独一个类：装配是"这么多东西怎么接"的知识，生命周期是"什么时候存在"的知识，
 * 两者变更的理由不同，混在一个文件里会让那个文件既当容器又当流程。</p>
 */
final class DubheRuntimeAssembly {

    /**
     * 通用专席：路由判不出时落到它，路由到别的专席时它也一定在目录里。
     *
     * <p>它不是"默认技能"，而是"办事的基本盘"——读哪本说明书都还需要它那套通用策略（先只读确认、
     * 全权动作要确认）。所以它不随路由消失，否则标错一次专席就连基本规矩都丢了。</p>
     */
    private static final String GENERAL_SPECIALIST_ID = "task";

    /**
     * 构造期兜底上下文预算。
     *
     * <p>真实预算每轮由 {@code DubheTurnOrchestrator -> DubheRuntimeLlmBudgetResolver.resolveContextBudget
     * -> fromSnapshot -> DubheMemoryWindowPolicy.fromBudget} 解析并覆盖它；这一份只服务
     * "第一轮之前"和"解析失败时"，因此它必须是契约下限，不能是乐观估计。</p>
     */
    private static final DubheMemoryWindowPolicy CONSTRUCTION_FALLBACK_POLICY = DubheMemoryWindowPolicy.DEFAULT;

    private DubheRuntimeAssembly() {
    }

    static DubheRuntime assemble(DubheRuntimeInputs inputs, ModuleRuntimeContext context, DubheInboundRoutes routes) {
        DubheActivityLog activityLog = new DubheActivityLog();
        // 重投是这一层的事，诊断也跟着走这里：谁在重投、投第几遍、等多久，必须能从日志看出来。
        DubheLlmClient llmClient = new DubheLlmClient(inputs.adapter(), inputs.env() == null ? null : inputs.env().diagnostics());
        DubheTurnStatusPublisher turnStatusPublisher = new DubheTurnStatusPublisher(inputs.adapter());
        turnStatusPublisher.observeFailures(new DubheTurnActivityRecorder(activityLog));
        DubheLlmPrimitiveClient retrievalClient =
                new DubheLlmPrimitiveClient(inputs.adapter(), inputs.runtimePolicy().retrievalPrimitiveTimeoutMillis());
        DubheLlmPrimitiveClient maintenanceClient =
                new DubheLlmPrimitiveClient(inputs.adapter(), inputs.runtimePolicy().maintenancePrimitiveTimeoutMillis());
        DubheLlmRagClient ragClient = new DubheLlmRagClient(inputs.adapter(), inputs.runtimePolicy().ragTimeoutMillis());
        DubheStorageLayout storageLayout = new DubheStorageLayout(inputs.storageConfiguration());
        DubheJsonStore jsonStore = new DubheJsonStore(inputs.env());
        // 失败账本要早于它的记账点建好：记忆维护会往里记；轮次只写日志、不记账。
        DubheRetryLedger retryLedger = new DubheRetryLedger(new DubheRetryLedgerStore(storageLayout, jsonStore));

        DubheScopeProvider scopeProvider = inputs.worldIdentityProvider() == null
                ? new DefaultDubheScopeProvider(inputs.env())
                : new DefaultDubheScopeProvider(inputs.worldIdentityProvider());
        // 记忆系统只从策略里读 shortTermChatBlockLimit，而 fromSnapshot 原样带过这个字段，
        // 所以这里用构造期值是对的：它不需要每轮刷新。
        DubheMemorySystem memorySystem = new DubheMemorySystem(storageLayout, jsonStore, CONSTRUCTION_FALLBACK_POLICY);
        DubheRawTurnCheckpointStore rawTurnCheckpointStore = new DubheRawTurnCheckpointStore(storageLayout, jsonStore);
        // 近期对话窗口依赖真实窗口大小，所以它从兜底策略起步，每轮解析后由 orchestrator.applyWindowPolicy 重新指向。
        DubheRecentDialogueSystem recentDialogue =
                new DubheRecentDialogueSystem(CONSTRUCTION_FALLBACK_POLICY, retrievalClient::countMessageTokens, rawTurnCheckpointStore);

        DubheMemoryTaskPromptRepository memoryTaskPrompts =
                new DubheMemoryTaskPromptRepository(storageLayout, inputs.promptLanguageProvider());
        DubheMemoryMaintenanceService maintenanceService = new DubheMemoryMaintenanceService(
                inputs.adapter(),
                memorySystem,
                recentDialogue,
                llmClient,
                maintenanceClient,
                ragClient,
                memoryTaskPrompts,
                inputs.assistantSettings()::chatThinkingEnabled);
        maintenanceService.observeFailures(new DubheMemoryMaintenanceService.MaintenanceObserver() {
            @Override
            public void onMaintenanceFailed(DubheFailureCause cause) {
                DubheRuntime.recordFailedMaintenance(cause, activityLog, retryLedger,
                        DubheRuntime.writableScope(scopeProvider, memorySystem));
            }

            @Override
            public void onMaintenanceCompleted() {
                DubheScope scope = DubheRuntime.writableScope(scopeProvider, memorySystem);
                if (scope != null) {
                    retryLedger.resolve(scope);
                }
                activityLog.add("memory_completed", "");
            }
        });
        DubheRuntimeMaintenanceCoordinator maintenanceCoordinator =
                new DubheRuntimeMaintenanceCoordinator(maintenanceService);

        DubheMemoryRetriever memoryRetriever = new DubheMemoryRetriever(memorySystem, ragClient);
        DubheContextCollector contextCollector = new DubheContextCollector(memorySystem, recentDialogue);
        DubhePromptResourceRepository promptRepository =
                new DubhePromptResourceRepository(storageLayout, jsonStore);
        // 一张注册表同时服务提示词（在办列表）与委派服务（票据），"还在办"和"已办结"因此不可能对不上。
        // 它建在 orchestrator 之前，因为提示词要用它。
        DubheDelegateRegistry delegateRegistry = new DubheDelegateRegistry();
        DubheGameContextKnowledgePlanner knowledgePlanner = new DubheSharedKnowledgePlanner(ragClient);
        List<DubhePromptContributor> promptContributors = new ArrayList<>(
                DubhePromptOrchestrator.defaultContributors(knowledgePlanner));
        promptContributors.add(new DubhePendingWorkPromptContributor(delegateRegistry));
        DubhePromptOrchestrator promptOrchestrator = new DubhePromptOrchestrator(
                promptRepository,
                inputs.promptLanguageProvider(),
                knowledgePlanner,
                promptContributors);
        DubheContextBudget contextBudget = DubheContextBudget.fromPolicy(CONSTRUCTION_FALLBACK_POLICY);
        DubheLlmPromptRequestBuilder llmRequestBuilder =
                new DubheLlmPromptRequestBuilder(promptOrchestrator, inputs.assistantSettings(), () -> DubheSkillPackageResourceLoader
                        .loadBuiltinDefinitions().stream()
                        .map(definition -> new DubheDelegationTool.Target(
                                definition.metadata().name(), definition.metadata().description()))
                        .toList());
        DubheRuntimeLlmBudgetResolver budgetResolver =
                new DubheRuntimeLlmBudgetResolver(retrievalClient, CONSTRUCTION_FALLBACK_POLICY);
        DubheDynamicFactClient dynamicFactClient = new DubheDynamicFactClient(
                inputs.adapter(),
                new DubheDynamicKnowledgeFormatter(promptRepository, inputs.promptLanguageProvider()),
                inputs.runtimePolicy().dynamicFactTimeoutMillis());
        DubheSessionController sessionController = new DubheSessionController(routes.channel());
        // 输出层自己解析兜底话术，所以它拿的是与提示词侧同一个语言源（都在资源里，绝不在 Java 里）。
        DubheReplyTextRepository replyTexts = new DubheReplyTextRepository(inputs.promptLanguageProvider());
        DubheOutputProcessor outputProcessor = new DubheOutputProcessor(
                inputs.adapter(), inputs.outputSettings(), inputs.chatOutputSink(), replyTexts, inputs.speechSink(),
                new DubhePresenceReplyOutput(new PresenceReplyPublisher(inputs.adapter().runtimeAccess(), DubheModule.MODULE_ID),
                        inputs.eventTexts()::text, inputs.outputSettings()));

        DubheSkillRegistry skillRegistry = skillRegistry(inputs, replyTexts);
        DubheDelegatePromptRepository delegatePrompts = new DubheDelegatePromptRepository(inputs.promptLanguageProvider());
        // 专席 = 内置技能包。候选与说明直接取自包本身，不另写一份花名册：加一个专席就是加一个包。
        // 谁办这件事由 Chat 在委托时点名（G96），这里只负责把 id 换成目录。
        java.util.LinkedHashSet<String> specialistIds = DubheSkillPackageResourceLoader.loadBuiltinDefinitions()
                .stream()
                .map(definition -> definition.metadata().name())
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        DubheSpecialistCatalogue specialists = new DubheSpecialistCatalogue(
                specialistIds, GENERAL_SPECIALIST_ID, delegatePrompts);
        DubheAgentContextBudget agentBudget =
                DubheAgentContextBudget.forWindow(CONSTRUCTION_FALLBACK_POLICY.tier().maxTokens());
        DubheDelegateService delegateService = new DubheDelegateService(
                llmClient::submitDetached,
                delegateRegistry,
                delegatePrompts,
                agentBudget,
                skillRegistry,
                new DubheLlmAgentCompactor(llmClient::submitDetached, delegatePrompts),
                new DubheDelegateEventLedger(),
                append -> DubheRuntime.appendHistoryEvent(scopeProvider, memorySystem, recentDialogue, append),
                inputs.adapter()::submitDelegateRun,
                delivery -> DubheRuntime.publishDelegateDelivery(inputs, delivery),
                inputs.env().logs(),
                System::currentTimeMillis,
                inputs.assistantSettings().autonomyConsent(),
                () -> DubheHostToolSkills.fromCatalog(agentCaller(inputs)),
                specialists, taskId -> DubheNotesSkill.purge(notesRoot(inputs), taskId));

        DubheTurnOrchestrator turnOrchestrator = new DubheTurnOrchestrator(
                scopeProvider,
                new DubheDialogueInputMapper(),
                new DubheInputNormalizer(),
                maintenanceCoordinator,
                dynamicFactClient,
                contextCollector,
                llmRequestBuilder,
                contextBudget,
                budgetResolver,
                llmClient,
                sessionController,
                memorySystem,
                recentDialogue,
                outputProcessor,
                memoryRetriever,
                turnStatusPublisher,
                inputs.assistantSettings().allowInterruption(),
                context.diagnostics(),
                inputs.adapter()::submitAgentTurn,
                delegateService);
        // 事件层是这一层唯一的判定入口：档位、名单、类别、两处暂存都在它那里。
        // 它的历史出口就写近期对话窗口（与第三方话语同一个落点），这一层从不起措辞。
        // 它排在网关之前：网关要在玩家开口前把事件层压着的话落成历史。
        DubheGameEventService gameEventService = new DubheGameEventService(
                append -> DubheRuntime.appendHistoryEvent(scopeProvider, memorySystem, recentDialogue, append),
                inputs.eventSpeech() == null ? DubheEventSpeechSink.NOOP : inputs.eventSpeech(),
                inputs.eventTexts(),
                eventSettings(inputs, turnOrchestrator),
                inputs.env().logs());
        // 订阅就是开关：平台只有在有人听的时候才打开输入条，所以关掉意味着这个键什么都不做，
        // 而不是"打开一个话无处可去的输入条"。
        InputSignals.Subscription textInputSubscription = inputs.assistantSettings().textInputEnabled()
                ? InputSignals.subscribe(InputSignals.TEXT_SUBMITTED, routes::onTypedLine)
                : null;
        DubheDialogueGateway dialogueGateway = new DubheDialogueGateway(
                new DubheAccessController(), turnOrchestrator, turnStatusPublisher,
                () -> gameEventService.beforeUserTurn(System.currentTimeMillis()));
        DubheParticipantRegistrar participantRegistrar = new DubheParticipantRegistrar(
                routes.channel(), inputs.assistantSettings(), () -> DubheRuntime.participantDisplayName(inputs));
        participantRegistrar.register();

        ModuleServiceRegistry services = context.services();
        services.register(DubheGameEventService.class, gameEventService);
        services.register(DubheDelegateService.class, delegateService);
        DubheRetryService retryService = new DubheRetryService(retryLedger, scopeProvider,
                retryAction(maintenanceCoordinator, activityLog, scopeProvider, memorySystem));
        services.register(DubheRetryService.class, retryService);
        services.register(DubheActivityLog.class, activityLog);

        DubheRuntime.Parts parts = new DubheRuntime.Parts(
                scopeProvider,
                memorySystem,
                recentDialogue,
                dialogueGateway,
                turnOrchestrator,
                delegateService,
                gameEventService,
                retryService,
                activityLog,
                maintenanceCoordinator,
                llmClient,
                retrievalClient,
                maintenanceClient,
                ragClient,
                dynamicFactClient,
                textInputSubscription,
                participantRegistrar,
                services);
        return new DubheRuntime(inputs, parts);
    }

    /** 技能目录：技能包、共享技能读取、手册、Wiki、转办。新增技能只改这里，不改代理循环。 */
    private static DubheSkillRegistry skillRegistry(DubheRuntimeInputs inputs, DubheReplyTextRepository replyTexts) {
        DubheSkillRegistry registry = new DubheSkillRegistry();
        // 技能包（SKILL.md + references）：目录里只有元数据，调用时才读正文。
        for (var packageSkill : DubheSkillPackageResourceLoader.loadBuiltin()) {
            registry.register(packageSkill);
        }
        // 平台技能正文由宿主工具 minecraft_capability_read 读（平台对模组常驻可见，不看订阅），
        // 因此这里不再包一层 read-shared-skill：那只是同一个调用的第二个壳。
        // 已装模组自带的手册：不联网的第一站，内容和玩家正在跑的版本天然一致。
        registry.register(DubheBookSkill.skill(inputs.promptLanguageProvider()));
        // 原版内容：手册之后，Wiki 是唯一成文来源。
        registry.register(DubheWikiSkill.skill(inputs.promptLanguageProvider()));
        registry.register(new DubheRelaySkill(
                () -> agentCaller(inputs),
                inputs.assistantSettings().autonomyConsent(), replyTexts).skill());
        // 能力面只有两条信封（G91）：read 查说明、call 执行；能力本身不进目录。
        // 可见性由订阅决定，这里不另设名单——同一份订阅既管工具列表也管文档阅读。
        DubheCapabilityTools.skills(() -> agentCaller(inputs)).forEach(registry::register);
        // 上下文的口与入口（G95）：长材料写出去、需要时取回来，不靠一直占着窗口。
        DubheNotesSkill.skills(notesRoot(inputs))
                .forEach(registry::register);
        return registry;
    }

    /** 任务外存的根：技能按任务分子目录写，服务在任务结束时整份删掉（G95）。 */
    private static java.nio.file.Path notesRoot(DubheRuntimeInputs inputs) {
        return new DubheStorageLayout(inputs.storageConfiguration()).root().resolve("notes");
    }

    /**
     * 天枢以代理身份调宿主工具时的调用方身份。
     *
     * <p>{@code operator=false} 是设计而不是疏忽：需要 op 的动作走 {@code command.run} 的一次性令牌，
     * 由真人批，而不是让代理自己具备 op 身份。</p>
     */
    private static ToolCaller agentCaller(DubheRuntimeInputs inputs) {
        return ToolCaller.agent(DubheModule.MOD_ID, false, inputs.assistantSettings().autonomy());
    }

    /** 事件层的可调项：打断许可来自玩家设置，忙信号来自真实的在办轮次。 */
    private static DubheEventSettings eventSettings(DubheRuntimeInputs inputs, DubheTurnOrchestrator orchestrator) {
        return new DubheEventSettings() {
            @Override
            public boolean allowInterruption() {
                return inputs.assistantSettings().allowInterruption();
            }

            @Override
            public boolean busy() {
                return orchestrator != null && orchestrator.hasActiveTurn();
            }
        };
    }

    /**
     * 后台工作唯一的重试方式：再触发一次记忆维护。
     *
     * <p>对话不在这张表里——问一次没成，玩家自己会再问一次，那才是新的对话；给它一个"重放上一问"的按钮，
     * 等于让天枢替玩家决定该问什么。</p>
     */
    private static DubheRetryService.DubheRetryAction retryAction(
            DubheRuntimeMaintenanceCoordinator coordinator,
            DubheActivityLog activityLog,
            DubheScopeProvider scopeProvider,
            DubheMemorySystem memorySystem) {
        return entry -> {
            DubheScope scope = DubheRuntime.writableScope(scopeProvider, memorySystem);
            if (coordinator == null || scope == null) {
                return false;
            }
            boolean accepted = coordinator.requestMaintenanceNow(scope);
            if (accepted) {
                activityLog.add("retry_retried", entry == null ? "" : entry.cause().code());
            }
            return accepted;
        };
    }
}
