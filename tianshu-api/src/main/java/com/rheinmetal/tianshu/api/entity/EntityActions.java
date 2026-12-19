package com.rheinmetal.tianshu.api.entity;

import com.rheinmetal.tianshu.api.game.ActorStatusPort;
import com.rheinmetal.tianshu.api.game.BlockInteractPort;
import com.rheinmetal.tianshu.api.game.BlockMachinePort;
import com.rheinmetal.tianshu.api.game.BlockPlacePort;
import com.rheinmetal.tianshu.api.game.ContainerTransferPort;
import com.rheinmetal.tianshu.api.game.CraftPort;
import com.rheinmetal.tianshu.api.game.ItemInspectPort;

import java.util.Optional;

/**
 * The action handlers a body provider offers for its carriers.
 *
 * <p>One member per capability port, and each member is optional: a provider returns only the handlers its carrier
 * can actually perform. Declaring a capability without a matching handler is a provider bug, and reaches the caller
 * as {@code UNAVAILABLE} instead of a silent no-op.</p>
 *
 * <p>The interface grows one port at a time, so every addition is a default method and an existing provider keeps
 * compiling.</p>
 */
public interface EntityActions {

    /** Authoritative state reported by this carrier through entity.status. */
    default Optional<ActorStatusPort> status() {
        return Optional.empty();
    }

    /** Moving and turning, behind {@code body.move} and {@code body.look}. */
    default Optional<EntityMotionPort> motion() {
        return Optional.empty();
    }

    /**
     * Driving by held input, for a body with no vanilla navigation of its own.
     *
     * <p>Such a body leaves {@link #motion()} empty and answers {@code UNSUPPORTED_ACTOR} from {@code entity.move}:
     * the driving mod finds the route and this port presses the keys.</p>
     */
    default Optional<EntityInputPort> input() {
        return Optional.empty();
    }

    /** Breaking and striking, behind {@code body.mine} and {@code body.attack}. */
    default Optional<EntityActionPort> action() {
        return Optional.empty();
    }

    /** Action-specific, read-only preflight for the body's current position. */
    default Optional<EntityReachPort> reach() {
        return Optional.empty();
    }

    /** Picking up and equipping, behind {@code body.pickup} and {@code body.equip}. */
    default Optional<EntityItemPort> items() {
        return Optional.empty();
    }

    /** Scanning, gaze and inventory reads, behind the entity perception tools. */
    default Optional<EntityQueryPort> query() {
        return Optional.empty();
    }

    /**
     * Reading one item inside the carrier, behind {@code entity.item.inspect}.
     *
     * <p>Separate from {@link #query()} because a listing is one question and "what is this stack, exactly" is another:
     * durability, enchantments and components live in the carrier's own storage, which only it can answer for. A carrier
     * that reports slots but not this leaves the model able to see an item and unable to judge it.</p>
     */
    default Optional<ItemInspectPort> itemInspect() {
        return Optional.empty();
    }

    /** Placing a block from the carrier's inventory, behind {@code block.place}. */
    default Optional<BlockPlacePort> placement() {
        return Optional.empty();
    }

    /** Using a block, behind {@code block.interact}. */
    default Optional<BlockInteractPort> interaction() {
        return Optional.empty();
    }

    /** Crafting with the carrier's inventory, behind {@code craft.recipe}. */
    default Optional<CraftPort> craft() {
        return Optional.empty();
    }

    /** Moving items between a container and the carrier, behind {@code container.transfer}. */
    default Optional<ContainerTransferPort> transfer() {
        return Optional.empty();
    }

    /** Working a furnace-family machine with the carrier's inventory, behind {@code block.machine}. */
    default Optional<BlockMachinePort> machine() {
        return Optional.empty();
    }

    /** Using the item in the active slot (instant uses), behind {@code item.use}. */
    default Optional<EntityItemUsePort> itemUse() {
        return Optional.empty();
    }

    /** Optional even for carriers that can use items in a single call. */
    default Optional<EntityItemHoldPort> itemHold() {
        return Optional.empty();
    }

    /** Interacting with an entity, behind {@code entity.use}. */
    default Optional<EntityUsePort> entityUse() {
        return Optional.empty();
    }

    /** Binding an appearance id to this carrier; see {@link EntityAppearancePort}. */
    default Optional<EntityAppearancePort> appearance() {
        return Optional.empty();
    }
}
