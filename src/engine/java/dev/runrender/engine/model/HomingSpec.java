package dev.runrender.engine.model;

/**
 * Optional steering behavior allowing a moving projectile or terrain-following instance to turn toward
 * an eligible mob matching {@link TargetConditionSpec}.
 */
public record HomingSpec(
        boolean enabled,
        double seekRadius,
        double turnRateDegPerTick,
        double maxConeDeg,
        TargetConditionSpec selector,
        boolean preferLockedTarget
) {
    public static final HomingSpec NONE =
            new HomingSpec(false, 0.0, 0.0, 180.0, TargetConditionSpec.DEFAULT, true);

    public HomingSpec {
        if (!Double.isFinite(seekRadius) || seekRadius < 0.0 || seekRadius > 48.0) {
            throw new IllegalArgumentException("Invalid homing.seek_radius: " + seekRadius);
        }
        if (!Double.isFinite(turnRateDegPerTick) || turnRateDegPerTick < 0.0 || turnRateDegPerTick > 180.0) {
            throw new IllegalArgumentException("Invalid homing.turn_rate_deg_per_tick: " + turnRateDegPerTick);
        }
        if (!Double.isFinite(maxConeDeg) || maxConeDeg <= 0.0 || maxConeDeg > 180.0) {
            throw new IllegalArgumentException("Invalid homing.max_cone_deg: " + maxConeDeg);
        }
        if (enabled && (seekRadius <= 0.0 || turnRateDegPerTick <= 0.0)) {
            throw new IllegalArgumentException("Enabled homing requires positive seek_radius and turn_rate_deg_per_tick");
        }
        selector = selector == null ? TargetConditionSpec.DEFAULT : selector;
    }

    public boolean active() {
        return enabled && seekRadius > 0.0 && turnRateDegPerTick > 0.0;
    }
}
