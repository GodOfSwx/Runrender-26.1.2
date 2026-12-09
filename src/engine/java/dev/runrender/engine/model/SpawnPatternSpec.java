package dev.runrender.engine.model;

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
        long seed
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

    public SpawnPatternSpec {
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
        }
    }

    public int effectiveCount() {
        return mode == Mode.SINGLE ? 1 : count;
    }
}
