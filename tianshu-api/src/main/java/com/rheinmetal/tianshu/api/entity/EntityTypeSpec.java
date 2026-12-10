package com.rheinmetal.tianshu.api.entity;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A module's declaration of one entity type it wants the adapter to register.
 *
 * <p>The declaration is platform-free on purpose: the adapter owns the loader call, and the neutral part is only what
 * the game needs to build a type — identifier, size, whether fire hurts it, and which capabilities the body has.
 * Behaviour never comes from the class; it comes from the capability set and the ports, so every declared type can
 * share one entity class.</p>
 *
 * <p>Capabilities are what the declaring module says the body can do, and they are a ceiling as well as a list: a
 * declared type that leaves {@code MOVE} out has no native movement however it is drawn, and {@code entity.move}
 * answers {@code UNSUPPORTED_ACTOR}. A declaration that says nothing gets the walking carrier's set, so the smallest
 * useful declaration is still just a name.</p>
 *
 * <p>Declarations must be made <b>before the loader's registration event</b>: Minecraft accepts entity types only
 * during that pass, so a declaration made later is refused by {@link EntityTypes} instead of being silently dropped at
 * spawn time.</p>
 *
 * @param modId        the registering mod, used as the namespace
 * @param name         the path inside that namespace
 * @param width        collision width in blocks, positive
 * @param height       collision height in blocks, positive
 * @param fireImmune   whether fire and lava leave it unharmed
 * @param capabilities what this body can do; empty means it only exists and can be moved by an operator
 * @param maxHealth    hit points this body starts with and heals to; 20 is a vanilla player
 */
public record EntityTypeSpec(String modId, String name, float width, float height, boolean fireImmune,
                             Set<EntityCapability> capabilities, float maxHealth) {

    /** Hit points a declaration gets when it names none: a vanilla player. */
    public static final float DEFAULT_MAX_HEALTH = 20.0F;

    /** The set a declaration gets when it names none: everything a living carrier with hands can do. */
    public static final Set<EntityCapability> WALKING_CAPABILITIES = Collections.unmodifiableSet(
            EnumSet.of(EntityCapability.MOVE, EntityCapability.LOOK, EntityCapability.USE, EntityCapability.PLACE,
                    EntityCapability.MINE, EntityCapability.ATTACK, EntityCapability.INVENTORY));

    public EntityTypeSpec {
        modId = requireIdentifier(modId, "modId");
        name = requireIdentifier(name, "name");
        if (!Float.isFinite(width) || width <= 0.0F) {
            throw new IllegalArgumentException("width must be positive: " + width);
        }
        if (!Float.isFinite(height) || height <= 0.0F) {
            throw new IllegalArgumentException("height must be positive: " + height);
        }
        if (!Float.isFinite(maxHealth) || maxHealth <= 0.0F) {
            throw new IllegalArgumentException("maxHealth must be positive: " + maxHealth);
        }
        capabilities = capabilities == null
                ? WALKING_CAPABILITIES
                : Collections.unmodifiableSet(EnumSet.copyOf(capabilities.isEmpty()
                        ? EnumSet.noneOf(EntityCapability.class) : capabilities));
    }

    /** A declaration that keeps every capability of a walking carrier and a player's hit points. */
    public EntityTypeSpec(String modId, String name, float width, float height, boolean fireImmune) {
        this(modId, name, width, height, fireImmune, WALKING_CAPABILITIES, DEFAULT_MAX_HEALTH);
    }

    /** Whether this body walks natively; movement is the one capability the adapter's carrier implements itself. */
    public boolean walks() {
        return capabilities.contains(EntityCapability.MOVE);
    }

    /** The {@code modId:name} identifier a spawn call and a registry entry both use. */
    public String id() {
        return modId + ":" + name;
    }

    private static String requireIdentifier(String value, String field) {
        Objects.requireNonNull(value, field);
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        for (int index = 0; index < trimmed.length(); index++) {
            char character = trimmed.charAt(index);
            boolean allowed = (character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9')
                    || character == '_' || character == '-' || character == '.';
            if (!allowed) {
                throw new IllegalArgumentException(field + " may only contain [a-z0-9_.-]: " + value);
            }
        }
        return trimmed;
    }
}