package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptAssemblyBuilder;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptBuildContext;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptContributor;
public final class DubheCurrentInputPromptContributor implements DubhePromptContributor {
    public static final String SECTION_ID = "current_input";

    @Override
    public String sectionId() {
        return SECTION_ID;
    }

    @Override
    public void contribute(DubhePromptBuildContext context, DubhePromptAssemblyBuilder builder) {
        String text = context.request() == null ? "" : context.request().userText();
        String deliverySnapshot = context.context() == null ? "" : context.context().deliverySnapshot();
        if (!deliverySnapshot.isBlank()) {
            builder.addTailSection("<delivery_context>\n" + deliverySnapshot.strip() + "\n</delivery_context>");
        }
        builder.addCurrentInput(limit(text, context.budget().maxCurrentInputChars()));
    }

    private String limit(String value, int maxChars) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.strip();
        if (maxChars <= 0 || normalized.length() <= maxChars) {
            return maxChars <= 0 ? "" : normalized;
        }
        int end = maxChars;
        if (Character.isHighSurrogate(normalized.charAt(end - 1))
                && end < normalized.length()
                && Character.isLowSurrogate(normalized.charAt(end))) {
            end--;
        }
        return normalized.substring(0, end);
    }
}
