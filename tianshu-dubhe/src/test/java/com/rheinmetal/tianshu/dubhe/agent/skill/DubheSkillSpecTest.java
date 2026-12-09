package com.rheinmetal.tianshu.dubhe.agent.skill;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DubheSkillSpecTest {

    private static final DubheSkillBudget BUDGET = DubheSkillBudget.of(1_000L);

    private static DubheSkillSpec.Builder valid() {
        return DubheSkillSpec.builder("research", "查资料并整理成结论")
                .budget(DubheSkillBudget.of(30_000L));
    }

    @Test
    void aMinimalSkillDeclaresEverythingTheAgentNeeds() {
        DubheSkillSpec spec = valid().build();

        assertEquals("research", spec.id());
        assertEquals("查资料并整理成结论", spec.description());
        assertEquals("object", spec.inputSchema().get("type").getAsString());
        assertEquals(30_000L, spec.budget().timeoutMillis());
    }

    @Test
    void idsAreLowercaseStableTokens() {
        assertThrows(IllegalArgumentException.class,
                () -> DubheSkillSpec.builder("Research", "x").budget(BUDGET).build());
        assertThrows(IllegalArgumentException.class,
                () -> DubheSkillSpec.builder("1research", "x").budget(BUDGET).build());
        assertThrows(IllegalArgumentException.class,
                () -> DubheSkillSpec.builder("", "x").budget(BUDGET).build());
        assertThrows(IllegalArgumentException.class,
                () -> DubheSkillSpec.builder(null, "x").budget(BUDGET).build());
    }

    @Test
    void theDirectoryNeedsAReadableDescription() {
        assertThrows(IllegalArgumentException.class,
                () -> DubheSkillSpec.builder("research", "  ").budget(BUDGET).build());
    }

    @Test
    void theBudgetIsMandatory() {
        assertThrows(NullPointerException.class, () -> DubheSkillSpec.builder("research", "x").build());
    }

    @Test
    void aDottedIdCarriesItsNamespace() {
        DubheSkillSpec spec = DubheSkillSpec.builder("diplomacy.bargain", "讨价还价")
                .budget(DubheSkillBudget.of(1_000L))
                .build();

        assertEquals("diplomacy", spec.namespace(), "点前面那一段就是归组用的命名空间（G76）");
        assertEquals("diplomacy.bargain", spec.id(), "完整 id 仍是唯一键，组只是读法");
    }

    @Test
    void anIdWithoutADotHasNoNamespace() {
        DubheSkillSpec spec = DubheSkillSpec.builder("relay", "转办")
                .budget(DubheSkillBudget.of(1_000L))
                .build();

        assertEquals("", spec.namespace(), "不归组不等于归到一个空组");
    }

    @Test
    void theSpecDoesNotShareMutableStateWithItsCaller() {
        JsonObject schema = DubheSkillSpec.emptySchema();
        DubheSkillSpec spec = valid().inputSchema(schema).build();

        schema.addProperty("type", "mutated");

        assertEquals("object", spec.inputSchema().get("type").getAsString());
    }

    /**
     * 技能自描述只留目录真正读到的东西。曾经还有 visibility / autonomy / retry / reportSchema / lane，
     * 但没有任何消费者：档位由调用方决定、技能不发布、失败就结束任务。留一个没人读的字段等于承诺运行时不做的行为。
     */
    @Test
    void theSpecCarriesNoFieldTheLoopDoesNotRead() {
        assertEquals(4, DubheSkillSpec.class.getRecordComponents().length,
                "id, description, inputSchema, budget");
    }
}