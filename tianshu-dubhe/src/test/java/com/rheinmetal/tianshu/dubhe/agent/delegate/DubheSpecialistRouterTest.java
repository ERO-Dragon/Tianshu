package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillBudget;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillRegistry;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillSpec;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 专席路由（G81）与转交（G84）：一次极简判定决定带哪本说明书，判不出就回落，收窄只减不增。
 */
class DubheSpecialistRouterTest {

    /** 真目录：路由与转交的文案都在资源里，测试不该绕过它们。 */
    private static final DubheDelegatePromptRepository PROMPTS = new DubheDelegatePromptRepository(null);

    private static DubheSkill skill(String id, String description) {
        return new DubheSkill(
                DubheSkillSpec.builder(id, description).budget(DubheSkillBudget.of(1_000L)).build(),
                (context, args) -> java.util.concurrent.CompletableFuture.completedFuture(new com.google.gson.JsonObject()));
    }

    private static DubheSkillRegistry directory() {
        DubheSkillRegistry registry = new DubheSkillRegistry();
        registry.register(skill("task", "办事的通用策略"));
        registry.register(skill("search", "查资料"));
        registry.register(skill("diplomacy", "外交交涉"));
        registry.register(skill("relay", "转办给别的模组"));
        return registry;
    }

    private static Set<String> specialists() {
        Set<String> ids = new LinkedHashSet<>();
        ids.add("task");
        ids.add("search");
        ids.add("diplomacy");
        return ids;
    }

    private static DubheSpecialistRouter routerAnswering(String answer, List<LLMPromptRequestPayload> captured) {
        DubheDelegateRequestSender sender = (payload, handler, timeout) -> {
            captured.add(payload);
            handler.onResult(LLMPromptResultPayload.completed("req", answer));
        };
        return new DubheSpecialistRouter(sender, PROMPTS, specialists(), "task");
    }

    private static List<String> idsOf(DubheSkillRegistry registry) {
        return registry.all().stream().map(DubheSkill::id).toList();
    }

    @Test
    void theChosenSpecialistAndTheGeneralOneBothStay() {
        DubheSpecialistRouter.Decision decision = routerAnswering("search", new ArrayList<>())
                .decide("查一下配方", directory());

        assertTrue(decision.routed());
        assertEquals("search", decision.specialistId());
        assertEquals(List.of("relay", "search", "task"), idsOf(decision.directory()),
                "选中 search：别的说明书去掉，通用 task 与代码技能留下");
    }

    @Test
    void codeSkillsAndHostToolsAreNeverDropped() {
        DubheSpecialistRouter.Decision decision = routerAnswering("diplomacy", new ArrayList<>())
                .decide("去谈谈", directory());

        assertTrue(idsOf(decision.directory()).contains("relay"), "转办是代码技能，不属于任何专席");
    }

    @Test
    void anUnreadableAnswerFallsBackToTheGeneralSpecialist() {
        DubheSpecialistRouter.Decision decision = routerAnswering("我不确定", new ArrayList<>())
                .decide("做点事", directory());

        assertEquals(List.of("relay", "task"), idsOf(decision.directory()), "判不出就只留通用那本，任务照跑");
    }

    @Test
    void aFailedRequestAlsoFallsBackInsteadOfFailingTheTask() {
        DubheDelegateRequestSender failing = (payload, handler, timeout) -> {
            throw new IllegalStateException("provider down");
        };
        DubheSpecialistRouter router = new DubheSpecialistRouter(failing, PROMPTS, specialists(), "task");

        assertEquals(List.of("relay", "task"), idsOf(router.decide("做点事", directory()).directory()));
    }

    @Test
    void oneSpecialistMeansNoExtraCall() {
        DubheSkillRegistry single = new DubheSkillRegistry();
        single.register(skill("task", "办事的通用策略"));
        single.register(skill("relay", "转办给别的模组"));
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheSpecialistRouter router = routerAnswering("task", captured);

        DubheSpecialistRouter.Decision decision = router.decide("做点事", single);

        assertFalse(decision.routed(), "只有一个专席就没有可选的");
        assertEquals(List.of("relay", "task"), idsOf(decision.directory()));
        assertTrue(captured.isEmpty(), "不该多花一次调用");
        assertTrue(decision.handoffSection().isEmpty(), "没有别的专席可转交");
    }

    @Test
    void theRouteRequestIsTinyAndCarriesTheCandidatesFromTheDirectory() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        routerAnswering("search", captured).decide("查一下配方", directory());

        assertEquals(1, captured.size());
        LLMPromptRequestPayload request = captured.get(0);
        assertEquals(32, request.maxTokens(), "只输出一个 id，给 32 就够");
        assertTrue(request.tools().isEmpty(), "路由不碰工具");
        String user = request.messages().get(request.messages().size() - 1).content();
        assertTrue(user.contains("search") && user.contains("diplomacy") && user.contains("task"),
                "候选来自目录自身的 description，不另写一份路由表");
        assertTrue(user.contains("查一下配方"), "任务本身也要给到");
    }

    @Test
    void theHandoffSectionListsTheOtherSpecialistsOnly() {
        DubheSpecialistRouter.Decision decision = routerAnswering("search", new ArrayList<>())
                .decide("查一下配方", directory());

        String section = decision.handoffSection();
        assertTrue(section.contains("diplomacy"), "能转交给别的专席");
        assertTrue(section.contains("task"), "通用专席也在候选里");
        assertFalse(section.contains("search"), "不列自己，否则等于允许原地打转");
        assertTrue(section.contains("handoff"), "格式要写清楚，模型才知道怎么输出");
    }

    @Test
    void forcingASpecialistSkipsTheCall() {
        List<LLMPromptRequestPayload> captured = new ArrayList<>();
        DubheSpecialistRouter.Decision decision = routerAnswering("search", captured)
                .force("diplomacy", directory());

        assertEquals("diplomacy", decision.specialistId());
        assertEquals(List.of("diplomacy", "relay", "task"), idsOf(decision.directory()));
        assertTrue(captured.isEmpty(), "转交目标已经由上一个专席给出，不再问模型");
    }

    @Test
    void forcingAnUnknownIdIsRefusedInsteadOfInventingOne() {
        DubheSpecialistRouter.Decision decision = routerAnswering("search", new ArrayList<>())
                .force("nonsense", directory());

        assertFalse(decision.routed(), "不是专席就当没转交");
        assertEquals(4, decision.directory().size(), "目录原样");
    }
}