package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.MoveMode;

import java.util.List;

/**
 * One body as the entity tools describe it: identity, owner, where it is and what it can do.
 *
 * <p>One shape for every tool that answers "which body": {@code entity.list} answers with a list of these and
 * {@code entity.spawn} with exactly one, so a caller that just created a body reads the same fields as one it found in
 * the list, and a field added for one is added for both.</p>
 *
 * <p>{@code owner} is the module the body belongs to — the one that may drive it and the only one that may release it.
 * It is reported because "may I use this body" cannot be answered from the id alone, and a caller that only learns the
 * answer by being refused has to try first and read the failure.</p>
 */
public record BodyView(
        String id,
        String owner,
        boolean operator,
        String dimension,
        double x,
        double y,
        double z,
        List<String> capabilities,
        List<String> nativeMovementModes) {

    public BodyView {
        id = id == null ? "" : id;
        owner = owner == null ? "" : owner;
        dimension = dimension == null ? "" : dimension;
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        nativeMovementModes = nativeMovementModes == null ? List.of() : List.copyOf(nativeMovementModes);
    }

    /**
     * The projection every body tool uses.
     *
     * <p>The capability names are the platform's, not the carrier's: a caller that has to branch on what a body can do
     * should branch on one vocabulary, whichever kind of body it happens to be. {@code ANY} is left out of the movement
     * modes because it names no way of moving.</p>
     */
    public static BodyView of(EntityActor body) {
        return new BodyView(
                body.id(),
                body.ownerModule(),
                body.operator(),
                body.position().dimension(),
                body.position().x(),
                body.position().y(),
                body.position().z(),
                body.capabilities().stream().map(EntityCapability::name).sorted().toList(),
                body.nativeMovementModes().stream().filter(mode -> mode != MoveMode.ANY)
                        .map(MoveMode::name).sorted().toList());
    }
}
