package com.rheinmetal.tianshu.dubhe.dialogue.turn;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 委派契约的资源落点必须存在，否则整条闭环会在真实部署里退化：
 *
 * <ul>
 *   <li>模型侧：{@code general_dubhe.*.default.json} 的 {@code systemPrompts.system} 必须说清"什么时候调用
 *       delegate 工具、参数怎么填、先说一句再调用"，否则模型永远不会调用；</li>
 *   <li>玩家侧：{@code dubhe_reply_texts.json} 必须有空答句兜底，否则退化路径没有可播报的正文。</li>
 * </ul>
 *
 * <p>文本标签那一代已经删掉（G96）：现在委托是正规工具调用，提示词里**不允许**再出现 {@code <delegate>}，
 * 否则模型会继续输出一个没人解析的标记。</p>
 */
class DubheReplyContractResourcesTest {

    private static final String PROMPT_DIR = "/com/rheinmetal/tianshu/dubhe/prompts/";

    @Test
    void theSystemPromptExplainsTheDelegateTool() {
        String system = systemPrompt(PROMPT_DIR + "general_dubhe.zh_cn.default.json");

        assertTrue(system.contains("delegate"), "S 没有提到 delegate 工具");
        assertTrue(system.contains("goal"), "S 没讲 goal 写什么");
        assertTrue(system.contains("specialist"), "S 没讲 specialist 怎么选");
    }

    @Test
    void theSystemPromptNoLongerCarriesTheTextTag() {
        String system = systemPrompt(PROMPT_DIR + "general_dubhe.zh_cn.default.json");

        assertFalse(system.contains("<delegate>"), "S 还在教模型输出文本标签");
        assertFalse(system.contains("</delegate>"), "S 还留着闭标签");
    }

    @Test
    void theSystemPromptKeepsTheExamplesThatDecideWhenToCall() {
        String system = systemPrompt(PROMPT_DIR + "general_dubhe.zh_cn.default.json");

        assertTrue(system.contains("例一"), "缺掉该调用的例子，模型只会更保守");
        assertTrue(system.contains("例二"), "缺掉不该调用的例子，模型会滥用");
        assertTrue(system.contains("先") && system.contains("再调用"), "缺掉先说后办的顺序约束");
    }

    @Test
    void theEmptyAnswerFallbackStillExists() {
        JsonObject texts = json(PROMPT_DIR + "dubhe_reply_texts.json");

        assertFalse(texts.getAsJsonObject("texts").getAsJsonObject("reply.empty_answer")
                .get("zh_cn").getAsString().isBlank(), "退化路径必须有一句话可说");
    }

    private static String systemPrompt(String resource) {
        JsonObject json = json(resource);
        JsonElement prompt = json.getAsJsonObject("systemPrompts");
        return prompt == null ? "" : prompt.getAsJsonObject().get("system").getAsString();
    }

    private static JsonObject json(String resource) {
        try (InputStream stream = DubheReplyContractResourcesTest.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("missing resource: " + resource);
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (java.io.IOException failure) {
            throw new IllegalStateException(failure);
        }
    }
}