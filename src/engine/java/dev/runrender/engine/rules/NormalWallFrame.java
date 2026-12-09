package dev.runrender.engine.rules;

/**
 * Orientation and footprint geometry for a perpendicular barrier/wall whose aimed forward vector
 * is its normal rather than its lengthwise span. Pure allocation-free math.
 */
public record NormalWallFrame(
        double centerX,
        double baseY,
        double centerZ,
        double normalX,
        double normalZ,
        double alongX,
        double alongZ,
        double wallWidth,
        double wallHeight
) {
    public NormalWallFrame {
        if (!Double.isFinite(centerX) || !Double.isFinite(baseY) || !Double.isFinite(centerZ)) {
            throw new IllegalArgumentException("Wall center must be finite");
        }
        if (!Double.isFinite(normalX) || !Double.isFinite(normalZ)
                || !Double.isFinite(alongX) || !Double.isFinite(alongZ)) {
            throw new IllegalArgumentException("Wall basis must be finite");
        }
        if (!Double.isFinite(wallWidth) || wallWidth <= 0.0) {
            throw new IllegalArgumentException("wallWidth must be positive: " + wallWidth);
        }
        if (!Double.isFinite(wallHeight) || wallHeight <= 0.0) {
            throw new IllegalArgumentException("wallHeight must be positive: " + wallHeight);
        }
    }

    public static double normalizeNormalX(double dirX, double dirZ) {
        double len = Math.hypot(dirX, dirZ);
        return len > 1e-6 ? dirX / len : 0.0;
    }

    public static double normalizeNormalZ(double dirX, double dirZ) {
        double len = Math.hypot(dirX, dirZ);
        return len > 1e-6 ? dirZ / len : 1.0;
    }

    public static double tangentX(double normalX, double normalZ) {
        return -normalZ;
    }

    public static double tangentZ(double normalX, double normalZ) {
        return normalX;
    }

    /** Constructs a wall placed {@code distanceBlocks} downrange along horizontal aim. */
    public static NormalWallFrame fromAim(
            double originX,
            double baseY,
            double originZ,
            double dirX,
            double dirZ,
            double distanceBlocks,
            double wallWidth,
            double wallHeight) {
        double nx = normalizeNormalX(dirX, dirZ);
        double nz = normalizeNormalZ(dirX, dirZ);
        double ax = tangentX(nx, nz);
        double az = tangentZ(nx, nz);
        double dist = Double.isFinite(distanceBlocks) ? Math.max(0.0, distanceBlocks) : 0.0;
        return new NormalWallFrame(
                originX + nx * dist,
                baseY,
                originZ + nz * dist,
                nx, nz, ax, az,
                wallWidth, wallHeight);
    }

    /** Signed offset in blocks along the wall's lateral axis for segment {@code index} of {@code count}. */
    public static double sheetLateralOffset(int index, int count, double wallWidth) {
        if (count <= 1) {
            return 0.0;
        }
        double t = Math.clamp(index / (double) (count - 1), 0.0, 1.0);
        return (t - 0.5) * wallWidth;
    }

    /** Zero-allocation point-in-wall containment test using wall-local normal and lateral projections. */
    public static boolean containsPoint(
            double px,
            double py,
            double pz,
            double centerX,
            double baseY,
            double centerZ,
            double normalX,
            double normalZ,
            double wallWidth,
            double wallHeight,
            double halfThickness) {
        if (wallHeight <= 0.0 || wallWidth <= 0.0 || halfThickness < 0.0) {
            return false;
        }
        double dy = py - baseY;
        if (dy < -0.25 || dy > wallHeight) {
            return false;
        }
        double dx = px - centerX;
        double dz = pz - centerZ;
        double alongX = -normalZ;
        double alongZ = normalX;
        double normalDist = Math.abs(dx * normalX + dz * normalZ);
        if (normalDist > halfThickness) {
            return false;
        }
        double alongDist = Math.abs(dx * alongX + dz * alongZ);
        return alongDist <= wallWidth * 0.5;
    }

    public boolean contains(double px, double py, double pz, double halfThickness) {
        return containsPoint(px, py, pz, centerX, baseY, centerZ, normalX, normalZ, wallWidth, wallHeight, halfThickness);
    }

    /** Signed distance of point (px, pz) along wall normal from center. */
    public double signedNormalOffset(double px, double pz) {
        return (px - centerX) * normalX + (pz - centerZ) * normalZ;
    }

    /**
     * Zero-allocation 3D oriented-box segment intersection test for blocking projectiles cleanly
     * without high-speed tunneling. {@code margin} expands halfThickness, halfWidth, and vertical ceiling.
     */
    public boolean intersectsSegment(
            double x0,
            double y0,
            double z0,
            double x1,
            double y1,
            double z1,
            double halfThickness,
            double margin) {
        double pad = Math.max(0.0, margin);
        double n0 = (x0 - centerX) * normalX + (z0 - centerZ) * normalZ;
        double n1 = (x1 - centerX) * normalX + (z1 - centerZ) * normalZ;
        double a0 = (x0 - centerX) * alongX + (z0 - centerZ) * alongZ;
        double a1 = (x1 - centerX) * alongX + (z1 - centerZ) * alongZ;
        double yLocal0 = y0 - baseY;
        double yLocal1 = y1 - baseY;

        double tnMin = 0.0;
        double tnMax = 1.0;
        // Normal slab
        double dn = n1 - n0;
        if (Math.abs(dn) < 1e-9) {
            if (n0 < -(halfThickness + pad) || n0 > halfThickness + pad) return false;
        } else {
            double inv = 1.0 / dn;
            double t0 = (-(halfThickness + pad) - n0) * inv;
            double t1 = ((halfThickness + pad) - n0) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tnMin = Math.max(tnMin, t0);
            tnMax = Math.min(tnMax, t1);
            if (tnMin > tnMax) return false;
        }
        // Y slab
        double dy = yLocal1 - yLocal0;
        if (Math.abs(dy) < 1e-9) {
            if (yLocal0 < -pad || yLocal0 > wallHeight + pad) return false;
        } else {
            double inv = 1.0 / dy;
            double t0 = (-pad - yLocal0) * inv;
            double t1 = ((wallHeight + pad) - yLocal0) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tnMin = Math.max(tnMin, t0);
            tnMax = Math.min(tnMax, t1);
            if (tnMin > tnMax) return false;
        }
        // Lateral slab
        double da = a1 - a0;
        double halfW = wallWidth * 0.5 + pad;
        if (Math.abs(da) < 1e-9) {
            if (a0 < -halfW || a0 > halfW) return false;
        } else {
            double inv = 1.0 / da;
            double t0 = (-halfW - a0) * inv;
            double t1 = (halfW - a0) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tnMin = Math.max(tnMin, t0);
            tnMax = Math.min(tnMax, t1);
            if (tnMin > tnMax) return false;
        }
        return true;
    }
}
