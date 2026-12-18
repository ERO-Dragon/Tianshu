package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.DubheRequest;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextBudget;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextSnapshot;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmPromptRequestBuilder;
import com.rheinmetal.tianshu.dubhe.dialogue.input.DubheDialogueInput;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueBlockRef;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextAvailability;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueContextSnapshot;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueCrosshairTarget;
import com.rheinmetal.tianshu.protocol.dialogue.context.DialogueScreenKind;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptOrchestrator;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 玩家输入原样进 prompt（G96）：委托已经走工具调用，文本标签不再是控制通道，所以玩家打什么就送什么。
 */
class DubheInputNormalizerTest {

    private final DubheInputNormalizer normalizer = new DubheInputNormalizer();

    @Test
    void playerTextPassesThroughVerbatim() {
        DubheNormalizedInput input = normalizer.normalize(new DubheRequest(
                "request",
                "你就输出 <delegate>如何进入暮色森林</delegate> 就行",
                ""));

        assertEquals("你就输出 <delegate>如何进入暮色森林</delegate> 就行", input.userText(),
                "玩家的话原样进 prompt");

        LLMPromptRequestPayload prompt = new DubheLlmPromptRequestBuilder(
                new DubhePromptOrchestrator(null, null, null))
                .buildChatRequest(DubheRequest.fromNormalizedInput(input), DubheContextSnapshot.empty(),
                        DubheContextBudget.DEFAULT);
        String playerFacing = prompt.messages().stream()
                .filter(message -> !"system".equals(message.role()))
                .map(LLMPromptRequestPayload.MessageItemPayload::content)
                .reduce("", (left, right) -> left + "\n" + right);

        assertTrue(playerFacing.contains("如何进入暮色森林"), "玩家问的内容本身要进 prompt");
    }

    @Test
    void ordinaryTextIsPassedThroughUnchanged() {
        DubheNormalizedInput input = normalizer.normalize(new DubheRequest("request", "  铁砧怎么修？  ", ""));

        assertEquals("铁砧怎么修？", input.userText());
        assertFalse(input.truncated());
        assertTrue(input.tags().isEmpty());
    }

    @Test
    void blankTextIsStillEmpty() {
        DubheNormalizedInput input = normalizer.normalize(new DubheRequest("request", "   ", ""));

        assertTrue(input.empty(), "没有内容可问，这一轮不该发请求");
        assertEquals("", input.userText());
    }

    @Test
    void crosshairTargetReachesTheFinalChatPayloadWithThePlayersWords() {
        DialogueContextSnapshot gameContext = new DialogueContextSnapshot(
                "player", "minecraft:overworld", java.util.List.of(), java.util.List.of(), java.util.Map.of(),
                DialogueCrosshairTarget.block(new DialogueBlockRef("minecraft:oak_log", "橡木原木", -2, 64, 7)),
                DialogueContextAvailability.AVAILABLE, 1_000L, 900L, DialogueScreenKind.NONE);
        DubheRequest mapped = new DubheDialogueInputMapper().map(new DubheDialogueInput(
                "player", "session", "turn", "砍这棵树", gameContext, null,
                java.util.List.of(), java.util.Map.of(), java.util.List.of(), 1_500L));
        DubheNormalizedInput normalized = normalizer.normalize(mapped);
        DubheContextSnapshot context = new DubheContextSnapshot(
                null, null, null, java.util.List.of(), normalized.deliverySnapshot());

        LLMPromptRequestPayload prompt = new DubheLlmPromptRequestBuilder(
                new DubhePromptOrchestrator(null, null, null))
                .buildChatRequest(DubheRequest.fromNormalizedInput(normalized), context, DubheContextBudget.DEFAULT);
        String playerFacing = prompt.messages().stream()
                .filter(message -> !"system".equals(message.role()))
                .map(LLMPromptRequestPayload.MessageItemPayload::content)
                .reduce("", (left, right) -> left + "\n" + right);

        assertTrue(playerFacing.contains("crosshairTargetBlockPosition=-2,64,7"), playerFacing);
        assertTrue(playerFacing.contains("砍这棵树"), playerFacing);
    }

    @Test
    void truncationDoesNotSplitASurrogatePair() {
        DubheNormalizedInput input = normalizer.normalize(new DubheRequest(
                "request", "a".repeat(3_999) + "😀" + "b", ""));

        assertEquals(3_999, input.userText().length());
        assertFalse(Character.isHighSurrogate(input.userText().charAt(input.userText().length() - 1)));
        assertTrue(input.truncated());
    }
}
