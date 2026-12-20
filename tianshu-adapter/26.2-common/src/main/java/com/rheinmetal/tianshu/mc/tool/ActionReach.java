package com.rheinmetal.tianshu.mc.tool;

import com.rheinmetal.tianshu.api.entity.EntityReachResult;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Shared live-world checks used by action preflight and execution. */
public final class ActionReach {

    public static final double BLOCK_ACTION_REACH = 6.0D;
    public static final double BLOCK_PLACE_REACH = 4.5D;

    public record Check(EntityReachResult.Code code, String detail, Double distance, double maximumDistance) {
        public boolean passed() {
            return code == EntityReachResult.Code.PREFLIGHT_PASSED;
        }
    }

    private ActionReach() {
    }

    public static Check block(ServerLevel level, Vec3 origin, BlockPos target, double maximumDistance) {
        if (!level.isInWorldBounds(target)) {
            return new Check(EntityReachResult.Code.OUTSIDE_WORLD, "the block is outside the world", null,
                    maximumDistance);
        }
        if (!level.isLoaded(target)) {
            return new Check(EntityReachResult.Code.TARGET_UNLOADED, "the block is in an unloaded chunk", null,
                    maximumDistance);
        }
        double distance = Math.sqrt(origin.distanceToSqr(Vec3.atCenterOf(target)));
        if (origin.distanceToSqr(Vec3.atCenterOf(target)) > maximumDistance * maximumDistance) {
            return new Check(EntityReachResult.Code.OUT_OF_REACH, "the block is out of reach", distance,
                    maximumDistance);
        }
        return new Check(EntityReachResult.Code.PREFLIGHT_PASSED, "the block is in range", distance,
                maximumDistance);
    }

    public static Check entity(ServerLevel level, Vec3 origin, Entity target, double maximumDistance) {
        if (target == null || target.isRemoved() || target.level() != level) {
            return new Check(EntityReachResult.Code.TARGET_MISSING, "the target entity is not present", null,
                    maximumDistance);
        }
        double distance = Math.sqrt(origin.distanceToSqr(target.position()));
        if (origin.distanceToSqr(target.position()) > maximumDistance * maximumDistance) {
            return new Check(EntityReachResult.Code.OUT_OF_REACH, "the target is out of reach", distance,
                    maximumDistance);
        }
        return new Check(EntityReachResult.Code.PREFLIGHT_PASSED, "the target is in range", distance,
                maximumDistance);
    }

    public static EntityReachResult result(ServerLevel level, Check check) {
        return new EntityReachResult(check.code(), check.detail(), level.dimension().identifier().toString(),
                check.distance(), check.maximumDistance(), System.currentTimeMillis());
    }
}
