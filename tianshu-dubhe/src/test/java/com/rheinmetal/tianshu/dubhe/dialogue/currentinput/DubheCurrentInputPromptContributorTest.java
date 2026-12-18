package com.rheinmetal.tianshu.dubhe.dialogue.currentinput;

import com.rheinmetal.tianshu.dubhe.DubheRequest;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextBudget;
import com.rheinmetal.tianshu.dubhe.agent.context.DubheContextSnapshot;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptAssemblyBuilder;
import com.rheinmetal.tianshu.dubhe.dialogue.prompt.DubhePromptBuildContext;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptLanguage;
import com.rheinmetal.tianshu.dubhe.dialogue.system.DubhePromptProfile;
import com.rheinmetal.tianshu.dubhe.module.memory.DubheMemorySnapshot;
import com.rheinmetal.tianshu.dubhe.module.recentdialogue.DubheRecentDialogueSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DubheCurrentInputPromptContributorTest {

    @Test
    void deliveryContextIsSentWithTheCurrentInput() {
        DubheRequest request = new DubheRequest("request", "砍这棵树", "");
        DubheContextSnapshot context = new DubheContextSnapshot(
                null, DubheMemorySnapshot.empty(), DubheRecentDialogueSnapshot.empty(), List.of(),
                "crosshairTargetKind=BLOCK\ncrosshairTargetBlockPosition=-2,64,7");
        DubhePromptBuildContext buildContext = new DubhePromptBuildContext(
                request,
                context,
                DubheContextBudget.DEFAULT,
                DubhePromptLanguage.ZH_CN,
                DubhePromptProfile.defaultFor(null, DubhePromptLanguage.ZH_CN));
        DubhePromptAssemblyBuilder builder = new DubhePromptAssemblyBuilder();

        new DubheCurrentInputPromptContributor().contribute(buildContext, builder);

        var messages = builder.build().messages();
        String deliveryContext = messages.stream().map(message -> message.content())
                .filter(content -> content.contains("<delivery_context>"))
                .findFirst().orElseThrow();
        assertTrue(deliveryContext.contains("crosshairTargetBlockPosition=-2,64,7"), deliveryContext);
        assertEquals("砍这棵树", messages.get(messages.size() - 1).content());
    }

    @Test
    void currentInputRespectsItsCharacterBudget() {
        DubheContextBudget budget = new DubheContextBudget(0, 0, 0, 1_000, 0);
        DubhePromptBuildContext context = new DubhePromptBuildContext(
                new DubheRequest("request", "x".repeat(1_001), ""),
                DubheContextSnapshot.empty(),
                budget,
                DubhePromptLanguage.EN_US,
                DubhePromptProfile.defaultFor(null, DubhePromptLanguage.EN_US));
        DubhePromptAssemblyBuilder builder = new DubhePromptAssemblyBuilder();

        new DubheCurrentInputPromptContributor().contribute(context, builder);

        assertEquals(1_000, builder.build().messages().get(0).content().length());
    }
}
