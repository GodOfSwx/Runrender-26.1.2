package dev.runrender.engine.model;

import java.util.Objects;

/**
 * Pure algebraic movement and anchor strategy for one {@link SkillStageSpec}.
 */
public sealed interface SkillMotionSpec permits
        SkillMotionSpec.Straight,
        SkillMotionSpec.GravityBallistic,
        SkillMotionSpec.ArcBezier,
        SkillMotionSpec.TerrainFollow,
        SkillMotionSpec.Stationary,
        SkillMotionSpec.CasterAttached,
        SkillMotionSpec.WallFrame,
        SkillMotionSpec.LinkedTether,
        SkillMotionSpec.Orbit {

    double summaryRange();

    double launchForwardOffset();

    default double flightDurationSeconds(int fallbackDurationTicks) {
        return Math.max(0, fallbackDurationTicks) / 20.0;
    }

    record Straight(
            double speedPerTick,
            double maxRange,
            double hitRadius,
            double launchForwardOffset,
            boolean pierceEntities,
            boolean rehitOnReentry,
            int maxBounces,
            HomingSpec homing
    ) implements SkillMotionSpec {
        public static final int MAX_BOUNCES = 16;

        public Straight {
            requirePositive(speedPerTick, "motion.speed_per_tick");
            requirePositive(maxRange, "motion.max_range");
            requireBounded(hitRadius, 0.0, 8.0, "motion.hit_radius");
            requireBounded(launchForwardOffset, 0.0, 8.0, "motion.launch_forward_offset");
            if (maxBounces < 0 || maxBounces > MAX_BOUNCES) {
                throw new IllegalArgumentException("Invalid motion.max_bounces: " + maxBounces);
            }
            homing = Objects.requireNonNullElse(homing, HomingSpec.NONE);
        }

        @Override
        public double summaryRange() { return maxRange; }

        @Override
        public double flightDurationSeconds(int fallbackDurationTicks) {
            return (maxRange / speedPerTick) / 20.0;
        }
    }

    record GravityBallistic(
            double speedPerTick,
            double gravityPerTick,
            double maxRange,
            double hitRadius,
            double launchForwardOffset,
            int maxBounces,
            GroundAlignmentSpec ground,
            HomingSpec homing
    ) implements SkillMotionSpec {
        public GravityBallistic {
            requirePositive(speedPerTick, "motion.speed_per_tick");
            requirePositive(gravityPerTick, "motion.gravity_per_tick");
            if (gravityPerTick > 2.0) {
                throw new IllegalArgumentException("Invalid motion.gravity_per_tick: " + gravityPerTick);
            }
            requirePositive(maxRange, "motion.max_range");
            requireBounded(hitRadius, 0.0, 8.0, "motion.hit_radius");
            requireBounded(launchForwardOffset, 0.0, 8.0, "motion.launch_forward_offset");
            if (maxBounces < 0 || maxBounces > Straight.MAX_BOUNCES) {
                throw new IllegalArgumentException("Invalid motion.max_bounces: " + maxBounces);
            }
            ground = Objects.requireNonNullElse(ground, GroundAlignmentSpec.NONE);
            homing = Objects.requireNonNullElse(homing, HomingSpec.NONE);
        }

        @Override
        public double summaryRange() { return maxRange; }

        @Override
        public double flightDurationSeconds(int fallbackDurationTicks) {
            return Math.max(fallbackDurationTicks, (int) Math.ceil((maxRange / speedPerTick) * 1.5)) / 20.0;
        }
    }

    record ArcBezier(
            double speedPerTick,
            double arcHeight,
            double maxRange,
            double hitRadius,
            double launchForwardOffset,
            GroundAlignmentSpec ground
    ) implements SkillMotionSpec {
        public ArcBezier {
            requirePositive(speedPerTick, "motion.speed_per_tick");
            requireBounded(arcHeight, 0.0, 32.0, "motion.arc_height");
            requirePositive(maxRange, "motion.max_range");
            requireBounded(hitRadius, 0.0, 8.0, "motion.hit_radius");
            requireBounded(launchForwardOffset, 0.0, 8.0, "motion.launch_forward_offset");
            ground = Objects.requireNonNullElse(ground, GroundAlignmentSpec.NONE);
        }

        @Override
        public double summaryRange() { return maxRange; }

        @Override
        public double flightDurationSeconds(int fallbackDurationTicks) {
            return (Math.hypot(maxRange, arcHeight * 2.0) / speedPerTick) / 20.0;
        }
    }

    record TerrainFollow(
            double speedPerTick,
            double maxRange,
            double hitRadius,
            double launchForwardOffset,
            GroundAlignmentSpec ground,
            HomingSpec homing
    ) implements SkillMotionSpec {
        public TerrainFollow {
            requirePositive(speedPerTick, "motion.speed_per_tick");
            requirePositive(maxRange, "motion.max_range");
            requireBounded(hitRadius, 0.05, 8.0, "motion.hit_radius");
            requireBounded(launchForwardOffset, 0.0, 8.0, "motion.launch_forward_offset");
            ground = Objects.requireNonNullElse(ground, GroundAlignmentSpec.terrainFollow(1.0, 0.25, 6.0));
            homing = Objects.requireNonNullElse(homing, HomingSpec.NONE);
        }

        @Override
        public double summaryRange() { return maxRange; }

        @Override
        public double flightDurationSeconds(int fallbackDurationTicks) {
            double travelSec = (maxRange / speedPerTick) / 20.0;
            return Math.max(travelSec, fallbackDurationTicks / 20.0);
        }
    }

    record Stationary(
            double castRange,
            GroundAlignmentSpec ground
    ) implements SkillMotionSpec {
        public Stationary {
            requireBounded(castRange, 0.0, 64.0, "motion.cast_range");
            ground = Objects.requireNonNullElse(ground, GroundAlignmentSpec.surfaceSnap(GroundAlignmentSpec.DEFAULT_SNAP_DOWN_RANGE, 0.0));
        }

        @Override
        public double summaryRange() { return castRange; }

        @Override
        public double launchForwardOffset() { return 0.0; }
    }

    record CasterAttached(
            double range,
            double hitRadius,
            double launchForwardOffset,
            boolean horizontalOnly
    ) implements SkillMotionSpec {
        public CasterAttached {
            requirePositive(range, "motion.range");
            requireBounded(hitRadius, 0.0, 8.0, "motion.hit_radius");
            requireBounded(launchForwardOffset, 0.0, 8.0, "motion.launch_forward_offset");
        }

        @Override
        public double summaryRange() { return range; }
    }

    record WallFrame(
            double castDistance,
            double wallWidth,
            double wallHeight,
            double halfThickness,
            GroundAlignmentSpec ground
    ) implements SkillMotionSpec {
        public WallFrame {
            requireBounded(castDistance, 0.0, 24.0, "motion.cast_distance");
            if (!Double.isFinite(wallWidth) || wallWidth <= 0.25 || wallWidth > 24.0) {
                throw new IllegalArgumentException("Invalid motion.wall_width: " + wallWidth);
            }
            if (!Double.isFinite(wallHeight) || wallHeight <= 0.25 || wallHeight > 12.0) {
                throw new IllegalArgumentException("Invalid motion.wall_height: " + wallHeight);
            }
            if (!Double.isFinite(halfThickness) || halfThickness < 0.1 || halfThickness > 4.0) {
                throw new IllegalArgumentException("Invalid motion.half_thickness: " + halfThickness);
            }
            ground = Objects.requireNonNullElse(ground, GroundAlignmentSpec.surfaceSnap(GroundAlignmentSpec.DEFAULT_SNAP_DOWN_RANGE, 0.0));
        }

        @Override
        public double summaryRange() { return castDistance; }

        @Override
        public double launchForwardOffset() { return 0.0; }
    }

    record LinkedTether(
            double castRange,
            double hitRadius,
            double breakRange
    ) implements SkillMotionSpec {
        public LinkedTether {
            requirePositive(castRange, "motion.cast_range");
            if (castRange > 48.0) throw new IllegalArgumentException("Invalid motion.cast_range: " + castRange);
            if (!Double.isFinite(hitRadius) || hitRadius <= 0.0 || hitRadius > 4.0) {
                throw new IllegalArgumentException("Invalid motion.hit_radius: " + hitRadius);
            }
            if (!Double.isFinite(breakRange) || breakRange < castRange || breakRange > 64.0) {
                throw new IllegalArgumentException("Invalid motion.break_range: " + breakRange);
            }
        }

        @Override
        public double summaryRange() { return castRange; }

        @Override
        public double launchForwardOffset() { return 0.5; }
    }

    record Orbit(
            AnchorMode anchor,
            double startRadius,
            double endRadius,
            double angularSpeedDegPerSec,
            double initialAngleDeg,
            double heightOffset,
            double hitRadius,
            OnAnchorLost onAnchorLost
    ) implements SkillMotionSpec {
        public enum AnchorMode {
            CASTER,
            LOCKED_TARGET,
            FIXED_POINT
        }

        public enum OnAnchorLost {
            EXPIRE,
            HOLD_LAST_POSITION
        }

        public Orbit {
            anchor = Objects.requireNonNullElse(anchor, AnchorMode.CASTER);
            requireBounded(startRadius, 0.1, 32.0, "motion.start_radius");
            requireBounded(endRadius, 0.1, 32.0, "motion.end_radius");
            if (!Double.isFinite(angularSpeedDegPerSec) || angularSpeedDegPerSec < -1440.0 || angularSpeedDegPerSec > 1440.0) {
                throw new IllegalArgumentException("Invalid motion.angular_speed_deg_per_sec: " + angularSpeedDegPerSec);
            }
            requireBounded(initialAngleDeg, -3600.0, 3600.0, "motion.initial_angle_deg");
            requireBounded(heightOffset, -8.0, 16.0, "motion.height_offset");
            requireBounded(hitRadius, 0.05, 8.0, "motion.hit_radius");
            onAnchorLost = Objects.requireNonNullElse(onAnchorLost, OnAnchorLost.EXPIRE);
        }

        @Override
        public double summaryRange() { return Math.max(startRadius, endRadius); }

        @Override
        public double launchForwardOffset() { return startRadius; }

        @Override
        public double flightDurationSeconds(int fallbackDurationTicks) {
            return (fallbackDurationTicks > 0 ? fallbackDurationTicks : 40) / 20.0;
        }
    }

    private static void requirePositive(double value, String field) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(field + " must be finite positive: " + value);
        }
    }

    private static void requireBounded(double value, double min, double max, String field) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException("Invalid " + field + ": " + value);
        }
    }
}
