package com.rheinmetal.tianshu.dubhe.agent.skill.definition;

/**
 * SKILL.md 里天枢用得到的元数据。
 *
 * <p>只有目录要显示的两样：id 与说明。工具清单刻意不在这里——公共工具由舟楫的 {@code minecraft:player-tools} 描述，
 * 技能包再抄一份只会跟着漂移。</p>
 *
 * <p>解析统一走舟楫的 {@link com.rheinmetal.tianshu.api.capability.skill.FrontMatter}；这里只保留代理目录需要的字段，
 * 不再复制一份 YAML 解析器。</p>
 */
public record DubheSkillMetadata(
        String name,
        String description
) {

    public DubheSkillMetadata {
        name = name == null ? "" : name.trim();
        description = description == null ? "" : description.trim();
    }
}