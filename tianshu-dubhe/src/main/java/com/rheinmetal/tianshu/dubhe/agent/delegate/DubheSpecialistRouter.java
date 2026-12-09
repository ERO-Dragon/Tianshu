package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.DubheTurnCancellation;
import com.rheinmetal.tianshu.dubhe.agent.llm.DubheLlmRequestHandler;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunCancellation;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheRunPolicy;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepFailure;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepOutcome;
import com.rheinmetal.tianshu.dubhe.agent.loop.DubheStepSignal;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillRegistry;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptRequestPayload;
import com.rheinmetal.tianshu.weaving.contract.LLMPromptResultPayload;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 专席路由：一次极简判定，决定这次任务用哪本说明书（G81）。
 *
 * <p>它只做"选一个 id"这一件事：模型看到候选（id + 一句说明）与任务，输出一个 id，不解释、不作答。
 * 判完就结束——真正的活仍然在 {@code Work} 里干，路由自己不碰任何工具。</p>
 *
 * <p>三处刻意保持简单：</p>
 * <ul>
 *   <li><b>候选来自目录本身</b>：专席就是内置技能包，说明取它们的 description，不另写一份路由配置；
 *       加一个专席只需要加一个包。</li>
 *   <li><b>判错不致命</b>：拿不准、超时、输出胡话，一律回落到通用专席，任务照跑。</li>
 *   <li><b>只减不增</b>：路由后的目录 = 选中专席 + 通用专席 + 所有非专席技能（代码技能与宿主工具）。
 *       收窄只去掉"别的说明书"，不会让模型少一条腿。</li>
 * </ul>
 */
public final class DubheSpecialistRouter {

    /** 候选：一个专席的 id 与它的一句话说明（取自技能的 description）。 */
    public record Candidate(String id, String description) {
    }

    /**
     * 这次用谁：选中的专席、收窄后的目录、以及给模型看的转交清单。
     *
     * @param specialistId 选中的专席 id；空串表示没有分流（目录原样）
     * @param directory    本次 run 用的目录，run 内不变（G72）
     * @param handoffSection 转交规则与可转交对象；空串表示这次不允许转交
     */
    public record Decision(String specialistId, DubheSkillRegistry directory, String handoffSection) {

        static Decision unrouted(DubheSkillRegistry directory) {
            return new Decision("", directory, "");
        }

        public boolean routed() {
            return !specialistId.isEmpty();
        }
    }

    /** 判定失败的诊断码；不是给玩家看的文案。 */
    private static final String REASON_ROUTE_UNAVAILABLE = "route-unavailable";
    /** 只输出一个 id，32 个 token 绰绰有余。 */
    private static final int MAX_TOKENS = 32;
    /** 判定不需要发挥，只要一个字。 */
    private static final float TEMPERATURE = 0F;

    private final DubheDelegateRequestSender requestSender;
    private final DubheDelegatePromptRepository promptRepository;
    private final Set<String> specialistIds;
    private final String fallbackId;

    /**
     * @param specialistIds 哪些技能 id 算专席；少于两个时不做路由（没有可选的）
     * @param fallbackId    判不出时的落点，通常是通用专席
     */
    public DubheSpecialistRouter(
            DubheDelegateRequestSender requestSender,
            DubheDelegatePromptRepository promptRepository,
            Set<String> specialistIds,
            String fallbackId
    ) {
        if (requestSender == null) {
            throw new IllegalArgumentException("requestSender must not be null");
        }
        this.requestSender = requestSender;
        this.promptRepository = promptRepository;
        this.specialistIds = specialistIds == null ? Set.of() : Set.copyOf(specialistIds);
        this.fallbackId = fallbackId == null ? "" : fallbackId;
    }

    /** 这个 id 是不是专席；转交目标校验用它，避免把"胡说的 id"当真。 */
    public boolean isSpecialist(String id) {
        return id != null && specialistIds.contains(id);
    }

    /**
     * 按路由结果收窄目录。没有可选项、请求失败、读不出 id 时回落——路由的价值是"少看到几本无关说明书"，
     * 不是"能不能干活"。
     */
    public Decision decide(String question, DubheSkillRegistry directory) {
        List<Candidate> candidates = candidates(directory);
        if (candidates.size() < 2) {
            return Decision.unrouted(directory);
        }
        String chosen = route(question, candidates);
        if (chosen.isBlank()) {
            chosen = fallbackId.isBlank() ? candidates.get(0).id() : fallbackId;
        }
        return settle(chosen, directory, candidates);
    }

    /** 转交指定：判定已经由上一个专席给出，这里不再问模型。 */
    public Decision force(String specialistId, DubheSkillRegistry directory) {
        List<Candidate> candidates = candidates(directory);
        if (!isSpecialist(specialistId) || candidates.size() < 2) {
            return Decision.unrouted(directory);
        }
        return settle(specialistId, directory, candidates);
    }

    private Decision settle(String chosen, DubheSkillRegistry directory, List<Candidate> candidates) {
        Set<String> kept = new LinkedHashSet<>();
        kept.add(chosen);
        if (!fallbackId.isBlank()) {
            // 通用那本永远在：判错一次专席不该连基本规矩一起丢（G81）。
            kept.add(fallbackId);
        }
        DubheSkillRegistry narrowed = new DubheSkillRegistry();
        for (DubheSkill skill : directory.all()) {
            // 非专席（代码技能、宿主工具）全部保留；专席只留选中的那本与通用那本。
            if (!specialistIds.contains(skill.id()) || kept.contains(skill.id())) {
                narrowed.register(skill);
            }
        }
        return new Decision(chosen, narrowed, handoffSection(chosen, candidates));
    }

    /** 转交清单：列出**别的**专席，绝不列自己（列了自己就等于允许它原地打转）。 */
    private String handoffSection(String chosen, List<Candidate> candidates) {
        if (promptRepository == null) {
            return "";
        }
        StringBuilder lines = new StringBuilder();
        for (Candidate candidate : candidates) {
            if (candidate.id().equals(chosen)) {
                continue;
            }
            if (lines.length() > 0) {
                lines.append('\n');
            }
            lines.append(promptRepository.routeCandidateLine(candidate.id(), candidate.description()));
        }
        return lines.length() == 0 ? "" : promptRepository.handoffSection(lines.toString());
    }
    private List<Candidate> candidates(DubheSkillRegistry directory) {
        List<Candidate> candidates = new ArrayList<>();
        for (DubheSkill skill : directory.all()) {
            if (specialistIds.contains(skill.id())) {
                candidates.add(new Candidate(skill.id(), skill.spec().description()));
            }
        }
        return candidates;
    }

    /** 一次有界判定；任何失败都返回空串，由调用方回落。 */
    private String route(String question, List<Candidate> candidates) {
        DubheStepSignal<String> signal = new DubheStepSignal<>();
        long timeoutMillis = DubheRunPolicy.quick().timeoutMillis();
        try {
            requestSender.send(request(question, candidates), new DubheLlmRequestHandler() {
                @Override
                public void onResult(LLMPromptResultPayload payload) {
                    if (payload == null || !payload.isCompleted()) {
                        signal.complete(new DubheStepOutcome.Rejected<>(new DubheStepFailure(REASON_ROUTE_UNAVAILABLE)));
                        return;
                    }
                    signal.complete(new DubheStepOutcome.Finished<>(payload.text()));
                }

                @Override
                public void onCancelled(DubheTurnCancellation cancellation) {
                    // 取消等于"这次没判出来"：交给回落，不把取消算成任务失败。
                    signal.complete(new DubheStepOutcome.Rejected<>(new DubheStepFailure(REASON_ROUTE_UNAVAILABLE)));
                }
            }, Duration.ofMillis(timeoutMillis));
        } catch (RuntimeException rejected) {
            return "";
        }
        DubheStepOutcome<String> outcome;
        try {
            outcome = signal.await(timeoutMillis, DubheRunCancellation.none());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "";
        } catch (java.util.concurrent.TimeoutException timedOut) {
            return "";
        }
        if (outcome instanceof DubheStepOutcome.Finished<String> finished) {
            return match(finished.result(), candidates);
        }
        return "";
    }

    /** 从回答里认出候选 id：整词比较，避免 "search" 命中 "research"。 */
    private static String match(String answer, List<Candidate> candidates) {
        if (answer == null || answer.isBlank()) {
            return "";
        }
        String normalized = answer.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._ -]", " ").trim();
        for (Candidate candidate : candidates) {
            String id = candidate.id().toLowerCase(Locale.ROOT);
            for (String token : normalized.split("\\s+")) {
                if (token.equals(id)) {
                    return candidate.id();
                }
            }
        }
        // 模型有时会连着写 "search." 或 "search:"，上面已把标点换成空格，这里再兜一次整句包含。
        for (Candidate candidate : candidates) {
            if (normalized.contains(candidate.id().toLowerCase(Locale.ROOT))) {
                return candidate.id();
            }
        }
        return "";
    }

    private LLMPromptRequestPayload request(String question, List<Candidate> candidates) {
        StringBuilder rendered = new StringBuilder();
        for (Candidate candidate : candidates) {
            if (rendered.length() > 0) {
                rendered.append('\n');
            }
            rendered.append(promptRepository == null
                    ? "- " + candidate.id()
                    : promptRepository.routeCandidateLine(candidate.id(), candidate.description()));
        }
        String user = promptRepository == null ? rendered.toString()
                : promptRepository.routeUserPrompt(rendered.toString(), question);
        List<LLMPromptRequestPayload.MessageItemPayload> messages = new ArrayList<>(2);
        String system = promptRepository == null ? "" : promptRepository.routeSystemPrompt();
        if (!system.isBlank()) {
            messages.add(LLMPromptRequestPayload.MessageItemPayload.system(system));
        }
        messages.add(LLMPromptRequestPayload.MessageItemPayload.user(user));
        return new LLMPromptRequestPayload(
                "dubhe.route",
                messages,
                false,
                false,
                MAX_TOKENS,
                0,
                new LLMPromptRequestPayload.SamplingPayload(TEMPERATURE, null, null, null)
        );
    }
}