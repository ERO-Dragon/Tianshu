package com.rheinmetal.tianshu.api.game;

/** What one transfer moved, or why it moved nothing. */
public record ContainerTransferResult(String itemId, int moved, String message, ActionReport report) {

    public ContainerTransferResult(String itemId, int moved, String message) {
        this(itemId, moved, message, null);
    }

    public ContainerTransferResult withReport(ActionReport report) {
        return new ContainerTransferResult(itemId, moved, message, report);
    }
}
