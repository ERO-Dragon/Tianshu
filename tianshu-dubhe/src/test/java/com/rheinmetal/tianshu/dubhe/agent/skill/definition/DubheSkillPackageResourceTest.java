package com.rheinmetal.tianshu.dubhe.agent.skill.definition;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillContext;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkillRegistry;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScope;
import com.rheinmetal.tianshu.dubhe.shared.scope.DubheScopeKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheSkillPackageResourceTest {

    private static final DubheSkillContext CONTEXT = new DubheSkillContext("task-1", "帮我把木头搬进箱子",
            new DubheScope("player", "world", "World", DubheScopeKind.LOCAL_WORLD, true));

    @Test
    void everyPackageLoadsWithItsOwnReferences() {
        Map<String, DubheSkillDefinition> byName = byName();

        assertEquals(3, byName.size(), "task, search and diplomacy");

        DubheSkillDefinition work = byName.get("task");
        assertTrue(work.metadata().description().contains("组合工具"), "场景做法：先找组合工具，原子工具兜底");
        assertTrue(work.body().contains("references/boundaries.md"), "the entry points at references");
        assertEquals(1, work.references().size());
        assertTrue(work.reference("references/boundaries.md").contains("失败"));
        assertTrue(work.body().contains("tianshu:player-tools"), "tool usage lives in the platform skill");

        DubheSkillDefinition search = byName.get("search");
        assertTrue(search.metadata().description().contains("手册"), "the entry says what to try first");
        assertTrue(search.body().contains("references/book.md"), "the entry points at the references");
        assertEquals(3, search.references().size(), "book / wiki / failures");
        assertTrue(search.reference("references/book.md").contains("三步退路"),
                "查手册打不中时怎么退，写在书那篇里");
        assertTrue(search.reference("references/failures.md").contains("没查到"),
                "查不到怎么说，与外交的 failures 对齐");

        DubheSkillDefinition diplomacy = byName.get("diplomacy");
        assertEquals(5, diplomacy.references().size(), "discovery / relay / progress / permissions / failures");
        assertTrue(diplomacy.body().contains("references/relay.md"), "relay is a reference of diplomacy");
        assertTrue(diplomacy.reference("references/relay.md").contains("taskId"),
                "the relay reference explains the acceptance receipt");
    }

    @Test
    void theAdapterProvidesProgressiveDisclosure() {
        DubheSkill skill = skill("task");

        assertEquals("task", skill.id());
        assertTrue(skill.spec().description().contains("场景做法"));

        JsonObject body = skill.executor().execute(CONTEXT, new JsonObject()).join();
        assertEquals("OK", body.get("outcome").getAsString());
        assertTrue(body.get("body").getAsString().contains("先看有没有组合工具"));

        JsonObject args = new JsonObject();
        args.addProperty("reference", "references/boundaries.md");
        JsonObject reference = skill.executor().execute(CONTEXT, args).join();
        assertEquals("OK", reference.get("outcome").getAsString());
        assertTrue(reference.get("body").getAsString().contains("游戏里的原因"));

        JsonObject missing = new JsonObject();
        missing.addProperty("reference", "references/nope.md");
        JsonObject failed = skill.executor().execute(CONTEXT, missing).join();
        assertEquals("FAILED", failed.get("outcome").getAsString());
        assertEquals("UNKNOWN_REFERENCE", failed.get("reason").getAsString());
    }

    @Test
    void theDiplomacyPackageReadsItsRelayReferenceOnDemand() {
        DubheSkill diplomacy = skill("diplomacy");

        JsonObject entry = diplomacy.executor().execute(CONTEXT, new JsonObject()).join();
        assertTrue(entry.get("body").getAsString().contains("最短往返"), "the entry carries one canonical round trip");

        JsonObject args = new JsonObject();
        args.addProperty("reference", "references/relay.md");
        JsonObject reference = diplomacy.executor().execute(CONTEXT, args).join();
        assertEquals("OK", reference.get("outcome").getAsString());
        assertTrue(reference.get("body").getAsString().contains("不重复投递同一件事"));
    }

    @Test
    void packageSkillsRegisterLikeAnyOtherSkill() {
        DubheSkillRegistry registry = new DubheSkillRegistry();
        DubheSkillPackageResourceLoader.loadBuiltin().forEach(registry::register);

        assertTrue(registry.find("task").isPresent());
        assertTrue(registry.find("search").isPresent());
        assertTrue(registry.find("diplomacy").isPresent());
        assertEquals(3, registry.size());
        assertFalse(registry.find("task").orElseThrow().spec().description().isBlank());
    }

    private static Map<String, DubheSkillDefinition> byName() {
        return DubheSkillPackageResourceLoader.loadBuiltinDefinitions().stream()
                .collect(Collectors.toMap(definition -> definition.metadata().name(), Function.identity()));
    }

    private static DubheSkill skill(String name) {
        List<DubheSkill> skills = DubheSkillPackageResourceLoader.loadBuiltin();
        return skills.stream().filter(skill -> skill.id().equals(name)).findFirst().orElseThrow();
    }
}