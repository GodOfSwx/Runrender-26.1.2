package dev.runrender.runtime.client;

import dev.runrender.presentation.TrailBuffer;

/** Opt-in geometry thinning for the old end of an untextured additive particle trail. */
final class ParticleTrailLod {
    private ParticleTrailLod() {}

    // Both ribbon and particle trails share one per-playback latch. Zoom and an unknown
    // projection fall back to full detail; camera motion within the band does not change LOD.
    static boolean distant(boolean previous, double originDistanceSq, double m11) {
        return Math.abs(m11) > 0 && Math.abs(m11) <= 2 && Double.isFinite(originDistanceSq)
                && originDistanceSq >= (previous ? 24 * 24 : 28 * 28);
    }

    static boolean eligible(TrailBuffer b, int s, double cx, double cy, double cz,
                            double fx, double fy, double fz) {
        // Textured strips use vertex ordinal to derive V. Removing samples would shift their UVs.
        int n = b.stripLength(s);
        if (n < 9 || !b.stripAdditive(s) || b.stripTexture(s) != null) return false;
        double axisSq = fx * fx + fy * fy + fz * fz;
        if (!(axisSq > .99 && axisSq < 1.01)) return false;
        int end = b.stripStart(s) + n;
        for (int p = b.stripStart(s); p < end; p++) {
            double x = b.x(p) - cx, y = b.y(p) - cy, z = b.z(p) - cz;
            double depth = x * fx + y * fy + z * fz;
            // Check the whole strip, not its emitter. Keep close, behind-eye and wide strips intact.
            if (!(depth > 20 && Double.isFinite(depth) && b.width(p) > 0 && b.width(p) <= .10
                    && b.width(p) * 400 <= depth)) return false;
        }
        return true;
    }

    static boolean skip(TrailBuffer b, int s, int k, double cx, double cy, double cz) {
        // Oldest two rows and newest third stay full-detail, including the interpolated head.
        if (k < 2 || k >= b.stripLength(s) * 2 / 3) return false;
        int p = b.stripStart(s) + k;
        // TrailBuffer has no per-point sequence. Strict local minima of the fixed world positions
        // never select adjacent points, nor flip the surviving sequence when the tail slides.
        long rank = rank(b, p);
        if (rank >= rank(b, p - 1) || rank >= rank(b, p + 1)) return false;

        double ax = b.x(p - 1), ay = b.y(p - 1), az = b.z(p - 1);
        double dx = b.x(p + 1) - ax, dy = b.y(p + 1) - ay, dz = b.z(p + 1) - az;
        double chordSq = dx * dx + dy * dy + dz * dz;
        if (!(chordSq > 1e-8 && chordSq <= .25)) return false;
        double x = b.x(p), y = b.y(p), z = b.z(p);
        double u = ((x - ax) * dx + (y - ay) * dy + (z - az) * dz) / chordSq;
        if (!(u >= .25 && u <= .75)) return false;
        double ex = (x - ax) - u * dx, ey = (y - ay) - u * dy, ez = (z - az) - u * dz;
        // Two limits: < 1/256 block chord error, and < 2.5% of chord length for tight turns.
        if (ex * ex + ey * ey + ez * ez > Math.min(1.0 / 65536, .000625 * chordSq)) return false;
        // Near end-on rays can rotate the camera-facing cross section despite tiny chord error.
        double rx = x - cx, ry = y - cy, rz = z - cz;
        double dot = rx * dx + ry * dy + rz * dz;
        if (dot * dot > .84 * chordSq * (rx * rx + ry * ry + rz * rz)) return false;
        // Do not change either side of an adjacent corner, reversal or coincident sample.
        if (!smooth(ax - b.x(p - 2), ay - b.y(p - 2), az - b.z(p - 2), dx, dy, dz, chordSq)
                || !smooth(b.x(p + 2) - b.x(p + 1), b.y(p + 2) - b.y(p + 1),
                        b.z(p + 2) - b.z(p + 1), dx, dy, dz, chordSq)) return false;
        return b.a(p - 1) > .01f && b.a(p) > .01f && b.a(p + 1) > .01f
                && fits(b.width(p - 1), b.width(p), b.width(p + 1), u, .001)
                && fits(b.a(p - 1), b.a(p), b.a(p + 1), u, .008)
                && fits(b.r(p - 1), b.r(p), b.r(p + 1), u, .008)
                && fits(b.g(p - 1), b.g(p), b.g(p + 1), u, .008)
                && fits(b.b(p - 1), b.b(p), b.b(p + 1), u, .008);
    }

    private static boolean smooth(double x, double y, double z, double dx, double dy, double dz, double chordSq) {
        double dot = x * dx + y * dy + z * dz;
        return dot > 0 && dot * dot >= .96 * chordSq * (x * x + y * y + z * z);
    }

    private static boolean fits(float a, float b, float c, double u, double tolerance) {
        return Math.abs(b - (a + u * (c - a))) <= tolerance;
    }

    private static long rank(TrailBuffer b, int p) {
        long mix = Double.doubleToLongBits(b.x(p)) ^ Long.rotateLeft(Double.doubleToLongBits(b.y(p)), 21)
                ^ Long.rotateLeft(Double.doubleToLongBits(b.z(p)), 42);
        mix = (mix ^ (mix >>> 30)) * 0xbf58476d1ce4e5b9L;
        return (mix ^ (mix >>> 27)) * 0x94d049bb133111ebL;
    }
}
