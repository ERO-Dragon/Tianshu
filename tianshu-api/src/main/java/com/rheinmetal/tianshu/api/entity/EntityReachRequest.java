package com.rheinmetal.tianshu.api.entity;

import java.util.Objects;

/** Read-only preflight for one supported action at the body's current position. */
public record EntityReachRequest(Action action, BlockTarget block, EntityTarget entity, String itemId) {

    public enum Action {
        MINE,
        ATTACK,
        PLACE,
        INTERACT
    }

    public EntityReachRequest {
        Objects.requireNonNull(action, "action");
        switch (action) {
            case MINE, INTERACT -> requireBlock(block);
            case PLACE -> {
                requireBlock(block);
                if (itemId == null || itemId.isBlank()) {
                    throw new IllegalArgumentException("placing requires an item id");
                }
                itemId = itemId.strip();
            }
            case ATTACK -> requireEntity(entity);
        }
        if ((action == Action.ATTACK) != (entity != null)) {
            throw new IllegalArgumentException("entity target does not match the reach action");
        }
        if ((action == Action.ATTACK && block != null) || (action != Action.ATTACK && block == null)) {
            throw new IllegalArgumentException("block target does not match the reach action");
        }
        if (action != Action.PLACE && itemId != null) {
            throw new IllegalArgumentException("only placement accepts an item id");
        }
    }

    public static EntityReachRequest mine(BlockTarget target) {
        return new EntityReachRequest(Action.MINE, target, null, null);
    }

    public static EntityReachRequest attack(EntityTarget target) {
        return new EntityReachRequest(Action.ATTACK, null, target, null);
    }

    public static EntityReachRequest place(BlockTarget target, String itemId) {
        return new EntityReachRequest(Action.PLACE, target, null, itemId);
    }

    public static EntityReachRequest interact(BlockTarget target) {
        return new EntityReachRequest(Action.INTERACT, target, null, null);
    }

    private static void requireBlock(BlockTarget target) {
        if (target == null) {
            throw new IllegalArgumentException("a block target is required");
        }
    }

    private static void requireEntity(EntityTarget target) {
        if (target == null || target.id() == null || target.id().isBlank()) {
            throw new IllegalArgumentException("an entity target is required");
        }
    }
}
