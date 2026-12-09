package dev.runrender.engine.rules;

/** Continuous sphere collision against an axis-aligned solid. */
public final class SweptSphere {
    private SweptSphere() {}

    public static double firstHit(double x, double y, double z, double dx, double dy, double dz, double radius,
                                  double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (Math.max(x, x + dx) <= minX - radius || Math.min(x, x + dx) >= maxX + radius
                || Math.max(y, y + dy) <= minY - radius || Math.min(y, y + dy) >= maxY + radius
                || Math.max(z, z + dz) <= minZ - radius || Math.min(z, z + dz) >= maxZ + radius) {
            return Double.POSITIVE_INFINITY;
        }
        // A tangent trajectory can slide along a surface. The tolerance scales with the radius.
        double limit = radius * radius * (1.0 - 1.0e-9);
        if (distanceSq(x, y, z, minX, minY, minZ, maxX, maxY, maxZ) < limit) return 0.0;
        if (slope(x, y, z, dx, dy, dz, minX, minY, minZ, maxX, maxY, maxZ) >= 0.0) {
            return Double.POSITIVE_INFINITY;
        }

        // Squared distance to the box is convex along the segment. Locate its minimum first.
        double lo = 0.0, hi = 1.0;
        if (slope(x + dx, y + dy, z + dz, dx, dy, dz, minX, minY, minZ, maxX, maxY, maxZ) <= 0.0) {
            lo = 1.0;
        } else {
            for (int n = 0; n < 22; n++) {
                double t = (lo + hi) * 0.5;
                if (slope(x + t * dx, y + t * dy, z + t * dz, dx, dy, dz,
                        minX, minY, minZ, maxX, maxY, maxZ) < 0.0) lo = t;
                else hi = t;
            }
        }
        hi = (lo + hi) * 0.5;
        if (distanceSq(x + hi * dx, y + hi * dy, z + hi * dz, minX, minY, minZ, maxX, maxY, maxZ) >= limit) {
            return Double.POSITIVE_INFINITY;
        }
        lo = 0.0;
        for (int n = 0; n < 22; n++) {
            double t = (lo + hi) * 0.5;
            if (distanceSq(x + t * dx, y + t * dy, z + t * dz, minX, minY, minZ, maxX, maxY, maxZ) < limit) hi = t;
            else lo = t;
        }
        return lo;
    }

    private static double distanceSq(double x, double y, double z,
                                     double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double a = x - Math.clamp(x, minX, maxX);
        double b = y - Math.clamp(y, minY, maxY);
        double c = z - Math.clamp(z, minZ, maxZ);
        return a * a + b * b + c * c;
    }

    private static double slope(double x, double y, double z, double dx, double dy, double dz,
                                double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return dx * (x - Math.clamp(x, minX, maxX)) + dy * (y - Math.clamp(y, minY, maxY))
                + dz * (z - Math.clamp(z, minZ, maxZ));
    }
}
