package dev.runrender.engine.rules;

/** Pure rules for acquiring a target and keeping a lock between casts. */
public final class TargetingRules {
    public static final double MIN_LOCK_COS = Math.cos(Math.toRadians(32.0));
    public static final int LOS_GRACE_TICKS = 15;

    private TargetingRules() {}

    public static double selectRange(double skillRange) {
        return Math.clamp(skillRange, 16.0, 40.0);
    }

    public static double keepRange(double skillRange) {
        return selectRange(skillRange) * 1.25;
    }

    /** Lower is closer to the reticle. Equal scores can be resolved by distance and entity ID. */
    public static double scoreCandidate(double dx, double dy, double dz,
                                        double lookX, double lookY, double lookZ, double range) {
        double distSq = dx * dx + dy * dy + dz * dz;
        if (!(distSq > 1e-12) || distSq > range * range) return -1.0;
        double lookSq = lookX * lookX + lookY * lookY + lookZ * lookZ;
        if (!(lookSq > 1e-12)) return -1.0;
        double cosine = (dx * lookX + dy * lookY + dz * lookZ) / Math.sqrt(distSq * lookSq);
        return cosine >= MIN_LOCK_COS ? 1.0 - Math.min(1.0, cosine) : -1.0;
    }

    public static boolean shouldDropLock(double distSq, double keepRange, int lostLosTicks) {
        return distSq > keepRange * keepRange || lostLosTicks > LOS_GRACE_TICKS;
    }

    public static boolean computeAimDirection(double dx, double dy, double dz, double[] out) {
        double length = Math.hypot(Math.hypot(dx, dy), dz);
        if (!(length > 1e-6) || !Double.isFinite(length)) return false;
        out[0] = dx / length;
        out[1] = dy / length;
        out[2] = dz / length;
        return true;
    }
}
