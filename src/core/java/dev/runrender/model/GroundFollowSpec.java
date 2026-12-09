package dev.runrender.model;

/** Optional terrain-following behavior for a phase element's trajectory, slope orientation, and surface block tint. */
public record GroundFollowSpec(
        boolean enabled,
        double offsetY,
        double stepUp,
        double maxDrop,
        boolean alignNormal,
        double tintFromBlock,
        MissingBehavior whenMissing
) {
    public enum MissingBehavior { ORIGINAL, HIDE }

    public static final GroundFollowSpec NONE = new GroundFollowSpec(
            false, 0.0, 3.0, 12.0, false, 0.0, MissingBehavior.ORIGINAL);
    public static final GroundFollowSpec DEFAULT_ENABLED = new GroundFollowSpec(
            true, 0.02, 3.0, 12.0, true, 0.0, MissingBehavior.ORIGINAL);

    public GroundFollowSpec {
        if (!Double.isFinite(offsetY)
                || !Double.isFinite(stepUp) || stepUp < 0.0
                || !Double.isFinite(maxDrop) || maxDrop <= 0.0
                || !Double.isFinite(tintFromBlock) || tintFromBlock < 0.0 || tintFromBlock > 1.0
                || whenMissing == null) {
            throw new VdfException("MODEL_GROUND", "ground", "Invalid ground follow parameters");
        }
    }
}
