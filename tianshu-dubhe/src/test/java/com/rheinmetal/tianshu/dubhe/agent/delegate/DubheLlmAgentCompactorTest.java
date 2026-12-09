package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentDigest;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheAgentEntry;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguage;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguageProvider;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheLlmAgentCompactorTest {

    private static DubheDelegatePromptRepository prompts() {
        return new DubheDelegatePromptRepository(
                DubhePromptLanguageProvider.fixed(DubhePromptLanguage.ZH_CN));
    }

    @Test
    void theMemoIsParsedFromTheModelAnswer() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheDelegateRequestSender sender = (payload, handler, timeout) -> {
            captured.add(payload);
            handler.onResult(LLMPromptResultPayload.completed("req",
                    "待办：把木头搬进仓库\n进度：查过 A 箱\n关键事实：C 箱上锁"));
        };

        DubheAgentDigest memo = new DubheLlmAgentCompactor(sender, prompts()).compact(
                "问题", null, List.of(DubheAgentEntry.assistant("中间步骤")));

        assertEquals(List.of("把木头搬进仓库"), memo.todo());
        assertEquals(List.of("查过 A 箱"), memo.progress());
        assertEquals(List.of("C 箱上锁"), memo.facts());
        List<LLMPromptRequestPayload.MessageItemPayload> messages = captured.get(0).messages();
        assertTrue(messages.get(messages.size() - 1).content().contains("中间步骤"),
                "the evicted rounds travel as data");
    }

    @Test
    void anUnparseableDigestFailsTheTaskInsteadOfInventingOne() {
        DubheDelegateRequestSender sender = (payload, handler, timeout) ->
                handler.onResult(LLMPromptResultPayload.completed("req", "not json"));

        DubheLlmAgentCompactor compactor = new DubheLlmAgentCompactor(sender, prompts());

        assertThrows(IllegalStateException.class,
                () -> compactor.compact("问题", null, List.of(DubheAgentEntry.assistant("步骤"))));
    }
}