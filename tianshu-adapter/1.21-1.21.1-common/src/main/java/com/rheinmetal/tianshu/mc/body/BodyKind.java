package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.MoveMode;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The carriers this adapter can give an agent. Three are scenery or props — a point in the world, a floating stand, a
 * pathfinder mob — and the fourth is a simulated player.
 *
 * <p>Capabilities describe what the carrier is, not which tools exist yet. {@code MOVE} and {@code LOOK} are true of
 * the three movable carriers; {@code MINE}, {@code ATTACK}, {@code USE}, {@code PLACE} and {@code INVENTORY} belong to
 * the carriers with a living body and an inventory, because those actions go through a player-typed API or an entity
 * path.</p>
 */
public enum BodyKind {

    /** A vanilla marker: invisible, no health, no collision, no inventory and no hands. It is repositioned. */
    MARKER(Set.of(EntityCapability.MOVE, EntityCapability.LOOK), Set.of()),

    /** A gravity-free armour stand: it carries a 36-slot inventory and can use, place, strike and break. */
    STAND(Set.of(EntityCapability.MOVE, EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
            EntityCapability.MINE, EntityCapability.ATTACK, EntityCapability.INVENTORY), Set.of()),

    /**
     * A pathfinder mob whose native movement is walking.
     */
    WALKER(Set.of(EntityCapability.MOVE, EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
            EntityCapability.MINE, EntityCapability.ATTACK, EntityCapability.INVENTORY),
            Set.of(MoveMode.WALK)),

    /**
     * A simulated player: a real {@code ServerPlayer} in the player list, with the player's own inventory.
     *
     * <p>It deliberately declares no {@code MOVE}: there is no vanilla navigation to hand a destination to, so the
     * driver finds the route and presses the keys through {@code EntityInputPort}. {@code entity.move} therefore
     * answers {@code UNSUPPORTED_ACTOR} instead of pretending to walk.</p>
     */
    PLAYER(Set.of(EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
            EntityCapability.MINE, EntityCapability.ATTACK, EntityCapability.INVENTORY), Set.of());

    private final Set<EntityCapability> capabilities;
    private final Set<MoveMode> movementModes;

    BodyKind(Set<EntityCapability> capabilities, Set<MoveMode> movementModes) {
        this.capabilities = capabilities;
        this.movementModes = movementModes;
    }

    public Set<EntityCapability> capabilities() {
        return capabilities;
    }

    /** Movement permitted at the survival ceiling. Direct repositioning is privileged. */
    public Set<MoveMode> movementModes() {
        return movementModes;
    }

    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses the command token; unknown tokens are empty rather than a silent default. */
    public static Optional<BodyKind> parse(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        for (BodyKind kind : values()) {
            if (kind.token().equals(token.trim().toLowerCase(Locale.ROOT))) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}