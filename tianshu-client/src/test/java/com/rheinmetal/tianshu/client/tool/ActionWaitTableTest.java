package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.ActionWaits;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wait limits live in one table, and the three places that repeat them follow it.
 *
 * <p>They had drifted apart before: a document promised a limit the code did not keep, and the numbers existed in six
 * spots across two repositories. A table is only one source of truth if something fails when a copy moves, so this
 * checks the copies — the tool policy and the sentence a model reads.</p>
 */
class ActionWaitTableTest {

    private static final List<TianshuTool<?, ?>> WAITING_TOOLS =
            List.of(new BodyMineTool(), new BodyMoveTool(), new BodyItemUseTool());

    @Test
    void everyBudgetKeepsItsOrdering() {
        for (ActionWaits.Wait wait : ActionWaits.ALL) {
            // The record enforces this in its constructor; the loop keeps the rule visible where it is relied on.
            assertTrue(wait.actionMillis() < wait.toolMillis(),
                    wait.tool() + ": the action must give up before the caller stops waiting");
            assertTrue(wait.actionTicks() > 0 && wait.waitSeconds() > 0, wait.tool());
        }
    }

    @Test
    void theToolPoliciesTakeTheirLimitFromTheTable() {
        for (ActionWaits.Wait wait : ActionWaits.ALL) {
            TianshuTool<?, ?> tool = WAITING_TOOLS.stream()
                    .filter(candidate -> candidate.id().name().equals(wait.tool()))
                    .findFirst().orElse(null);
            assertNotNull(tool, "no tool is registered under " + wait.tool());
            assertEquals(wait.toolMillis(), tool.policy().timeoutMillis(), wait.tool());
            assertEquals(wait.cancelable(), tool.policy().cancelable(), wait.tool());
        }
    }

    @Test
    void theDocumentAModelReadsQuotesTheSameLimit() throws Exception {
        for (ActionWaits.Wait wait : ActionWaits.ALL) {
            String path = "/tianshu/skills/entity-tools/references/" + wait.tool() + ".md";
            try (var input = getClass().getResourceAsStream(path)) {
                assertNotNull(input, path);
                String document = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(document.contains(Long.toString(wait.waitSeconds())), path);
                assertTrue(document.contains("unconfirmed"), path);
            }
        }
    }
}
