package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprValue;

/**
 * Geometric and temporal distribution pattern applied when spawning instances of a {@link SkillStageSpec}.
 */
public record SpawnPatternSpec(
        Mode mode,
        int count,
        double spreadAngleDeg,
        double radius,
        double spacing,
        int staggerIntervalTicks,
        long seed,
        ExprValue countExpr,
        double nearbyRadius
) {
    public enum Mode {
        SINGLE,
        FAN,
        RING,
        LINE_OFFSET,
        STAGGERED_SALVO,
        RANDOM_IN_RADIUS
    }

    public static final int MAX_COUNT = 32;
    public static final SpawnPatternSpec SINGLE = new SpawnPatternSpec(Mode.SINGLE, 1, 0.0, 0.0, 1.0, 0, 0L);

    public static final double DEFAULT_NEARBY_RADIUS = 8.0;
    public static final double MAX_NEARBY_RADIUS = 16.0;

    /** Source-compatible constructor used by fixed-count packs and engine integrations. */
    public SpawnPatternSpec(Mode mode, int count, double spreadAngleDeg, double radius, double spacing,
                            int staggerIntervalTicks, long seed) {
        this(mode, count, spreadAngleDeg, radius, spacing, staggerIntervalTicks, seed,
                ExprValue.constant(count), DEFAULT_NEARBY_RADIUS);
    }

    public SpawnPatternSpec {
        if (!Double.isFinite(nearbyRadius) || nearbyRadius <= 0.0 || nearbyRadius > MAX_NEARBY_RADIUS) {
            throw new IllegalArgumentException("spawn_pattern.nearby_radius must be > 0 and <= " + MAX_NEARBY_RADIUS);
        }
        if (countExpr == null) countExpr = ExprValue.constant(count);
        mode = mode == null ? Mode.SINGLE : mode;
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("Invalid spawn_pattern.count: " + count);
        }
        if (!Double.isFinite(spreadAngleDeg) || spreadAngleDeg < 0.0 || spreadAngleDeg > 360.0) {
            throw new IllegalArgumentException("Invalid spawn_pattern.spread_angle_deg: " + spreadAngleDeg);
        }
        if (!Double.isFinite(radius) || radius < 0.0 || radius > 32.0) {
            throw new IllegalArgumentException("Invalid spawn_pattern.radius: " + radius);
        }
        if (!Double.isFinite(spacing) || spacing < 0.0 || spacing > 16.0) {
            throw new IllegalArgumentException("Invalid spawn_pattern.spacing: " + spacing);
        }
        if (staggerIntervalTicks < 0 || staggerIntervalTicks > 200) {
            throw new IllegalArgumentException("Invalid spawn_pattern.stagger_interval_ticks: " + staggerIntervalTicks);
        }
        if (mode == Mode.SINGLE) {
            count = 1;
            countExpr = ExprValue.ONE;
        } else if (countExpr.isConstant() && countExpr.constantValue() != count) {
            throw new IllegalArgumentException("Static spawn_pattern.count must match its numeric expression");
        }
    }

    /** Resolve once per activation. Invalid or low results preserve the minimum of one slot. */
    public SpawnPatternSpec resolved(double evaluatedCount) {
        if (countExpr.isConstant()) return this;
        int n = Double.isFinite(evaluatedCount) ? (int) Math.clamp(Math.round(evaluatedCount), 1L, MAX_COUNT) : 1;
        return new SpawnPatternSpec(mode, n, spreadAngleDeg, radius, spacing, staggerIntervalTicks, seed);
    }

    /** For an unresolved dynamic pattern this is the minimum requested by cast preflight. */
    public int effectiveCount() {
        return mode == Mode.SINGLE ? 1 : count;
    }
}
