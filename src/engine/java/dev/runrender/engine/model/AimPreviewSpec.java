package dev.runrender.engine.model;

import java.util.Objects;

/** Server-selected limits used for predicting and drawing a skill's aim telegraph on the client. */
public record AimPreviewSpec(
        String skillId,
        PreviewTrajectory trajectory,
        double range,
        double areaRadius,
        double hitRadius,
        double halfAngleDeg,
        double forwardOffset,
        double snapDownRange,
        boolean allowLockOn,
        double travelPerTick,
        double gravityPerTick,
        double arcHeight,
        double hoverHeight,
        boolean stopAtHover,
        double stepUp,
        double maxDrop,
        boolean pierceEntities,
        int maxBounces,
        TargetFilter targetFilter,
        double wallWidth,
        double wallHeight,
        CastOriginSpec castOrigin
) {
    public enum PreviewTrajectory {
        STRAIGHT,
        GRAVITY,
        ARC,
        TERRAIN_FOLLOW,
        BEAM_RAY,
        CONE,
        CIRCLE,
        WALL,
        TETHER
    }

    public AimPreviewSpec {
        skillId = skillId == null ? "" : skillId;
        trajectory = Objects.requireNonNullElse(trajectory, PreviewTrajectory.STRAIGHT);
        if (maxBounces < 0 || maxBounces > SkillMotionSpec.Straight.MAX_BOUNCES) {
            throw new IllegalArgumentException("Invalid preview bounce count: " + maxBounces);
        }
        if (!Double.isFinite(wallWidth) || wallWidth < 0.0 || !Double.isFinite(wallHeight) || wallHeight < 0.0) {
            throw new IllegalArgumentException("Invalid preview wall dimensions");
        }
        if (!Double.isFinite(gravityPerTick) || gravityPerTick < 0.0
                || !Double.isFinite(arcHeight) || arcHeight < 0.0
                || !Double.isFinite(hoverHeight) || hoverHeight < 0.0
                || !Double.isFinite(stepUp) || stepUp < 0.0
                || !Double.isFinite(maxDrop) || maxDrop < 0.0) {
            throw new IllegalArgumentException("Invalid preview trajectory bounds");
        }
        targetFilter = targetFilter == null ? TargetFilter.DEFAULT : targetFilter;
        if (castOrigin == null) {
            castOrigin = CastOriginSpec.eyes(forwardOffset);
        }
    }

    public AimPreviewSpec(
            String skillId, PreviewTrajectory trajectory,
            double range, double areaRadius, double hitRadius,
            double halfAngleDeg, double forwardOffset, double snapDownRange, boolean allowLockOn,
            double travelPerTick, boolean pierceEntities, int maxBounces, TargetFilter targetFilter,
            double wallWidth, double wallHeight, CastOriginSpec castOrigin
    ) {
        this(skillId, trajectory, range, areaRadius, hitRadius, halfAngleDeg, forwardOffset, snapDownRange,
                allowLockOn, travelPerTick, 0.0, 0.0, 0.0, false, 0.25, 6.0,
                pierceEntities, maxBounces, targetFilter, wallWidth, wallHeight, castOrigin);
    }

    public AimPreviewSpec(
            String skillId, PreviewTrajectory trajectory,
            double range, double areaRadius, double hitRadius,
            double halfAngleDeg, double forwardOffset, double snapDownRange, boolean allowLockOn
    ) {
        this(skillId, trajectory, range, areaRadius, hitRadius, halfAngleDeg, forwardOffset, snapDownRange,
                allowLockOn, 0.0, false, 0, TargetFilter.DEFAULT, 0.0, 0.0, null);
    }
}
