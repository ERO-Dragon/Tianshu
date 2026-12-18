package com.rheinmetal.tianshu.api.game;

/** What one craft produced, or why it did not. */
public record CraftResult(String itemId, int count, boolean crafted, String message, ActionReport report) {

    public CraftResult(String itemId, int count, boolean crafted, String message) {
        this(itemId, count, crafted, message, null);
    }

    public CraftResult withReport(ActionReport report) {
        return new CraftResult(itemId, count, crafted, message, report);
    }
}
