package com.rheinmetal.tianshu.api.game;

/** What one machine operation moved, or why it did nothing. */
public record MachineOpResult(String machineId, String operation, String itemId, int moved, String message,
                              ActionReport report) {

    public MachineOpResult(String machineId, String operation, String itemId, int moved, String message) {
        this(machineId, operation, itemId, moved, message, null);
    }

    public MachineOpResult withReport(ActionReport report) {
        return new MachineOpResult(machineId, operation, itemId, moved, message, report);
    }
}
