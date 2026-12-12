package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.capability.CapabilityCatalog;
import com.rheinmetal.tianshu.api.capability.CapabilityId;
import com.rheinmetal.tianshu.api.capability.CapabilityDescriptor;
import com.rheinmetal.tianshu.api.tool.TianshuTool;
import com.rheinmetal.tianshu.api.tool.TianshuTools;
import com.rheinmetal.tianshu.api.tool.ToolId;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the client actually offers: the built-in catalogue is the list a model is allowed to call, so a port the
 * server registered is worth nothing to the user unless the tool that reaches it is in this catalogue and advertised
 * in the capability table the client renders.
 *
 * <p>The server-side game tests call the ports directly; they cannot see this catalogue. This test is the other half
 * of that chain — the declaration side — and it deliberately names the tools the version matrix's §7.2 row promises
 * for every adapter, so a row that says "registered" cannot go stale while the catalogue says otherwise.</p>
 */
class BuiltinServerToolsTest {

    /** The six player-facing actions the version matrix's server-action row covers. */
    private static final List<String> PORT_BACKED_ROW = List.of(
            "minecraft:loot.query",
            "minecraft:block.interact",
            "minecraft:craft.recipe",
            "minecraft:container.transfer",
            "minecraft:block.machine",
            "minecraft:recipe.query"
    );

    private static Set<String> catalogue() {
        Set<String> ids = new LinkedHashSet<>();
        BuiltinServerTools.forEach(tool -> ids.add(String.valueOf(tool.id())));
        return ids;
    }

    @Test
    void everyPortTheMatrixPromisesIsOfferedByTheClient() {
        Set<String> offered = catalogue();
        for (String id : PORT_BACKED_ROW) {
            assertTrue(offered.contains(id),
                    id + " is missing from the built-in catalogue; the matrix row claims its port is registered, so "
                            + "the declaration that reaches it must be here too (catalogue=" + offered.size() + " tools)");
        }
    }

    /**
     * A tool that is in this list but cannot reach the registry is invisible to the caller: the catalogue a model
     * sees is built from the registry, so registering has to succeed for every one of them.
     */
    @Test
    void everyOfferedToolRegistersUnderItsOwnId() {
        List<ToolId> registered = new java.util.ArrayList<>();
        try {
            BuiltinServerTools.forEach(tool -> {
                TianshuTools.register(tool);
                registered.add(tool.id());
            });
            for (String id : PORT_BACKED_ROW) {
                ToolId tool = ToolId.parse(id);
                assertTrue(registered.contains(tool), tool + " is not in the built-in catalogue at all");
                assertTrue(TianshuTools.isEnabled(tool),
                        tool + " is registered but reported disabled, so it would never be offered to the caller");
            }
        } finally {
            registered.forEach(TianshuTools::unregister);
        }
    }

    @Test
    void theCatalogueHasNoDuplicateIds() {
        Set<String> seen = new LinkedHashSet<>();
        BuiltinServerTools.forEach((TianshuTool<?, ?> tool) -> {
            String id = String.valueOf(tool.id());
            assertTrue(seen.add(id), id + " is offered twice: the second registration silently replaces the first");
        });
    }
}