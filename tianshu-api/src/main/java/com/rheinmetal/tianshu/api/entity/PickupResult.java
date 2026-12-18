package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActionReport;

import java.util.List;

/** Items actually stored by a pickup. A provider that cannot explain the result leaves reason absent. */
public record PickupResult(List<PickedItem> items, ActionReport report, Reason reason) {

    public enum Reason {
        /** Every eligible stack in range was collected. */
        NONE,
        /** No eligible stack was in range. */
        NOTHING_IN_RANGE,
        /** Some or all of the items in range did not fit. See items for the part that did. */
        NO_SPACE
    }

    public PickupResult(List<PickedItem> items) {
        this(items, null);
    }

    public PickupResult(List<PickedItem> items, ActionReport report) {
        this(items, report, null);
    }

    public PickupResult withReport(ActionReport report) {
        return new PickupResult(items, report, reason);
    }

    public PickupResult {
        items = List.copyOf(items);
    }
}
