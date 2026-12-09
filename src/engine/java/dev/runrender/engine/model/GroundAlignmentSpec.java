package dev.runrender.engine.model;

/**
 * Shared ground-cushion and terrain-following alignment rules used both by ground-skimming
 * movement ({@code TERRAIN_FOLLOW}) and soft-hover landing ({@code stop_at_hover} on {@code GRAVITY}/{@code ARC}).
 */
public record GroundAlignmentSpec(
        double hoverHeight,
        double stepUp,
        double maxDrop,
        boolean stopAtHover,
        boolean anchorToSurface,
        double snapDownRange
) {
    public static final double DEFAULT_SNAP_DOWN_RANGE = 3.5;

    public static final GroundAlignmentSpec NONE =
            new GroundAlignmentSpec(0.0, 0.25, 6.0, false, false, 0.0);

    public GroundAlignmentSpec {
        if (!Double.isFinite(hoverHeight) || hoverHeight < 0.0 || hoverHeight > 16.0) {
            throw new IllegalArgumentException("Invalid ground.hover_height: " + hoverHeight);
        }
        if (!Double.isFinite(stepUp) || stepUp < 0.0 || stepUp > 8.0) {
            throw new IllegalArgumentException("Invalid ground.step_up: " + stepUp);
        }
        if (!Double.isFinite(maxDrop) || maxDrop < 0.0 || maxDrop > 64.0) {
            throw new IllegalArgumentException("Invalid ground.max_drop: " + maxDrop);
        }
        if (!Double.isFinite(snapDownRange) || snapDownRange < 0.0 || snapDownRange > 32.0) {
            throw new IllegalArgumentException("Invalid ground.snap_down_range: " + snapDownRange);
        }
    }

    public static GroundAlignmentSpec terrainFollow(double hoverHeight, double stepUp, double maxDrop) {
        return new GroundAlignmentSpec(hoverHeight, stepUp, maxDrop, false, true, DEFAULT_SNAP_DOWN_RANGE);
    }

    public static GroundAlignmentSpec hoverLanding(double hoverHeight, double stepUp, double maxDrop) {
        return new GroundAlignmentSpec(hoverHeight, stepUp, maxDrop, true, false, DEFAULT_SNAP_DOWN_RANGE);
    }

    public static GroundAlignmentSpec surfaceSnap(double snapDownRange, double hoverHeight) {
        return new GroundAlignmentSpec(hoverHeight, 0.25, 6.0, false, true, snapDownRange);
    }
}
