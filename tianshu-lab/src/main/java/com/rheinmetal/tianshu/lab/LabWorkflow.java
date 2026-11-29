package com.rheinmetal.tianshu.lab;

import com.rheinmetal.tianshu.api.entity.ActorRef;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilitySharing;
import com.rheinmetal.tianshu.api.capability.WorkflowDeclaration;
import com.rheinmetal.tianshu.api.capability.WorkflowInstaller;
import com.rheinmetal.tianshu.api.capability.WorkflowInput;
import com.rheinmetal.tianshu.api.capability.WorkflowValue;
import com.rheinmetal.tianshu.api.capability.WorkflowStep;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.util.List;
import java.util.Map;

/**
 * The reference composite capability: gather a number of one block type nearby.
 *
 * <p>It lives here, not in the base, for a reason worth keeping: the base provides the <em>channel</em> and ships no
 * workflows of its own, so the first workflow anyone reads is one a module published — through the same registration path
 * a third-party module would use, and removed again when the module stops.</p>
 *
 * <p>Every step is a capability the base already has, which is the point of publishing steps as data: nothing here
 * reaches into game code, it says <em>what to do in which order</em>, and the base's executor does it as the caller.</p>
 */
public final class LabWorkflow {

    /** Namespace of everything this bench publishes. */
    public static final String NAMESPACE = "tianshu_lab";

    public static final CapabilityId REPLANT_OAK = CapabilityId.of(NAMESPACE, "workflow.replant_oak");

    /** Tool ids the plan is written in terms of — the base's own capabilities, nothing lab-specific. */
    private static final String SCAN = "minecraft:entity.scan";
    private static final String MOVE = "minecraft:entity.move";
    private static final String MINE = "minecraft:entity.mine";
    private static final String PICKUP = "minecraft:entity.pickup";

    private LabWorkflow() {
    }

    /**
     * What the bench publishes: a four-step plan with a declared cost.
     *
     * <p>The cost is not decoration — a model decides whether to run this from the declaration alone, and an operator
     * reads it to decide whether the plan is acceptable on their server.</p>
     */
    public static WorkflowDeclaration gather() {
        return new WorkflowDeclaration(
                CapabilityId.of(NAMESPACE, "workflow.gather"),
                "Gathers one block type from around the body: scans for it, walks to the first hit, mines it and picks "
                        + "up the drop. Takes the body, the block id and an optional search radius; answers with the "
                        + "block it looked for and the hits it found.",
                List.of(
                        WorkflowInput.required("body", WorkflowInput.Type.TEXT,
                                "the agent body that scans, walks and mines"),
                        WorkflowInput.required("block", WorkflowInput.Type.TEXT,
                                "the block id to collect, for example minecraft:stone"),
                        WorkflowInput.optional("radius", WorkflowInput.Type.INTEGER, 8,
                                "how far the scan looks, in blocks")),
                List.of(
                        WorkflowStep.of("scan", SCAN)
                                .withArg("body", WorkflowValue.input("body"))
                                .withArg("blocks", WorkflowValue.input("block"))
                                .withArg("radius", WorkflowValue.input("radius")),
                        WorkflowStep.of("walk", MOVE)
                                .withArg("body", WorkflowValue.input("body"))
                                .withArg("x", WorkflowValue.nodePath("scan", "blocks", "0", "x"))
                                .withArg("y", WorkflowValue.nodePath("scan", "blocks", "0", "y"))
                                .withArg("z", WorkflowValue.nodePath("scan", "blocks", "0", "z")),
                        WorkflowStep.of("mine", MINE)
                                .withArg("body", WorkflowValue.input("body"))
                                .withArg("x", WorkflowValue.nodePath("scan", "blocks", "0", "x"))
                                .withArg("y", WorkflowValue.nodePath("scan", "blocks", "0", "y"))
                                .withArg("z", WorkflowValue.nodePath("scan", "blocks", "0", "z")),
                        WorkflowStep.of("pickup", PICKUP)
                                .withArg("body", WorkflowValue.input("body"))),
                Map.of("block", WorkflowValue.input("block"),
                        "hits", WorkflowValue.nodeField("scan", "blocks")),
                40, true, ActorRef.Kind.BODY);
    }

    /** Harvests the two logs of the bench oak, from a clear approach beside its soil block. */
    public static WorkflowDeclaration replantOak() {
        var body = WorkflowValue.input("body");
        var scan = WorkflowStep.of("oak", SCAN).withArg("body", body)
                .withArg("blocks", "minecraft:oak_log").withArg("radius", 3).withArg("limit", 2);
        var walk = WorkflowStep.of("approach", MOVE).withArg("body", body)
                .withArg("mode", "walk").withArg("x", WorkflowValue.input("approachX"))
                .withArg("y", WorkflowValue.input("feetY")).withArg("z", WorkflowValue.input("approachZ"));
        var plant = WorkflowStep.of("plant", "minecraft:entity.place").withArg("body", body)
                .withArg("x", WorkflowValue.nodePath("oak", "blocks", "0", "x"))
                .withArg("z", WorkflowValue.nodePath("oak", "blocks", "0", "z"))
                .withArg("y", WorkflowValue.input("soilY")).withArg("face", "up")
                .withArg("item", "minecraft:oak_sapling");
        return new WorkflowDeclaration(REPLANT_OAK,
                "Harvest an isolated two-log oak and replant on its soil. The search radius of three blocks around the approach must contain only that trunk. The body needs an oak sapling.",
                List.of(WorkflowInput.required("body", WorkflowInput.Type.TEXT, "body holding the sapling"),
                        WorkflowInput.required("approachX", WorkflowInput.Type.NUMBER, "clear approach world X"),
                        WorkflowInput.required("feetY", WorkflowInput.Type.INTEGER, "standing height"),
                        WorkflowInput.required("approachZ", WorkflowInput.Type.NUMBER, "clear approach world Z"),
                        WorkflowInput.required("soilY", WorkflowInput.Type.INTEGER, "height of the soil below the trunk")),
                List.of(walk, scan, mineOak("upper", "1"), mineOak("base", "0"),
                        WorkflowStep.of("collect", PICKUP).withArg("body", body), plant),
                Map.of("collected", WorkflowValue.nodeField("collect", "items"),
                        "planted", WorkflowValue.nodeField("plant", "placed")), 40, true, ActorRef.Kind.BODY);
    }

    private static WorkflowStep mineOak(String name, String hit) {
        var step = WorkflowStep.of(name, MINE).withArg("body", WorkflowValue.input("body"));
        for (String axis : List.of("x", "y", "z")) {
            step = step.withArg(axis, WorkflowValue.nodePath("oak", "blocks", hit, axis));
        }
        return step;
    }

    /** Publishes the reference workflow; the returned action removes it again. */
    public static Runnable install() {
        Runnable gather = publish(gather());
        try {
            Runnable oak = publish(replantOak());
            return () -> {
                oak.run();
                gather.run();
            };
        } catch (RuntimeException failure) {
            gather.run();
            throw failure;
        }
    }

    private static Runnable publish(WorkflowDeclaration plan) {
        return WorkflowInstaller.install(plan, LabModuleRegistration.MOD_ID, ToolSide.SERVER,
                ToolPermission.EVERYONE, CapabilitySharing.ALL);
    }
}