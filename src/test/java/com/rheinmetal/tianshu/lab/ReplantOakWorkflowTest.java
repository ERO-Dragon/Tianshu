package com.rheinmetal.tianshu.lab;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rheinmetal.tianshu.api.capability.CapabilityBinding;
import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityKind;
import com.rheinmetal.tianshu.api.tool.ToolAutonomy;
import com.rheinmetal.tianshu.api.tool.ToolCaller;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ReplantOakWorkflowTest {
    @Test
    void publicWorkflowBindsTheTwoTrunkHitsAndPlantsAgainstTheirSoil() throws Exception {
        var args = JsonParser.parseString("""
                {"body":"walker","approachX":9.5,"feetY":65,"approachZ":3.5,"soilY":64}
                """).getAsJsonObject();
        Map<String, String> replies = Map.of("move", "{}", "scan", """
                {"blocks":[{"x":10,"y":65,"z":3},{"x":10,"y":66,"z":3}]}
                """, "mine", "{}", "pickup", """
                {"items":[{"itemId":"minecraft:oak_log","count":2}]}
                """, "place", "{\"placed\":true}");
        var calls = new ArrayList<String>();
        var bound = new ArrayList<JsonObject>();
        var caller = ToolCaller.agent(LabWorkflow.NAMESPACE, false, ToolAutonomy.CONSERVATIVE);
        var removal = LabWorkflow.install();
        try {
            for (var entry : replies.entrySet()) {
                var name = entry.getKey();
                var id = CapabilityId.of("minecraft", "entity." + name);
                CapabilityCatalog.register(new CapabilityDescriptor(id, CapabilityKind.of("test"), CapabilityBinding.LOCAL,
                        name, ToolSide.SERVER, ToolPermission.EVERYONE, LabWorkflow.NAMESPACE, new JsonObject()), (ctx, input) -> {
                    calls.add(name);
                    bound.add(input);
                    var response = new JsonObject();
                    response.addProperty("ok", true);
                    response.add("result", JsonParser.parseString(entry.getValue()));
                    return CompletableFuture.completedFuture(response);
                });
            }
            var reply = CapabilityCatalog.invoke(LabWorkflow.REPLANT_OAK, args, caller, ToolSide.SERVER)
                    .get(3, TimeUnit.SECONDS);
            assertTrue(reply.get("ok").getAsBoolean(), reply.toString());
            assertEquals(List.of("move", "scan", "mine", "mine", "pickup", "place"), calls);
            assertTrue(bound.stream().allMatch(input -> input.get("body").getAsString().equals("walker")));
            assertEquals(66, bound.get(2).get("y").getAsInt());
            assertEquals(65, bound.get(3).get("y").getAsInt());
            var planting = bound.getLast();
            assertEquals(10, planting.get("x").getAsInt());
            assertEquals(64, planting.get("y").getAsInt());
            assertEquals(3, planting.get("z").getAsInt());
            assertEquals("up", planting.get("face").getAsString());
            assertEquals("minecraft:oak_sapling", planting.get("item").getAsString());
            var outputs = reply.getAsJsonObject("result").getAsJsonObject("outputs");
            assertTrue(outputs.get("planted").getAsBoolean());
            assertEquals(2, outputs.getAsJsonArray("collected").get(0).getAsJsonObject().get("count").getAsInt());
        } finally {
            removal.run();
            replies.keySet().forEach(name -> CapabilityCatalog.unregister(CapabilityId.of("minecraft", "entity." + name)));
        }
    }
}
