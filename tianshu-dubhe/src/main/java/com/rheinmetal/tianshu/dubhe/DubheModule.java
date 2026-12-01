package com.rheinmetal.tianshu.dubhe;

import com.rheinmetal.tianshu.api.IGameEnvironment;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscription;
import com.rheinmetal.tianshu.api.capability.CapabilitySubscriptions;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRegistrationContext;
import com.rheinmetal.tianshu.core.lifecycle.module.ModuleRuntimeContext;
import com.rheinmetal.tianshu.core.lifecycle.module.TianshuManagedModule;
import com.rheinmetal.tianshu.dubhe.agent.delegate.DubheDelegateDeliverySink;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheChatOutputSink;
import com.rheinmetal.tianshu.dubhe.dialogue.output.DubheOutputSettings;
import com.rheinmetal.tianshu.dubhe.dialogue.bridge.DubheSpeechSinks;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguage;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguageProvider;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventSpeechSink;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubheGameEventTextProvider;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheWorldIdentityProvider;
import com.rheinmetal.tianshu.dubhe.shared.storage.DubheStorageConfiguration;
import com.rheinmetal.tianshu.protocol.runtime.ModuleRuntimeAccess;
import com.rheinmetal.tianshu.protocol.status.ModuleStatuses;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * 天枢的模组外壳：只负责"什么时候存在"。
 *
 * <p>这个类刻意只留三件事：身份（id 与它订阅的能力清单）、生命周期（注册 / 装配 / 启动 / 停止 / 销毁）、
 * 以及在这些时刻要发的产品状态。运行时的图在 {@link DubheRuntime}，怎么连起来在
 * {@link DubheRuntimeAssembly}，外部说的话从哪进、落到哪在 {@link DubheInboundRoutes}。</p>
 *
 * <p>这条边界是有代价才换来的：装配与路由都要读一堆设置和环境，于是它们拿的是
 * {@link DubheRuntimeInputs} 这份值，而不是回头问模块——否则模块又会变成什么都不做但什么都知道的对象。</p>
 */
public final class DubheModule implements TianshuManagedModule {
    public static final String MOD_ID = "tianshu_dubhe";
    public static final String MODULE_ID = "module.dubhe";

    /**
     * 装配失败时那条模块状态的语言键。
     *
     * <p>它只说"天枢没起来"，不指路：指路的话（检查密钥/模型）只对织言成立，对天枢是误导。</p>
     */
    private static final String STARTUP_FAILED_KEY = "tianshu.runtime.module.dubhe.startup_failed";

    private final DubheRuntimeInputs inputs;
    private final DubheInboundRoutes routes;
    private DubheRuntime activeRuntime;
    private long lifecycleStatusGeneration;
    private boolean lifecycleActive;

    public DubheModule(IGameEnvironment env, DubheStorageConfiguration storageConfiguration, ModuleRuntimeAccess runtime) {
        this(env, storageConfiguration, runtime, null);
    }

    public DubheModule(IGameEnvironment env, DubheStorageConfiguration storageConfiguration, ModuleRuntimeAccess runtime, DubheWorldIdentityProvider worldIdentityProvider) {
        this(env, storageConfiguration, runtime, worldIdentityProvider, null, DubheAssistantSettings.DEFAULT, DubheOutputSettings.DEFAULT, DubheChatOutputSink.NOOP);
    }

    public DubheModule(
            IGameEnvironment env,
            DubheStorageConfiguration storageConfiguration,
            ModuleRuntimeAccess runtime,
            DubheWorldIdentityProvider worldIdentityProvider,
            DubhePromptLanguageProvider promptLanguageProvider,
            DubheAssistantSettings assistantSettings,
            DubheOutputSettings outputSettings,
            DubheChatOutputSink chatOutputSink
    ) {
        this(env, storageConfiguration, runtime, worldIdentityProvider, promptLanguageProvider, assistantSettings, DubheRuntimePolicy.defaults(), outputSettings, chatOutputSink);
    }

    public DubheModule(
            IGameEnvironment env,
            DubheStorageConfiguration storageConfiguration,
            ModuleRuntimeAccess runtime,
            DubheWorldIdentityProvider worldIdentityProvider,
            DubhePromptLanguageProvider promptLanguageProvider,
            DubheAssistantSettings assistantSettings,
            DubheRuntimePolicy runtimePolicy,
            DubheOutputSettings outputSettings,
            DubheChatOutputSink chatOutputSink
    ) {
        this(env, storageConfiguration, runtime, worldIdentityProvider, promptLanguageProvider, assistantSettings,
                runtimePolicy, outputSettings, chatOutputSink, null, null);
    }

    /**
     * @param delegateSpeech voice channel for delegation lines; {@code null} keeps the diagnostic only
     * @param eventSpeech    voice channel for game event sentences; {@code null} keeps the diagnostic only
     */
    public DubheModule(
            IGameEnvironment env,
            DubheStorageConfiguration storageConfiguration,
            ModuleRuntimeAccess runtime,
            DubheWorldIdentityProvider worldIdentityProvider,
            DubhePromptLanguageProvider promptLanguageProvider,
            DubheAssistantSettings assistantSettings,
            DubheRuntimePolicy runtimePolicy,
            DubheOutputSettings outputSettings,
            DubheChatOutputSink chatOutputSink,
            DubheDelegateDeliverySink delegateSpeech,
            DubheEventSpeechSink eventSpeech
    ) {
        this(env, storageConfiguration, runtime, worldIdentityProvider, promptLanguageProvider, assistantSettings,
                runtimePolicy, outputSettings, chatOutputSink, delegateSpeech, eventSpeech, null);
    }

    /**
     * @param eventTexts language table the event layer renders through; {@code null} renders nothing, which
     *                   makes every event fall back to its kind code — the wiring always passes the real one
     */
    public DubheModule(
            IGameEnvironment env,
            DubheStorageConfiguration storageConfiguration,
            ModuleRuntimeAccess runtime,
            DubheWorldIdentityProvider worldIdentityProvider,
            DubhePromptLanguageProvider promptLanguageProvider,
            DubheAssistantSettings assistantSettings,
            DubheRuntimePolicy runtimePolicy,
            DubheOutputSettings outputSettings,
            DubheChatOutputSink chatOutputSink,
            DubheDelegateDeliverySink delegateSpeech,
            DubheEventSpeechSink eventSpeech,
            DubheGameEventTextProvider eventTexts
    ) {
        this.inputs = new DubheRuntimeInputs(
                env,
                new DubheProtocolAdapter(runtime),
                storageConfiguration,
                worldIdentityProvider,
                promptLanguageProvider == null
                        ? DubhePromptLanguageProvider.fixed(DubhePromptLanguage.EN_US) : promptLanguageProvider,
                assistantSettings == null ? DubheAssistantSettings.DEFAULT : assistantSettings,
                runtimePolicy == null ? DubheRuntimePolicy.defaults() : runtimePolicy,
                outputSettings == null ? DubheOutputSettings.DEFAULT : outputSettings,
                chatOutputSink == null ? DubheChatOutputSink.NOOP : chatOutputSink,
                // Integrate with the speech module when it is installed, stay silent otherwise.
                DubheSpeechSinks.forRuntime(runtime),
                delegateSpeech,
                eventSpeech,
                eventTexts == null ? DubheGameEventTextProvider.NONE : eventTexts);
        this.routes = new DubheInboundRoutes(inputs, () -> activeRuntime);
    }

    @Override
    public String moduleId() {
        return MODULE_ID;
    }

    /** 接上入站口子。装配还没发生，口子先开着——它们只会在有运行时之后落到地方。 */
    @Override
    public void register(ModuleRegistrationContext context) {
        routes.register();
    }

    @Override
    public void prepare(ModuleRuntimeContext context) {
        if (activeRuntime != null) {
            return;
        }
        // 两条腿各说各的：模块状态说的是"天枢的健康与生命周期"，这条产品活动说的是"玩家现在能不能用"。
        // 映迹不从模块状态反推画面，所以"准备中"必须由这里显式发出去。
        inputs.adapter().publishLoadingActivity(true);
        lifecycleStatusGeneration++;
        lifecycleActive = true;
        inputs.adapter().publishModuleStatus(ModuleStatuses.lifecycleStarting(moduleId(), lifecycleStatusGeneration));
        try {
            activeRuntime = DubheRuntimeAssembly.assemble(inputs, context, routes);
            inputs.adapter().publishModuleStatus(ModuleStatuses.lifecycleReady(moduleId(), lifecycleStatusGeneration));
        } catch (RuntimeException failure) {
            // 装配失败只留观察用的模块状态，不发产品状态：映迹的 ERROR 只有一句"检查密钥/服务地址/向量模型"，
            // 用在这里会把玩家指向无关的东西；而且装配抛异常的模块不会进"已准备"列表，stop()/destroy()
            // 永远不会被调，那条提示也就收不回来，只能等 TTL 到期。
            inputs.adapter().publishModuleStatus(ModuleStatuses.lifecycleFailed(
                    moduleId(), STARTUP_FAILED_KEY, lifecycleStatusGeneration));
            throw failure;
        } finally {
            // LinkageError 不经过上面的 catch，但两种情况下装配都已经结束：LOADING 必须收起，
            // 否则它要挂到 TTL 到期——模块不在已准备列表里，停机时没人替它收尾。
            inputs.adapter().publishLoadingActivity(false);
        }
    }

    @Override
    public void start(ModuleRuntimeContext context) {
        CapabilitySubscriptions.declare(MOD_ID, playerToolSubscription());
        DubheRuntime current = activeRuntime;
        if (current == null) {
            return;
        }
        current.sweepExpired();
        // 上一次退出或崩溃留下的最后一问：没人答就撤掉，否则它会成为下一轮对话的开头。
        current.pruneUnansweredTail();
    }

    @Override
    public void stop() {
        CapabilitySubscriptions.withdraw(MOD_ID);
        DubheRuntime current = activeRuntime;
        activeRuntime = null;
        if (current != null) {
            current.stop();
        }
        if (lifecycleActive) {
            lifecycleActive = false;
            inputs.adapter().publishModuleStatus(
                    ModuleStatuses.lifecycleStopped(moduleId(), lifecycleStatusGeneration));
        }
        // 停机不留尾巴：一条没被收起的"准备中"会跟着玩家离开这个世界。
        inputs.adapter().publishLoadingActivity(false);
    }

    @Override
    public void destroy() {
        stop();
    }

    /**
     * 本模块订阅的宿主工具清单。
     *
     * <p>白名单在资源里而不是代码里：订阅什么是一项数据决定，改它不该改这个类。</p>
     */
    static CapabilitySubscription playerToolSubscription() {
        try (var stream = DubheModule.class.getResourceAsStream("/tianshu_dubhe/player-tool-subscriptions.txt")) {
            if (stream == null) {
                throw new IllegalStateException("Missing player tool subscriptions");
            }
            var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return CapabilitySubscription.only(reader.lines().filter(line -> !line.isBlank())
                    .map(CapabilityId::parse).toArray(CapabilityId[]::new));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
