package com.rheinmetal.tianshu.mc.body;

import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.MoveMode;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The carriers this adapter can give an agent: a point in the world, a declared body, and a simulated player.
 *
 * <p>Capabilities describe what the carrier is, not which tools exist yet. A declared body can walk to a destination
 * and act with its hands; the simulated player can act but not navigate, because vanilla has no navigation to lend a
 * player.</p>
 */
public enum BodyKind {

    /** A vanilla marker: invisible, no health, no collision, no inventory and no hands. It is repositioned. */
    MARKER(Set.of(), Set.of()),

    /**
     * A body a requesting module declared, carried by the adapter's generic walking entity for now.
     *
     * <p>The module names it {@code <module>:<name>} and declares its size and fire immunity in
     * {@code META-INF/tianshu/body_types.json}; it never registers an {@code EntityType} itself. The token
     * {@code custom} asks for that same generic carrier under the adapter's own type.</p>
     */
    CUSTOM(Set.of(EntityCapability.MOVE, EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
            EntityCapability.MINE, EntityCapability.ATTACK, EntityCapability.INVENTORY),
            Set.of(MoveMode.WALK)),

    /**
     * A human: a real {@code ServerPlayer} in the player list, with the player's own inventory.
     *
     * <p>It has {@code MOVE}, because it can be moved, but no native movement mode: a player has no pathfinding of
     * its own, so the platform drives it — planning a route and pressing the keys a player would press. That is the
     * same distinction {@code nativeMovementModes()} reports, not a second rule.</p>
     *
     * <p>It deliberately declares no {@code MOVE}: there is no vanilla navigation to hand a destination to, so the
     * driver finds the route and presses the keys through {@code EntityInputPort}. {@code entity.move} therefore
     * answers {@code UNSUPPORTED_ACTOR} instead of pretending to walk.</p>
     */
    HUMAN(Set.of(EntityCapability.MOVE, EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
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
        String name = token.trim().toLowerCase(Locale.ROOT);
        // Records and commands written before the rename say walker; the type did not change, only its name, so an old
        // save must still find its body instead of losing it to a rename.
        if ("walker".equals(name)) {
            return Optional.of(CUSTOM);
        }
        // Same for the body kind that used to be called player; it is the same carrier under a new name.
        if ("player".equals(name)) {
            return Optional.of(HUMAN);
        }
        for (BodyKind kind : values()) {
            if (kind.token().equals(name)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}