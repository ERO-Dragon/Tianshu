package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.tool.ToolError;
import com.rheinmetal.tianshu.api.tool.ToolException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InventoryQuerySourceTest {
    @Test
    void noLocalPlayerReportsUnavailable() {
        var refusal = assertThrows(ToolException.class, () -> InventoryQuerySource.snapshot(null));
        assertEquals(ToolError.UNAVAILABLE, refusal.code());
    }
}
