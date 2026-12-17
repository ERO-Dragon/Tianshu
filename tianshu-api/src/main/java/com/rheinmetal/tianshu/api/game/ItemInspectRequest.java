package com.rheinmetal.tianshu.api.game;

/**
 * Which slot of the actor's inventory to read.
 *
 * <p>The slot is the address {@code inventory} reported — a container index or an equipment position — so a caller that
 * has the listing can ask about one entry in it, worn items included, without the platform having to invent a second
 * addressing scheme.</p>
 */
public record ItemInspectRequest(ItemSlot at) {

    public ItemInspectRequest {
        if (at == null) {
            throw new IllegalArgumentException("an inspect request needs the slot to read");
        }
    }
}
