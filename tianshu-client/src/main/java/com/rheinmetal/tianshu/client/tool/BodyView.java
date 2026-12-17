package com.rheinmetal.tianshu.client.tool;

import com.rheinmetal.tianshu.api.entity.EntityActor;
import com.rheinmetal.tianshu.api.entity.EntityCapability;
import com.rheinmetal.tianshu.api.entity.MoveMode;

import java.util.List;

/** Shared spawn and list result. The owner identifies the module, while player access is checked per request. */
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

    public static BodyView of(EntityActor body) {
        var position = body.position();
        return new BodyView(
                body.id(),
                body.ownerModule(),
                body.operator(),
                position.dimension(),
                position.x(),
                position.y(),
                position.z(),
                body.capabilities().stream().map(EntityCapability::name).sorted().toList(),
                body.nativeMovementModes().stream().filter(mode -> mode != MoveMode.ANY)
                        .map(MoveMode::name).sorted().toList());
    }
}
