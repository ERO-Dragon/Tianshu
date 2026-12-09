package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentEntry;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentModelReply;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentRequest;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunCancellation;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepOutcome;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillBudget;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillSpec;
import com.rheinmetal.tianshu.weaving.contract.LLMContinuation;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMToolCallPayload;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheDelegateAgentModelTest {

    private static final DubheSkillSpec ECHO = DubheSkillSpec.builder("echo", "回显一句话")
            .budget(DubheSkillBudget.of(1_000L))
            .build();

    private static DubheAgentRequest request() {
        List<DubheAgentEntry> entries = List.of(
                new DubheAgentEntry(DubheAgentEntry.Kind.BRIEF, "问题"),
                new DubheAgentEntry(DubheAgentEntry.Kind.DIGEST, "<progress>{}</progress>"),
                DubheAgentEntry.assistant("", List.of(new LLMToolCallPayload("c1", "echo", "{}"))),
                DubheAgentEntry.toolResult("c1", "{\"fact\":1}"));
        return new DubheAgentRequest("task-1", "问题", entries, List.of(ECHO), 5_000L,
                DubheRunCancellation.none());
    }
    private static DubheDelegateAgentModel modelThatAnswers(LLMPromptResultPayload result,
                                                            List<LLMPromptRequestPayload> captured) {
        DubheDelegateRequestSender sender = (payload, handler, timeout) -> {
            captured.add(payload);
            handler.onResult(result);
        };
        return new DubheDelegateAgentModel(sender, null);
    }

    @Test
    void theDirectoryTravelsAsNativeToolsAndTheConversationIsReplayed() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), captured);

        model.next(request());

        LLMPromptRequestPayload payload = captured.get(0);
        assertEquals(1, payload.tools().size());
        assertEquals("echo", payload.tools().get(0).name());
        assertEquals("回显一句话", payload.tools().get(0).description());

        List<LLMPromptRequestPayload.MessageItemPayload> messages = payload.messages();
        assertEquals("问题", messages.get(0).content(), "第一句是玩家要办的事");
        assertEquals("<progress>{}</progress>", messages.get(1).content(), "进度摘要作为上下文");
        assertEquals("assistant", messages.get(2).role());
        assertEquals("c1", messages.get(2).toolCalls().get(0).id());
        assertEquals("tool", messages.get(3).role());
        assertEquals("c1", messages.get(3).toolCallId(), "工具结果必须回答对应的调用 id");
    }

    @Test
    void toolCallsBecomeSkillCalls() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "", "", LLMPromptResultPayload.TokenUsagePayload.empty(),
                        List.of(new LLMToolCallPayload("c9", "echo", "{\"q\":\"x\"}"))),
                captured);

        DubheStepOutcome<DubheAgentModelReply> outcome = model.next(request());

        DubheStepOutcome.Finished<?> finished = assertInstanceOf(DubheStepOutcome.Finished.class, outcome);
        DubheAgentModelReply reply = (DubheAgentModelReply) finished.result();
        assertEquals(1, reply.calls().size());
        assertEquals("c9", reply.calls().get(0).id());
        assertEquals("echo", reply.calls().get(0).skillId());
        assertEquals("x", reply.calls().get(0).arguments().get("q").getAsString());
    }

    @Test
    void aTextOnlyAnswerIsAFinalReply() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), captured);

        DubheStepOutcome<DubheAgentModelReply> outcome = model.next(request());

        DubheStepOutcome.Finished<?> finished = assertInstanceOf(DubheStepOutcome.Finished.class, outcome);
        DubheAgentModelReply reply = (DubheAgentModelReply) finished.result();
        assertTrue(reply.finished());
        assertEquals("好", reply.report().result());
        assertEquals("", reply.report().block());
    }

    @Test
    void anIncompleteResultIsRejectedBeforeItReachesTheModelLoop() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.failed("req", "provider_down", "boom"), captured);

        assertInstanceOf(DubheStepOutcome.Rejected.class, model.next(request()));
    }

    @Test
    void twoAssembliesOfTheSameTranscriptAreByteIdentical() {
        // 同一份输入装配两次必须逐字节相同：前缀缓存按字节比，差一个字符就是全量重算；
        // 同时也是"可复现"的验收口径——同一个 bug 能对着重放。
        List<LLMPromptRequestPayload> first = new ArrayList<>();
        modelThatAnswers(LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), first).next(request());
        List<LLMPromptRequestPayload> second = new ArrayList<>();
        modelThatAnswers(LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), second).next(request());

        assertEquals(first.get(0).messages(), second.get(0).messages());
        assertEquals(first.get(0).tools(), second.get(0).tools(), "工具目录顺序也必须一致（G78）");
        assertEquals(first.get(0).maxTokens(), second.get(0).maxTokens());
    }

    @Test
    void theWorkRequestAsksForReasoningBecauseItHasToReplayIt() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), captured);

        model.next(request());

        // 带 tools 时 DeepSeek 要求把 reasoning_content 传回，Anthropic / Gemini 要带签名的原始片段：
        // 不索取就没有可回传的内容，所以 Work 这一侧必须是 true。
        assertTrue(captured.get(0).captureThinkingContent());
    }

    @Test
    void theCapturedReasoningTravelsBackOnTheSameAssistantMessage() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        LLMContinuation continuation = new LLMContinuation(
                "deepseek",
                List.of("step-1"),
                List.of(new LLMContinuation.SignedPart("c1", "思考原文", true, "sig-1")));
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "", "思考原文", LLMPromptResultPayload.TokenUsagePayload.empty(),
                        List.of(new LLMToolCallPayload("c2", "echo", "{}")))
                        .withContinuation(continuation),
                captured);

        DubheStepOutcome<DubheAgentModelReply> outcome = model.next(request());

        DubheStepOutcome.Finished<?> finished = assertInstanceOf(DubheStepOutcome.Finished.class, outcome);
        DubheAgentModelReply reply = (DubheAgentModelReply) finished.result();
        assertEquals("思考原文", reply.thinking());
        assertEquals(continuation, reply.continuation());

        // 下一轮把这一轮写回历史后，助手消息必须带着同一份推理与同一份续接状态。
        List<DubheAgentEntry> replayed = List.of(
                new DubheAgentEntry(DubheAgentEntry.Kind.BRIEF, "问题"),
                DubheAgentEntry.assistant("", List.of(new LLMToolCallPayload("c2", "echo", "{}")),
                        "思考原文", continuation));
        List<LLMPromptRequestPayload> second = new ArrayList<>();
        DubheDelegateAgentModel followUp = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), second);
        followUp.next(new DubheAgentRequest("task-2", "问题", replayed, List.of(ECHO), 5_000L,
                DubheRunCancellation.none()));

        LLMPromptRequestPayload.MessageItemPayload assistant = second.get(0).messages().get(1);
        assertEquals("assistant", assistant.role());
        assertEquals("思考原文", assistant.thinkingContent());
        assertEquals(continuation, assistant.continuation());
    }

    @Test
    void aRecordedNoticeIsReplayedWhereItWasWritten() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateAgentModel model = modelThatAnswers(
                LLMPromptResultPayload.completed("req", "{\"result\":\"好\"}"), captured);
        List<DubheAgentEntry> entries = new ArrayList<>(request().transcript());
        entries.add(DubheAgentEntry.notice("该收尾了"));
        entries.add(DubheAgentEntry.assistant("", List.of(new LLMToolCallPayload("c2", "echo", "{}"))));

        model.next(new DubheAgentRequest("task-3", "问题", entries, List.of(ECHO), 5_000L,
                DubheRunCancellation.none()));

        List<LLMPromptRequestPayload.MessageItemPayload> messages = captured.get(0).messages();
        long notices = messages.stream().filter(item -> "该收尾了".equals(item.content())).count();
        assertEquals(1, notices, "提醒只写一次");
        assertTrue(messages.stream().anyMatch(item -> "该收尾了".equals(item.content())),
                "提醒进了记录，就一直在");
        assertNotEquals("该收尾了", messages.get(messages.size() - 1).content(),
                "它不再是每步重拼的临时尾注：写进记录后后面的历史照常长");
    }
}
