package com.rheinmetal.tianshu.dubhe;

import com.rheinmetal.tianshu.api.diagnostics.DiagnosticEvent;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticPrivacy;
import com.rheinmetal.tianshu.api.diagnostics.DiagnosticSeverity;
import com.rheinmetal.tianshu.dubhe.dialogue.bridge.DubheDialogueChannel;
import com.rheinmetal.tianshu.dubhe.dialogue.bridge.DubheDialogueChannels;
import com.rheinmetal.tianshu.dubhe.dialogue.input.DubheDialogueInput;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheDialogueGateway;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTurnOrchestrator;
import com.rheinmetal.tianshu.dubhe.dialogue.turn.DubheTypedTurnEnvelope;
import com.rheinmetal.tianshu.dubhe.module.memory.DubheDialogueContextInputMapper;
import com.rheinmetal.tianshu.dubhe.module.memory.DubhePresenceChatMessageMapper;
import com.rheinmetal.tianshu.dubhe.module.memory.DubhePresenceWorldEventMapper;
import com.rheinmetal.tianshu.dubhe.shared.contract.DialogueContextInputPayload;
import com.rheinmetal.tianshu.dubhe.shared.contract.DubheWorldEventPayload;
import com.rheinmetal.tianshu.dubhe.shared.event.DubheEventClass;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubheGameEventService;
import com.rheinmetal.tianshu.dubhe.shared.producer.DubhePresenceEventMapper;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.presence.payload.PresenceWorldEventPayload;
import com.rheinmetal.tianshu.protocol.TianshuEnvelope;
import com.rheinmetal.tianshu.protocol.runtime.ProtocolContext;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 入站：外部世界对天枢说的每一句话，从哪个口进来、进来之后落到哪里。
 *
 * <p>五条口子各有各的落点，而"一条事实只有一个落点"是这一层的规矩：</p>
 * <ul>
 *   <li>对话投递（要回答）→ 轮次网关；</li>
 *   <li>文字输入（玩家按了文字键）→ 轮次；</li>
 *   <li>映迹世界事件 → 能翻成事件类型的进事件层，聊天进近期对话，其余作为记忆附件；</li>
 *   <li>上下文投递（别人说的话）→ 只进近期对话，不调模型、不占会话、不经过仲裁；</li>
 *   <li>事件投递（外部模块渲染好的一句话）→ 事件层，与内建事件走同一条判定路径。</li>
 * </ul>
 *
 * <p>它只通过 {@link Supplier} 看运行时：注册发生在装配之前，那时运行时还不存在；
 * 用读口而不是持有实例，正好表达"这条口子一直开着，但只在有运行时之后才落到地方"。</p>
 */
final class DubheInboundRoutes {

    /** 文字输入的一轮只在这段时间内值得回答，与语音路径的窗口一致。 */
    private static final long TYPED_TURN_TIMEOUT_MILLIS = 30_000L;

    private final DubheRuntimeInputs inputs;
    private final Supplier<DubheRuntime> currentRuntime;
    private final DubhePresenceChatMessageMapper chatMessageMapper = new DubhePresenceChatMessageMapper();
    private final DubheDialogueContextInputMapper contextInputMapper = new DubheDialogueContextInputMapper();
    private final DubhePresenceWorldEventMapper worldEventMapper = new DubhePresenceWorldEventMapper();
    private DubheDialogueChannel channel = DubheDialogueChannel.NONE;

    DubheInboundRoutes(DubheRuntimeInputs inputs, Supplier<DubheRuntime> currentRuntime) {
        this.inputs = inputs;
        this.currentRuntime = currentRuntime;
    }

    /** 装配要用的对话通道：它由这条入站口拥有，装配只读它去建会话控制器与 participant。 */
    DubheDialogueChannel channel() {
        return channel;
    }

    /** 接上四条口子。对话通道本身决定"装没装对话域"，因此它是可选的那一条。 */
    void register() {
        channel = DubheDialogueChannels.forRuntime(inputs.adapter());
        channel.openInbound(this::handleDialogueInput);
        inputs.adapter().registerContextInputCapability(this::handleContextInput);
        inputs.adapter().registerEventInputCapability(this::handleEventInput);
        inputs.adapter().subscribePresenceWorldEvents(this::handlePresenceWorldEvent);
    }

    /**
     * 玩家按下文字键、写完、提交。
     *
     * <p>没有词语识别，所以没有对象匹配、没有修复形态：这句话原样使用。世界由轮次运行时自己采集，
     * 因此这份输入不带上下文快照。</p>
     */
    void onTypedLine(String text) {
        DubheRuntime runtime = currentRuntime.get();
        if (runtime == null || text == null || text.isBlank()) {
            return;
        }
        DubheTurnOrchestrator orchestrator = runtime.turnOrchestrator();
        DubheScope scope = runtime.currentWritableScope();
        if (orchestrator == null || scope == null) {
            return;
        }
        DubheDialogueInput input = DubheDialogueInput.typed(
                scope.sharedUserId(), text, System.currentTimeMillis() + TYPED_TURN_TIMEOUT_MILLIS);
        orchestrator.startTurn(DubheTypedTurnEnvelope.selfEnvelope(input), input);
    }

    /** 一次已经由桥翻成本模块输入类型的对话投递；只有装了对话域才会走到这里。 */
    private void handleDialogueInput(TianshuEnvelope envelope, DubheDialogueInput input, ProtocolContext context)
            throws Exception {
        DubheRuntime runtime = currentRuntime.get();
        DubheDialogueGateway gateway = runtime == null ? null : runtime.dialogueGateway();
        if (gateway == null) {
            context.fail(envelope.envelopeId(), "DUBHE_NOT_READY", "AX runtime is not prepared", null);
            return;
        }
        inputs.env().diagnostics().publish(DiagnosticEvent.now(
                DubheModule.MODULE_ID,
                "DIALOGUE_DELIVERY",
                DiagnosticSeverity.INFO,
                DiagnosticPrivacy.RAW_CONTENT,
                Map.of(
                        "sessionId", input.sessionId(),
                        "turnId", input.turnId(),
                        "text", input.text()
                )
        ));
        gateway.handleDelivery(envelope, input, context);
    }

    private void handlePresenceWorldEvent(TianshuEnvelope envelope, ProtocolContext context) {
        if (!(envelope.payload() instanceof PresenceWorldEventPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "AX presence world event payload is invalid", null);
            return;
        }
        DubheRuntime runtime = currentRuntime.get();
        DubheScope scope = runtime == null ? null : runtime.scope();
        if (PresenceWorldEventPayload.EVENT_CHAT_MESSAGE.equals(payload.eventType())) {
            // 一条聊天是"有人说了话"，不是"要记住的事实"：它属于近期对话。
            if (runtime != null && scope != null && scope.writable()) {
                chatMessageMapper.turns(scope, payload).forEachOrdered(turn -> runtime.recordUtterance(scope, turn));
            }
            context.complete(envelope.envelopeId());
            return;
        }
        // 一条事实只有一个落点：能翻成事件类型的走事件层（它自己写历史，并按档位决定出不出声），
        // 其余类型作为记忆附件留给压缩链路。一个载荷带一秒窗口的多组出现，合成一行提交。
        Optional<DubhePresenceEventMapper.Batch> batch = DubhePresenceEventMapper.batch(payload);
        if (batch.isPresent()) {
            DubheGameEventService events = runtime == null ? null : runtime.gameEventService();
            if (events != null && !events.closed()) {
                events.submitBatch(envelope.header().sourceId(), batch.get(), System.currentTimeMillis());
            }
            context.complete(envelope.envelopeId());
            return;
        }
        if (runtime != null && scope != null && scope.writable()) {
            runtime.memorySystem().appendAttachedWorldEvent(scope, worldEventMapper.map(scope, payload));
        }
        context.complete(envelope.envelopeId());
    }

    /**
     * 上下文型投递：只把第三方话语并入近期对话上下文，不调用模型、不产生语音、不占用会话，
     * 也不经过仲裁。需要回答的输入必须走 {@code AX.DIALOGUE_INPUT}。
     */
    private void handleContextInput(TianshuEnvelope envelope, ProtocolContext context) {
        if (!(envelope.payload() instanceof DialogueContextInputPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "AX context input payload is invalid", null);
            return;
        }
        DubheRuntime runtime = currentRuntime.get();
        DubheScope scope = runtime == null ? null : runtime.currentWritableScope();
        if (scope == null) {
            // 没有可写作用域时不能"接受但不写"：静默成功会让投递方以为话语已经进了历史。
            context.fail(envelope.envelopeId(), "DUBHE_NOT_READY", "AX context input has no writable scope", null);
            return;
        }
        if (!payload.messageText().isBlank()) {
            runtime.recordUtterance(scope, contextInputMapper.map(scope, envelope.header().sourceId(), payload));
        }
        context.complete(envelope.envelopeId());
    }

    /**
     * 事件型投递：外部模块给一句自己渲染好的世界事件，加一个它希望的行为。
     *
     * <p>本模块不认这句话的措辞，只做清洗并把它交给事件层，因此它和内建事件走同一条判定路径：
     * 行为先被翻译成档位声明，再由频率修正、名单与类别决定最终是立即出声 / 等冷却 / 只进历史 / 丢弃。
     * 频率不对外暴露：只有内置采集层知道"这个 kind 多久一次"。</p>
     *
     * <p>没有运行中的事件层就拒绝，不静默接受：投递方必须知道这次没落地。</p>
     */
    private void handleEventInput(TianshuEnvelope envelope, ProtocolContext context) {
        if (!(envelope.payload() instanceof DubheWorldEventPayload payload)) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "AX world event payload is invalid", null);
            return;
        }
        DubheRuntime runtime = currentRuntime.get();
        DubheGameEventService service = runtime == null ? null : runtime.gameEventService();
        if (service == null || service.closed()) {
            context.fail(envelope.envelopeId(), "DUBHE_NOT_READY", "AX event layer is not running", null);
            return;
        }
        if (payload.behavior() == null || payload.behavior() == DubheEventClass.DROP) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD",
                    "world event behavior must be IMMEDIATE, DEFERRED, SILENT or FOLD", null);
            return;
        }
        if (payload.text().isBlank()) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", "AX world event text is empty", null);
            return;
        }
        try {
            service.submitRendered(envelope.header().sourceId(), payload.kind(), payload.behavior(), payload.text());
        } catch (IllegalArgumentException malformed) {
            context.fail(envelope.envelopeId(), "INVALID_PAYLOAD", malformed.getMessage(), malformed);
            return;
        }
        context.complete(envelope.envelopeId());
    }
}