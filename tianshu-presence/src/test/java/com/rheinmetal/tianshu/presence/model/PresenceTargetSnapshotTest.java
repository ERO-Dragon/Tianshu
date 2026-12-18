package com.rheinmetal.tianshu.presence.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresenceTargetSnapshotTest {
    @Test
    void unidentifiedBlockTypeChangeIsObservableAtTheSamePosition() {
        PresenceTargetSnapshot stone = PresenceTargetSnapshot.block("", "Stone", 4, 70, -2);
        PresenceTargetSnapshot air = PresenceTargetSnapshot.block("", "Air", 4, 70, -2);

        assertFalse(stone.sameInteractionTarget(air));
    }

    @Test
    void unidentifiedEntitiesUseTheirAvailableDescriptionAsTheIdentityFallback() {
        PresenceTargetSnapshot maid = PresenceTargetSnapshot.entity("", "mod:maid", "Maid", 2.0D);
        PresenceTargetSnapshot villager = PresenceTargetSnapshot.entity("", "minecraft:villager", "Villager", 2.0D);

        assertFalse(maid.sameInteractionTarget(villager));
        assertTrue(maid.sameInteractionTarget(PresenceTargetSnapshot.entity("", "mod:maid", "Maid", 8.0D)),
                "distance changes do not turn the same unidentified target into a new interaction");
    }
}
