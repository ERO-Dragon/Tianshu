package com.rheinmetal.tianshu.dubhe.agent.skill.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.dubhe.agent.skill.DubheSkill;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheCapabilityToolsTest {

    private static DubheSkill skill(String id) {
        AtomicBoolean asked = new AtomicBoolean();
        List<DubheSkill> skills = DubheCapabilityTools.skills(() -> {
            asked.set(true);
            throw new IllegalStateException("测试里不该真的去要调用方");
        });
        return skills.stream().filter(skill -> skill.id().equals(id)).findFirst().orElseThrow();
    }

    private static JsonObject args(String id) {
        JsonObject args = new JsonObject();
        if (id != null) {
            args.addProperty("id", id);
        }
        return args;
    }

    @Test
    void theDirectoryStaysTwoToolsNoMatterHowManyAbilitiesExist() {
        assertEquals(2, DubheCapabilityTools.skills(() -> {
            throw new IllegalStateException("不该被调用");
        }).size(), "能力再多也只是 read / call 两条");
    }

    @Test
    void aCallWithoutANamespaceIsRefusedBeforeReachingThePlatform() {
        JsonObject refused = skill(DubheCapabilityTools.CALL_ID).executor().execute(null, args("container.inspect"))
                .join();

        assertEquals("FAILED", refused.get("outcome").getAsString(), "不带命名空间的 id 不是能力 id");
        assertEquals("BAD_ID", refused.get("reason").getAsString());
    }

    @Test
    void aMissingIdIsRefusedTheSameWay() {
        JsonObject refused = skill(DubheCapabilityTools.CALL_ID).executor().execute(null, args(null)).join();

        assertEquals("BAD_ID", refused.get("reason").getAsString());
    }

    @Test
    void bothToolsCarryTheArgumentsTheModelNeeds() {
        assertEquals("object", skill(DubheCapabilityTools.READ_ID).spec().inputSchema().get("type").getAsString());
        assertTrue(skill(DubheCapabilityTools.CALL_ID).spec().inputSchema()
                .getAsJsonArray("required").toString().contains("id"));
    }
}