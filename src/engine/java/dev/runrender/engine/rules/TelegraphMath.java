package dev.runrender.engine.rules;

/** Shared range and footprint geometry for gameplay and client aim previews. */
public final class TelegraphMath {
    public static final double MUZZLE_CHECK_RADIUS_SCALE = 0.65;
    public static final double PULL_WALL_BACKOFF = 0.35;

    private TelegraphMath() {}

    public static double clampBeamLength(double wallDistance, double forwardOffset, double maxRange) {
        return Math.clamp(wallDistance - forwardOffset, 0.0, maxRange);
    }

    /** Writes segments + 1 pairs, including both endpoints. */
    public static void sampleHorizontalArc(double x, double z, double fwdX, double fwdZ,
                                           double radius, double halfAngleDeg, int segments, double[] out) {
        double yaw = Math.atan2(fwdX, fwdZ);
        double half = Math.toRadians(halfAngleDeg);
        for (int i = 0; i <= segments; i++) {
            double angle = yaw - half + 2.0 * half * i / segments;
            out[2 * i] = x + Math.sin(angle) * radius;
            out[2 * i + 1] = z + Math.cos(angle) * radius;
        }
    }

    public static void sampleHorizontalCircle(double x, double z, double radius, int segments, double[] out) {
        sampleHorizontalArc(x, z, 0, 1, radius, 180.0, segments, out);
    }
}
