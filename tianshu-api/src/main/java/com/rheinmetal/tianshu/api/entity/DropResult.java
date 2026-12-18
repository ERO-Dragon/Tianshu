package com.rheinmetal.tianshu.api.entity;

/** What a drop actually threw on the ground; an empty id with zero count means nothing was dropped. */
public record DropResult(String itemId, int dropped, com.rheinmetal.tianshu.api.game.ActionReport report) {

    public DropResult(String itemId, int dropped) {
        this(itemId, dropped, null);
    }

    public DropResult withReport(com.rheinmetal.tianshu.api.game.ActionReport report) {
        return new DropResult(itemId, dropped, report);
    }

    public DropResult {
        if (itemId == null) {
            throw new IllegalArgumentException("itemId is required");
        }
        if (dropped < 0) {
            throw new IllegalArgumentException("dropped must not be negative");
        }
    }
}
