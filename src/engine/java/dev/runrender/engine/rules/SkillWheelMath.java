package dev.runrender.engine.rules;

/**
 * Pure JVM geometry and press-vs-hold interaction rules for the radial skill selection wheel.
 */
public final class SkillWheelMath {
    public static final long DEFAULT_HOLD_THRESHOLD_MS = 180L;

    private SkillWheelMath() {}

    /**
     * Resolves the hovered sector index in {@code [0, count)} clockwise starting from 12 o'clock
     * ({@code dy < 0, dx == 0} -> {@code 0}), or {@code -1} inside {@code innerDeadzoneRadius}.
     */
    public static int sectorIndex(double dx, double dy, int count, double innerDeadzoneRadius) {
        if (count <= 0 || !Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(innerDeadzoneRadius)) {
            return -1;
        }
        double distSq = dx * dx + dy * dy;
        double dead = Math.max(0.0, innerDeadzoneRadius);
        if (distSq < dead * dead) {
            return -1;
        }
        if (count == 1) {
            return 0;
        }
        double step = (Math.PI * 2.0) / count;
        double angle = Math.atan2(dx, -dy);
        double shifted = angle + step * 0.5;
        if (shifted < 0.0) shifted += Math.PI * 2.0;
        return Math.floorMod((int) Math.floor(shifted / step), count);
    }

    /**
     * Returns the center angle in standard 2D screen coordinates ({@code x = cos(a), y = sin(a)}),
     * with index {@code 0} centered at {@code -PI / 2} (12 o'clock) advancing clockwise.
     */
    public static double sectorCenterAngleRad(int index, int count) {
        if (count <= 0) return -Math.PI * 0.5;
        double step = (Math.PI * 2.0) / count;
        return -Math.PI * 0.5 + index * step;
    }

    /**
     * Returns {@code true} when releasing the wheel key should immediately confirm & close
     * (hold-and-release mode: held at least {@code holdThresholdMs} OR already aimed onto a sector),
     * vs {@code false} when the release was a quick in-center tap that leaves the wheel open.
     */
    public static boolean shouldCloseOnKeyRelease(long heldMs, long holdThresholdMs, int hoveredSector) {
        return heldMs >= Math.max(1L, holdThresholdMs) || hoveredSector >= 0;
    }
}
