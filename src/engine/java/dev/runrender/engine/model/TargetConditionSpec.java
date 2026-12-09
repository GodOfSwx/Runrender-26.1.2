package dev.runrender.engine.model;

import java.util.Objects;

/**
 * Reusable mob-selection conditions shared across homing steering, radial pulses,
 * chain-lightning hops, sweeps, and area zones.
 */
public record TargetConditionSpec(
        boolean requireLos,
        String requireStatusId,
        String prioritizeStatusId,
        double healthRatioBelow,
        Priority priority
) {
    public enum Priority {
        NEAREST,
        LOWEST_HP,
        HIGHEST_HP,
        MOST_STATUS_STACKS,
        LOCKED_TARGET
    }

    public static final TargetConditionSpec DEFAULT =
            new TargetConditionSpec(true, "", "", 1.0, Priority.NEAREST);

    public static final TargetConditionSpec AREA_NO_LOS =
            new TargetConditionSpec(false, "", "", 1.0, Priority.NEAREST);

    public TargetConditionSpec {
        requireStatusId = requireStatusId == null ? "" : requireStatusId.trim();
        prioritizeStatusId = prioritizeStatusId == null ? "" : prioritizeStatusId.trim();
        if (!Double.isFinite(healthRatioBelow) || healthRatioBelow <= 0.0 || healthRatioBelow > 1.0) {
            throw new IllegalArgumentException("Invalid selector.health_ratio_below: " + healthRatioBelow);
        }
        priority = Objects.requireNonNullElse(priority, Priority.NEAREST);
    }
}
