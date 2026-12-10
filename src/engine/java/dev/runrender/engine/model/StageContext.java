package dev.runrender.engine.model;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable per-cast/per-stage execution context propagated across {@link StageTransitions}
 * and runtime stage interactions. Keeps depth bounds, trigger-target inheritance, and
 * amplified runtime multipliers zero-allocation on steady-state server ticks.
 */
public record StageContext(
        UUID castId,
        double chargeRatio,
        int spawnDepth,
        long originTick,
        UUID triggerTargetId,
        boolean excludeTriggerTarget,
        double damageMultiplier,
        double speedMultiplier,
        double radiusMultiplier,
        boolean cloneDescendant
) {
    public static final int DEFAULT_MAX_SPAWN_DEPTH = 16;
    public static final double MIN_MULTIPLIER = 0.1;
    public static final double MAX_MULTIPLIER = 8.0;

    public StageContext {
        Objects.requireNonNull(castId, "castId");
        chargeRatio = Double.isFinite(chargeRatio) ? Math.clamp(chargeRatio, 0.0, 1.0) : 0.0;
        if (spawnDepth < 0) {
            throw new IllegalArgumentException("spawnDepth must be >= 0: " + spawnDepth);
        }
        damageMultiplier = clampMultiplier(damageMultiplier);
        speedMultiplier = clampMultiplier(speedMultiplier);
        radiusMultiplier = clampMultiplier(radiusMultiplier);
    }

    public StageContext(UUID castId, double chargeRatio, int spawnDepth, long originTick, UUID triggerTargetId,
                        boolean excludeTriggerTarget, double damageMultiplier, double speedMultiplier, double radiusMultiplier) {
        this(castId, chargeRatio, spawnDepth, originTick, triggerTargetId, excludeTriggerTarget, damageMultiplier,
                speedMultiplier, radiusMultiplier, false);
    }

    /** Keep provenance and current amplifiers. All descendants of this branch remain terminal for cloning. */
    public StageContext forClone() {
        return new StageContext(castId, chargeRatio, spawnDepth + 1, originTick, triggerTargetId,
                excludeTriggerTarget, damageMultiplier, speedMultiplier, radiusMultiplier, true);
    }

    public StageContext(
            UUID castId,
            double chargeRatio,
            int spawnDepth,
            long originTick,
            UUID triggerTargetId,
            boolean excludeTriggerTarget
    ) {
        this(castId, chargeRatio, spawnDepth, originTick, triggerTargetId, excludeTriggerTarget, 1.0, 1.0, 1.0);
    }

    public static StageContext root(UUID castId, double chargeRatio, long originTick) {
        return new StageContext(castId, chargeRatio, 0, originTick, null, false, 1.0, 1.0, 1.0);
    }

    public StageContext advance(UUID nextTriggerTargetId, boolean excludeTrigger) {
        return new StageContext(
                castId, chargeRatio, spawnDepth + 1, originTick, nextTriggerTargetId, excludeTrigger,
                damageMultiplier, speedMultiplier, radiusMultiplier, cloneDescendant);
    }

    public StageContext withMultiplied(double dMult, double sMult, double rMult) {
        return new StageContext(
                castId, chargeRatio, spawnDepth, originTick, triggerTargetId, excludeTriggerTarget,
                clampMultiplier(damageMultiplier * safeMult(dMult)),
                clampMultiplier(speedMultiplier * safeMult(sMult)),
                clampMultiplier(radiusMultiplier * safeMult(rMult)), cloneDescendant);
    }

    public boolean exceedsMaxDepth(int maxDepth) {
        return spawnDepth > Math.max(0, maxDepth);
    }

    public boolean shouldExclude(UUID entityUuid) {
        return excludeTriggerTarget && triggerTargetId != null && triggerTargetId.equals(entityUuid);
    }

    private static double safeMult(double v) {
        return Double.isFinite(v) && v > 0.0 ? v : 1.0;
    }

    private static double clampMultiplier(double v) {
        if (!Double.isFinite(v)) return 1.0;
        return Math.clamp(v, MIN_MULTIPLIER, MAX_MULTIPLIER);
    }
}
