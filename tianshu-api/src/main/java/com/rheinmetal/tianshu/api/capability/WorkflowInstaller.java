package com.rheinmetal.tianshu.api.capability;

import com.google.gson.JsonObject;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolPermission;
import com.rheinmetal.tianshu.api.tool.ToolSide;

import java.util.Objects;

/**
 * Installs a published workflow: one capability row, and one tool the model can call.
 *
 */
public final class WorkflowInstaller {

    private WorkflowInstaller() {
    }

    /**
     * Publishes {@code plan} and returns the action that removes it again.
     *
     * <p>Removal takes both registrations out, so a module that unloads leaves neither a stale tool nor a row pointing at
     * a handler that no longer exists.</p>
     */
    public static Runnable install(WorkflowDeclaration plan, String provider, ToolSide side, ToolPermission permission) {
        return install(plan, provider, side, permission, CapabilitySharing.NONE);
    }

    /**
     * The same, with the sharing declaration the provider wants. A workflow is private unless it says otherwise:
     * publishing a composition that nobody may see is legal, but it is not the default.
     */
    public static Runnable install(WorkflowDeclaration plan, String provider, ToolSide side, ToolPermission permission,
                                   CapabilitySharing sharing) {
        Objects.requireNonNull(plan, "plan");
        String owner = provider == null || provider.isBlank() ? "unknown" : provider;
        ToolPermission effective = permission == null ? ToolPermission.EVERYONE : permission;

        WorkflowTool tool = new WorkflowTool(plan, effective, side == null ? ToolSide.SERVER : side);
        JsonObject attributes = new JsonObject();
        attributes.addProperty("enabled", tool.basePolicy().enabledByDefault());
        CapabilityCatalog.describeAutonomy(tool, attributes);
        attributes.addProperty("steps", plan.stepCount());
        // The step list travels with the row so the composition can be read without running it: "what does this
        // workflow actually do" must be answerable from data, or the only way to find out is to execute it.
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        plan.steps().forEach(step -> steps.add(step.capability().toString()));
        attributes.add("stepList", steps);
        // The public contract travels with the row for the same reason the step list does: "what can I pass to this"
        // and "what does it return" must be answerable from the catalogue, without running it to find out.
        com.google.gson.JsonArray inputs = new com.google.gson.JsonArray();
        plan.inputList().forEach(input -> {
            JsonObject parameter = input.schema();
            parameter.addProperty("name", input.name());
            parameter.addProperty("required", input.required());
            inputs.add(parameter);
        });
        if (!inputs.isEmpty()) {
            attributes.add("inputList", inputs);
        }
        com.google.gson.JsonArray outputList = new com.google.gson.JsonArray();
        plan.outputMap().keySet().forEach(outputList::add);
        if (!outputList.isEmpty()) {
            attributes.add("outputList", outputList);
        }
        (sharing == null ? CapabilitySharing.NONE : sharing).into(attributes);
        attributes.addProperty("expectedSeconds", plan.expectedSeconds());
        attributes.addProperty("changesWorld", plan.changesWorld());
        CapabilityDescriptor descriptor = new CapabilityDescriptor(
                plan.id(),
                CapabilityKind.WORKFLOW,
                CapabilityBinding.LOCAL,
                plan.description(),
                tool.executionSide(),
                effective,
                owner,
                attributes);
        CapabilityCatalog.publishWorkflow(descriptor, tool);
        return () -> TianshuTools.unregister(tool);
    }

}
