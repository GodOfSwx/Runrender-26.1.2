package dev.runrender.model;

/** Zero-allocation column-major 3x3 basis math and Euler rotation (YXZ pitch-yaw-roll convention). */
public final class Orientation {
    private Orientation() {}

    public static void setIdentity(double[] basis, int offset) {
        basis[offset] = 1;     basis[offset + 1] = 0; basis[offset + 2] = 0;
        basis[offset + 3] = 0; basis[offset + 4] = 1; basis[offset + 5] = 0;
        basis[offset + 6] = 0; basis[offset + 7] = 0; basis[offset + 8] = 1;
    }

    public static void fromForward(double fx, double fy, double fz, double[] basis, int offset) {
        double fLen = Math.hypot(Math.hypot(fx, fy), fz);
        if (fLen < 1e-12) {
            setIdentity(basis, offset);
            return;
        }
        fx /= fLen; fy /= fLen; fz /= fLen;
        double refX = Math.abs(fy) > 0.99 ? 1.0 : 0.0;
        double refY = Math.abs(fy) > 0.99 ? 0.0 : 1.0;
        double refZ = 0.0;
        double rx = refY * fz - refZ * fy;
        double ry = refZ * fx - refX * fz;
        double rz = refX * fy - refY * fx;
        double rLen = Math.hypot(Math.hypot(rx, ry), rz);
        rx /= rLen; ry /= rLen; rz /= rLen;
        double ux = fy * rz - fz * ry;
        double uy = fz * rx - fx * rz;
        double uz = fx * ry - fy * rx;
        basis[offset]     = rx; basis[offset + 1] = ry; basis[offset + 2] = rz;
        basis[offset + 3] = ux; basis[offset + 4] = uy; basis[offset + 5] = uz;
        basis[offset + 6] = fx; basis[offset + 7] = fy; basis[offset + 8] = fz;
    }

    public static void rotateEuler(double[] basis, int offset, double rx, double ry, double rz) {
        if (rx == 0 && ry == 0 && rz == 0) return;
        double cx = Math.cos(rx), sx = Math.sin(rx);
        double cy = Math.cos(ry), sy = Math.sin(ry);
        double cz = Math.cos(rz), sz = Math.sin(rz);
        // Column-major R = Ry * Rx * Rz applied locally: basis = basis * R
        double m00 = cy * cz + sy * sx * sz, m01 = cy * sz - sy * sx * cz, m02 = sy * cx;
        double m10 = -cx * sz,               m11 = cx * cz,                m12 = sx;
        double m20 = -sy * cz + cy * sx * sz, m21 = -sy * sz - cy * sx * cz, m22 = cy * cx;

        for (int row = 0; row < 3; row++) {
            double b0 = basis[offset + row];
            double b1 = basis[offset + 3 + row];
            double b2 = basis[offset + 6 + row];
            basis[offset + row]     = b0 * m00 + b1 * m10 + b2 * m20;
            basis[offset + 3 + row] = b0 * m01 + b1 * m11 + b2 * m21;
            basis[offset + 6 + row] = b0 * m02 + b1 * m12 + b2 * m22;
        }
    }

    /** Builds a right-handed basis whose selected local axis points along the supplied velocity. */
    public static void initVelocityBasis(
            double dx, double dy, double dz, double rollRad,
            EmitterSpec.MeshForwardAxis forwardAxis, double[] basis, int offset
    ) {
        EmitterSpec.MeshForwardAxis axis = forwardAxis == null
                ? EmitterSpec.MeshForwardAxis.POS_Z : forwardAxis;
        fromForward(dx, dy, dz, basis, offset);
        if (axis == EmitterSpec.MeshForwardAxis.POS_Y) {
            double ux = basis[offset + 3], uy = basis[offset + 4], uz = basis[offset + 5];
            basis[offset + 3] = basis[offset + 6];
            basis[offset + 4] = basis[offset + 7];
            basis[offset + 5] = basis[offset + 8];
            basis[offset + 6] = -ux; basis[offset + 7] = -uy; basis[offset + 8] = -uz;
        } else if (axis == EmitterSpec.MeshForwardAxis.POS_X) {
            double rx = basis[offset], ry = basis[offset + 1], rz = basis[offset + 2];
            basis[offset] = basis[offset + 6];
            basis[offset + 1] = basis[offset + 7];
            basis[offset + 2] = basis[offset + 8];
            basis[offset + 6] = -rx;
            basis[offset + 7] = -ry;
            basis[offset + 8] = -rz;
        }
        if (Math.abs(rollRad) > 1e-6) rotateAxisColumnRoll(basis, offset, axis, rollRad);
    }

    public static void readForwardColumn(
            double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis, double[] outDir3
    ) {
        int column = forwardColumn(forwardAxis);
        outDir3[0] = basis[offset + column];
        outDir3[1] = basis[offset + column + 1];
        outDir3[2] = basis[offset + column + 2];
    }

    /** Applies the same positive local roll convention used when the basis was initialized. */
    public static void rotateAxisColumnRoll(
            double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis, double dRoll
    ) {
        if (dRoll == 0.0) return;
        applyRoll(basis, offset, forwardAxis, Math.cos(dRoll), Math.sin(dRoll));
    }

    /** Per-simulator scratch for repeated mesh rolls. Not shared between simulation threads. */
    public static final class RollCache {
        private static final int SLOTS = 8;
        private final double[] triples = new double[3 * SLOTS];

        public void rotate(double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis, double dRoll) {
            if (dRoll == 0.0) return;
            // Hash only selects a slot. Match the exact signed angle, not emitter identity:
            // a partial step or bounce can change the roll even within one emitter.
            int hash = Double.hashCode(dRoll);
            int slot = 3 * ((hash ^ (hash >>> 31)) & (SLOTS - 1));
            if (triples[slot] != dRoll) {
                triples[slot] = dRoll;
                triples[slot + 1] = Math.cos(dRoll);
                triples[slot + 2] = Math.sin(dRoll);
            }
            applyRoll(basis, offset, forwardAxis, triples[slot + 1], triples[slot + 2]);
        }
    }

    private static void applyRoll(
            double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis, double c, double s
    ) {
        EmitterSpec.MeshForwardAxis axis = forwardAxis == null ? EmitterSpec.MeshForwardAxis.POS_Z : forwardAxis;
        int first = axis == EmitterSpec.MeshForwardAxis.POS_X ? 3
                : axis == EmitterSpec.MeshForwardAxis.POS_Y ? 6 : 0;
        int second = axis == EmitterSpec.MeshForwardAxis.POS_X ? 6
                : axis == EmitterSpec.MeshForwardAxis.POS_Y ? 0 : 3;
        for (int row = 0; row < 3; row++) {
            double a = basis[offset + first + row];
            double b = basis[offset + second + row];
            basis[offset + first + row] = a * c + b * s;
            basis[offset + second + row] = -a * s + b * c;
        }
    }

    /** Rotates the complete basis along the shortest arc from its current forward axis to a target vector. */
    public static void alignBasisShortestArc(
            double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis,
            double tx, double ty, double tz
    ) {
        double targetLength = Math.hypot(Math.hypot(tx, ty), tz);
        if (targetLength < 1e-10) return;
        tx /= targetLength; ty /= targetLength; tz /= targetLength;
        int forward = forwardColumn(forwardAxis);
        double px = basis[offset + forward], py = basis[offset + forward + 1], pz = basis[offset + forward + 2];
        double pLength = Math.hypot(Math.hypot(px, py), pz);
        if (pLength < 1e-12) return;
        px /= pLength; py /= pLength; pz /= pLength;
        double dot = Math.clamp(px * tx + py * ty + pz * tz, -1.0, 1.0);
        if (dot > 1.0 - 1e-12) return;

        double ax = py * tz - pz * ty;
        double ay = pz * tx - px * tz;
        double az = px * ty - py * tx;
        double sinSq = ax * ax + ay * ay + az * az;
        if (dot < -1.0 + 1e-8 || (dot < 0.0 && sinSq <= 1e-12)) {
            int perpendicular = firstOtherColumn(forward);
            double kx = basis[offset + perpendicular], ky = basis[offset + perpendicular + 1];
            double kz = basis[offset + perpendicular + 2];
            double kDot = kx * px + ky * py + kz * pz;
            kx -= kDot * px; ky -= kDot * py; kz -= kDot * pz;
            double kLength = Math.hypot(Math.hypot(kx, ky), kz);
            if (kLength < 1e-12) {
                int fallback = secondOtherColumn(forward);
                kx = basis[offset + fallback]; ky = basis[offset + fallback + 1]; kz = basis[offset + fallback + 2];
                kDot = kx * px + ky * py + kz * pz;
                kx -= kDot * px; ky -= kDot * py; kz -= kDot * pz;
                kLength = Math.hypot(Math.hypot(kx, ky), kz);
            }
            if (kLength < 1e-12) return;
            kx /= kLength; ky /= kLength; kz /= kLength;
            rotateAroundAxis(basis, offset, kx, ky, kz, -1.0, 0.0);

            // Near-antipodal fallback first reaches -P; finish the small residual arc to the exact target.
            double rx = pz * ty - py * tz;
            double ry = px * tz - pz * tx;
            double rz = py * tx - px * ty;
            double residualSq = rx * rx + ry * ry + rz * rz;
            double residualDot = Math.clamp(-px * tx - py * ty - pz * tz, -1.0, 1.0);
            if (residualSq > 1e-24) {
                double invSin = 1.0 / Math.sqrt(residualSq);
                rotateAroundAxis(basis, offset, rx * invSin, ry * invSin, rz * invSin,
                        residualDot, Math.sqrt(residualSq));
            }
            orthonormalizeWithForward(basis, offset, forward, tx, ty, tz);
            return;
        }
        if (sinSq <= 1e-24) return;
        double sin = Math.sqrt(sinSq), invSin = 1.0 / sin;
        rotateAroundAxis(basis, offset, ax * invSin, ay * invSin, az * invSin, dot, sin);
        orthonormalizeWithForward(basis, offset, forward, tx, ty, tz);
    }

    /**
     * Bounded fast path for velocity-oriented vortex particle meshes.
     * This affects only the visual basis. Ambiguous and out-of-range vectors retain the robust path.
     */
    public static void alignVortexMeshBasis(
            double[] basis, int offset, EmitterSpec.MeshForwardAxis forwardAxis,
            double tx, double ty, double tz, double targetSq
    ) {
        int forward = forwardColumn(forwardAxis);
        double px = basis[offset + forward], py = basis[offset + forward + 1], pz = basis[offset + forward + 2];
        double pSq = px * px + py * py + pz * pz;
        if (!fastNormRange(targetSq) || !fastNormRange(pSq)) {
            alignBasisShortestArc(basis, offset, forwardAxis, tx, ty, tz);
            return;
        }
        double tInv = 1.0 / Math.sqrt(targetSq), pInv = 1.0 / Math.sqrt(pSq);
        double nx = tx * tInv, ny = ty * tInv, nz = tz * tInv;
        px *= pInv; py *= pInv; pz *= pInv;
        double dot = px * nx + py * ny + pz * nz;
        // Stay well clear of the legacy near-parallel and near-antipodal branch thresholds.
        if (dot > 1.0 - 1e-10 || dot < -1.0 + 1e-6) {
            alignBasisShortestArc(basis, offset, forwardAxis, tx, ty, tz);
            return;
        }
        double ax = py * nz - pz * ny;
        double ay = pz * nx - px * nz;
        double az = px * ny - py * nx;
        double sin = Math.sqrt(ax * ax + ay * ay + az * az);
        double invSin = 1.0 / sin;
        rotateAroundAxis(basis, offset, ax * invSin, ay * invSin, az * invSin, dot, sin);
        orthonormalizeWithForward(basis, offset, forward, nx, ny, nz, true);
    }

    private static boolean fastNormRange(double squared) {
        return squared >= 1e-18 && squared <= 1e150;
    }

    private static void rotateAroundAxis(
            double[] basis, int offset, double ax, double ay, double az, double cos, double sin
    ) {
        double oneMinusCos = 1.0 - cos;
        for (int column = 0; column < 9; column += 3) {
            double vx = basis[offset + column], vy = basis[offset + column + 1], vz = basis[offset + column + 2];
            double crossX = ay * vz - az * vy;
            double crossY = az * vx - ax * vz;
            double crossZ = ax * vy - ay * vx;
            double along = ax * vx + ay * vy + az * vz;
            basis[offset + column] = vx * cos + crossX * sin + ax * along * oneMinusCos;
            basis[offset + column + 1] = vy * cos + crossY * sin + ay * along * oneMinusCos;
            basis[offset + column + 2] = vz * cos + crossZ * sin + az * along * oneMinusCos;
        }
    }

    private static void orthonormalizeWithForward(
            double[] basis, int offset, int forward, double fx, double fy, double fz
    ) {
        orthonormalizeWithForward(basis, offset, forward, fx, fy, fz, false);
    }

    private static void orthonormalizeWithForward(
            double[] basis, int offset, int forward, double fx, double fy, double fz, boolean fastNorm
    ) {
        basis[offset + forward] = fx; basis[offset + forward + 1] = fy; basis[offset + forward + 2] = fz;
        if (forward == 0) {
            normalizeProjected(basis, offset, 3, fx, fy, fz, fastNorm);
            cross(basis, offset, 0, 3, 6);
        } else if (forward == 3) {
            normalizeProjected(basis, offset, 0, fx, fy, fz, fastNorm);
            cross(basis, offset, 0, 3, 6);
        } else {
            normalizeProjected(basis, offset, 0, fx, fy, fz, fastNorm);
            crossForwardFirst(basis, offset, 3, fx, fy, fz, 0);
        }
    }

    private static void normalizeProjected(
            double[] basis, int offset, int column, double fx, double fy, double fz, boolean fastNorm
    ) {
        double x = basis[offset + column], y = basis[offset + column + 1], z = basis[offset + column + 2];
        double d = x * fx + y * fy + z * fz;
        x -= d * fx; y -= d * fy; z -= d * fz;
        if (fastNorm) {
            double squared = x * x + y * y + z * z;
            if (fastNormRange(squared)) {
                double inv = 1.0 / Math.sqrt(squared);
                basis[offset + column] = x * inv;
                basis[offset + column + 1] = y * inv;
                basis[offset + column + 2] = z * inv;
                return;
            }
        }
        double length = Math.hypot(Math.hypot(x, y), z);
        if (length > 1e-12) {
            basis[offset + column] = x / length;
            basis[offset + column + 1] = y / length;
            basis[offset + column + 2] = z / length;
        }
    }

    private static void cross(double[] basis, int offset, int a, int b, int out) {
        double ax = basis[offset + a], ay = basis[offset + a + 1], az = basis[offset + a + 2];
        double bx = basis[offset + b], by = basis[offset + b + 1], bz = basis[offset + b + 2];
        basis[offset + out] = ay * bz - az * by;
        basis[offset + out + 1] = az * bx - ax * bz;
        basis[offset + out + 2] = ax * by - ay * bx;
    }

    private static void crossForwardFirst(double[] basis, int offset, int out, double fx, double fy, double fz, int b) {
        double bx = basis[offset + b], by = basis[offset + b + 1], bz = basis[offset + b + 2];
        basis[offset + out] = fy * bz - fz * by;
        basis[offset + out + 1] = fz * bx - fx * bz;
        basis[offset + out + 2] = fx * by - fy * bx;
    }

    private static int forwardColumn(EmitterSpec.MeshForwardAxis axis) {
        if (axis == EmitterSpec.MeshForwardAxis.POS_X) return 0;
        if (axis == EmitterSpec.MeshForwardAxis.POS_Y) return 3;
        return 6;
    }

    private static int firstOtherColumn(int forward) {
        return forward == 0 ? 3 : 0;
    }

    private static int secondOtherColumn(int forward) {
        return forward == 6 ? 3 : 6;
    }
}
