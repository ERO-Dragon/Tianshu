package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.dubhe.DubheTurnCancellation;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRequestHandler;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentEntry;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentModel;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentModelReply;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentRequest;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentReport;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunExpiry;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheSkillCall;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepFailure;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepOutcome;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepSignal;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolSpecPayload;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Production {@link DubheAgentModel}: carries the skill directory as native tools and maps tool calls back.
 *
 * <p>The provider conversation is replayed from the transcript: the assistant message that requested calls keeps
 * them, and each tool message names the call it answers. That is what the provider protocol requires, and it is
 * why the transcript stores structured entries instead of plain text.</p>
 */
public final class DubheDelegateAgentModel implements DubheAgentModel {

    /**
     * 一次生成的输出上限。推理也算在这笔额度里，所以它必须同时装得下"想"和"说"：
     * 800 只够一段普通回答，思考型模型会在还没给出工具调用时就被截断。
     */
    static final int MAX_TOKENS = 4096;
    static final float TEMPERATURE = 0.2F;
    private static final String REQUEST_ID_PREFIX = "dubhe.agent.";
    private static final String REASON_RESULT_FAILED = "delegate.result_failed";
    private static final String REASON_REPORT_MISSING = "delegate.report_missing";
    private static final String REASON_SEND_FAILED = "delegate.send_failed";

    private final DubheDelegateRequestSender requestSender;
    private final DubheDelegatePromptRepository promptRepository;
    private final String systemSuffix;
    private int step;

    public DubheDelegateAgentModel(
            DubheDelegateRequestSender requestSender,
            DubheDelegatePromptRepository promptRepository
    ) {
        this(requestSender, promptRepository, "");
    }

    /**
     * @param systemSuffix 本次 run 专属的 system 尾段（转交规则与可转交对象）。
     *                     它随 run 固定、跨 run 不同：能转交给谁，取决于这次目录里还有什么。
     */
    public DubheDelegateAgentModel(
            DubheDelegateRequestSender requestSender,
            DubheDelegatePromptRepository promptRepository,
            String systemSuffix
    ) {
        if (requestSender == null) {
            throw new IllegalArgumentException("requestSender must not be null");
        }
        this.requestSender = requestSender;
        this.promptRepository = promptRepository;
        this.systemSuffix = systemSuffix == null ? "" : systemSuffix.trim();
    }

    @Override
    public DubheStepOutcome<DubheAgentModelReply> next(DubheAgentRequest request) {
        DubheStepSignal<DubheAgentModelReply> signal = new DubheStepSignal<>();
        try {
            requestSender.send(
                    build(request),
                    new ReplyHandler(signal),
                    Duration.ofMillis(request.remainingMillis()));
        } catch (RuntimeException rejected) {
            return new DubheStepOutcome.Rejected<>(new DubheStepFailure(REASON_SEND_FAILED, rejected));
        }
        try {
            return signal.await(request.remainingMillis(), request.cancellation());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new DubheStepOutcome.Aborted<>(
                    DubheTurnCancellation.expired("agent step interrupted"), DubheRunExpiry.NONE);
        } catch (java.util.concurrent.TimeoutException timedOut) {
            return new DubheStepOutcome.Aborted<>(
                    DubheTurnCancellation.expired("agent step wait timed out"), DubheRunExpiry.NONE);
        }
    }

    private LLMPromptRequestPayload build(DubheAgentRequest request) {
        List<LLMPromptRequestPayload.MessageItemPayload> messages = new ArrayList<>();
        String system = promptRepository == null ? "" : promptRepository.agentSystemPrompt();
        if (!system.isBlank()) {
            messages.add(LLMPromptRequestPayload.MessageItemPayload.system(system));
        }
        messages.add(LLMPromptRequestPayload.MessageItemPayload.user(request.question()));
        for (DubheAgentEntry entry : request.transcript()) {
            switch (entry.kind()) {
                case BRIEF -> {
                    // The question is already the first user message.
                }
                case DIGEST -> messages.add(LLMPromptRequestPayload.MessageItemPayload.user(entry.text()));
                case ASSISTANT -> messages.add(new LLMPromptRequestPayload.MessageItemPayload(
                        "assistant", entry.text(), "", entry.toolCalls(), entry.thinking(), entry.continuation()));
                case TOOL_RESULT -> messages.add(new LLMPromptRequestPayload.MessageItemPayload(
                        "tool", entry.text(), entry.toolCallId(), List.of()));
            }
        }
        if (!request.notice().isBlank()) {
            // 收尾提醒是**本步的**指引，位置在最后：前一步的消息序列因此正好是新请求的前缀。
            messages.add(LLMPromptRequestPayload.MessageItemPayload.system(request.notice()));
        }
        List<LLMToolSpecPayload> tools = request.directory().stream()
                .map(spec -> new LLMToolSpecPayload(spec.id(), spec.description(), spec.inputSchema().toString()))
                .toList();
        return new LLMPromptRequestPayload(
                REQUEST_ID_PREFIX + request.taskId() + "." + (step++),
                messages,
                tools,
                null,
                false,
                // 推理必须索取：DeepSeek 在带 tools 时要求把 reasoning_content 传回，
                // Anthropic / Gemini 要求带签名的原始片段，不索取就没有可回传的内容。
                true,
                MAX_TOKENS,
                2,
                new LLMPromptRequestPayload.SamplingPayload(TEMPERATURE, null, null, null)
        );
    }

    private static JsonObject parseArguments(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new JsonObject();
        }
        try {
            var parsed = JsonParser.parseString(argumentsJson);
            return parsed.isJsonObject() ? parsed.getAsJsonObject().deepCopy() : new JsonObject();
        } catch (RuntimeException malformed) {
            return new JsonObject();
        }
    }

    private static final class ReplyHandler implements DubheLlmRequestHandler {

        private final DubheStepSignal<DubheAgentModelReply> signal;

        private ReplyHandler(DubheStepSignal<DubheAgentModelReply> signal) {
            this.signal = signal;
        }

        @Override
        public void onResult(LLMPromptResultPayload payload) {
            if (payload == null || !payload.isCompleted()) {
                signal.complete(new DubheStepOutcome.Rejected<>(new DubheStepFailure(REASON_RESULT_FAILED)));
                return;
            }
            List<DubheSkillCall> calls = payload.toolCalls().stream()
                    .map(call -> new DubheSkillCall(
                            call.id(), call.name(), parseArguments(call.argumentsJson())))
                    .toList();
            if (!calls.isEmpty()) {
                signal.complete(new DubheStepOutcome.Finished<>(
                        new DubheAgentModelReply(payload.text(), calls, null,
                                payload.thinkingContent(), payload.continuation())));
                return;
            }
            DubheAgentReport report;
            try {
                report = DubheAgentReport.fromJson(payload.text()).clamped();
            } catch (RuntimeException unusable) {
                signal.complete(new DubheStepOutcome.Rejected<>(
                        new DubheStepFailure(REASON_REPORT_MISSING, unusable)));
                return;
            }
            signal.complete(new DubheStepOutcome.Finished<>(DubheAgentModelReply.finished(report)));
        }

        @Override
        public void onCancelled(DubheTurnCancellation cancellation) {
            signal.complete(new DubheStepOutcome.Aborted<>(
                    cancellation == null
                            ? DubheTurnCancellation.playerInterrupted("delegate cancelled")
                            : cancellation,
                    DubheRunExpiry.NONE));
        }

        @Override
        public void onCancellationResult(LLMPromptResultPayload payload) {
            signal.complete(new DubheStepOutcome.Rejected<>(new DubheStepFailure(REASON_RESULT_FAILED)));
        }
    }
}