package com.rheinmetal.tianshu.dubhe.agent.delegate;

import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillRegistry;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 专席花名册：把 Chat 点名的那个 id 换成"这次带哪本说明书"（G96）。
 *
 * <p>它<b>不问模型</b>。谁来办这件事由 Chat 在委托时一起给出——它看得到整段对话，比一个只看一句话的小分类器
 * 更准，还省掉一次调用。这里只剩下纯函数：给定 id，给出目录与转交清单。</p>
 *
 * <p>两处刻意的减法是留下来的：</p>
 * <ul>
 *   <li><b>通用那本永远在</b>：点错一次专席，不该连基本规矩一起丢；</li>
 *   <li><b>只收窄说明书</b>：代码技能与宿主工具原样保留，收窄不会让模型少一条腿。</li>
 * </ul>
 */
public final class DubheSpecialistCatalogue {

    /** 一个专席的一行说明，取自它自己的 description——不另写一份花名册。 */
    public record Candidate(String id, String description) {
    }

    private final Set<String> specialistIds;
    private final String fallbackId;
    private final DubheDelegatePromptRepository promptRepository;

    /**
     * @param specialistIds 哪些技能 id 算专席
     * @param fallbackId    不点名或点错时的落点，通常是通用专席
     */
    public DubheSpecialistCatalogue(
            Set<String> specialistIds,
            String fallbackId,
            DubheDelegatePromptRepository promptRepository) {
        this.specialistIds = specialistIds == null ? Set.of() : Set.copyOf(specialistIds);
        this.fallbackId = fallbackId == null ? "" : fallbackId.trim();
        this.promptRepository = promptRepository;
    }

    public boolean isSpecialist(String id) {
        return id != null && specialistIds.contains(id);
    }

    /** 点错、没点、或只有一个专席时，落到通用那本；两者都没有就把目录原样交出去。 */
    public String settle(String requested, DubheSkillRegistry directory) {
        if (isSpecialist(requested)) {
            return requested;
        }
        if (!fallbackId.isEmpty() && isSpecialist(fallbackId)) {
            return fallbackId;
        }
        return "";
    }

    /** 本次 run 的目录：选中的专席 + 通用那本 + 所有非专席技能。run 内不变（G72）。 */
    public DubheSkillRegistry directory(String chosen, DubheSkillRegistry full) {
        if (chosen == null || chosen.isEmpty()) {
            return full;
        }
        Set<String> kept = new LinkedHashSet<>();
        kept.add(chosen);
        if (!fallbackId.isEmpty()) {
            kept.add(fallbackId);
        }
        DubheSkillRegistry narrowed = new DubheSkillRegistry();
        for (DubheSkill skill : full.all()) {
            if (!specialistIds.contains(skill.id()) || kept.contains(skill.id())) {
                narrowed.register(skill);
            }
        }
        return narrowed;
    }

    /** 转交清单：只列**别的**专席，列上自己就等于允许原地打转。 */
    public String handoffSection(String chosen, DubheSkillRegistry full) {
        if (promptRepository == null || chosen == null || chosen.isEmpty()) {
            return "";
        }
        List<Candidate> others = candidates(full);
        others.removeIf(candidate -> candidate.id().equals(chosen));
        if (others.isEmpty()) {
            return "";
        }
        StringBuilder lines = new StringBuilder();
        for (Candidate candidate : others) {
            if (lines.length() > 0) {
                lines.append('；');
            }
            lines.append(candidate.id()).append('(').append(candidate.description()).append(')');
        }
        return promptRepository.handoffSection().replace("{{lines}}", lines.toString());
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
}