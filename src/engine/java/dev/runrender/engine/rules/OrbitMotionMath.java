package dev.runrender.engine.rules;

/**
 * Shared pure orbital kinematics math used by both server stage stepping and client 120Hz VFX interpolation.
 */
public final class OrbitMotionMath {
    private OrbitMotionMath() {}

    public static double baseYawDegFromDir(double dirX, double dirZ) {
        double h = Math.hypot(dirX, dirZ);
        if (h <= 1.0e-6) return 0.0;
        return Math.toDegrees(Math.atan2(-dirX, dirZ));
    }

    /**
     * Evaluates position and unit forward tangent into {@code out6}:
     * {@code [0]=posX, [1]=posY, [2]=posZ, [3]=tanX, [4]=tanY, [5]=tanZ}.
     */
    public static void computePose(
            double centerX,
            double centerY,
            double centerZ,
            double baseAngleDeg,
            double startRadius,
            double endRadius,
            double angularSpeedDegPerSec,
            double heightOffset,
            double elapsedSeconds,
            double durationSeconds,
            double[] out6
    ) {
        double t = durationSeconds > 1.0e-6 ? Math.clamp(elapsedSeconds / durationSeconds, 0.0, 1.0) : 0.0;
        double radius = startRadius + (endRadius - startRadius) * t;
        double angleDeg = baseAngleDeg + angularSpeedDegPerSec * Math.max(0.0, elapsedSeconds);
        double rad = Math.toRadians(angleDeg);
        double sin = Math.sin(rad);
        double cos = Math.cos(rad);

        out6[0] = centerX - sin * radius;
        out6[1] = centerY + heightOffset;
        out6[2] = centerZ + cos * radius;

        double sign = angularSpeedDegPerSec >= 0.0 ? 1.0 : -1.0;
        out6[3] = sign * (-cos);
        out6[4] = 0.0;
        out6[5] = sign * (-sin);
    }
}
