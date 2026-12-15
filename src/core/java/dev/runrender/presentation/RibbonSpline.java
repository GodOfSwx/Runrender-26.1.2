package dev.runrender.presentation;

/** Bounded, reusable, post-interpolation geometry for one enhanced ribbon strip. Never mutates snapshots. */
public final class RibbonSpline {
    public static final int MAX_OUTPUT_POINTS = 256;
    private static final double MIN_SEGMENT_SQ = 1e-12;
    private final RibbonBuffer scratch = new RibbonBuffer(1, MAX_OUTPUT_POINTS);

    /** Use the configured source limit, not the live length, so expiration never changes density. */
    public static int subdivisionsFor(int sourceLimit, int requested) {
        return Math.min(Math.clamp(requested, 1, 4),
                Math.max(1, (MAX_OUTPUT_POINTS - 1) / Math.max(1, sourceLimit - 1)));
    }

    /** The result is reused on the next call. A validated enhanced ribbon never exceeds the source limit. */
    public RibbonBuffer smooth(RibbonBuffer source, int strip) {
        scratch.clear();
        int n = source.stripLength(strip);
        if (n < 2 || n > MAX_OUTPUT_POINTS) return scratch;
        int start = source.stripStart(strip);
        int end = start + n - 1;
        int steps = subdivisionsFor(n, source.subdivisions(strip));
        int out = scratch.beginStrip(source.elementSlot(strip), source.phaseVisit(strip), source.stripSeq(strip),
                false, null, RibbonBuffer.FACING_SURFACE, source.tubeSides(strip), 0);
        float softness = source.edgeSoftness(strip);
        copyPoint(source, start, out, softness, source.dist(end));
        int cachedFor = -1;
        double cachedLeft = 0, cachedMid = 0;
        for (int a = start; a < end; a++) {
            int b = a + 1;
            int p = Math.max(start, a - 1);
            int q = Math.min(end, b + 1);
            double x = source.x(b) - source.x(a);
            double y = source.y(b) - source.y(a);
            double z = source.z(b) - source.z(a);
            double spanSq = x * x + y * y + z * z;
            if (steps > 1 && n > 2 && spanSq >= MIN_SEGMENT_SQ) {
                // At strip ends use a one-sided tangent. Duplicates and tight turns use the chord.
                double ax = a == start ? x : source.x(a) - source.x(p);
                double ay = a == start ? y : source.y(a) - source.y(p);
                double az = a == start ? z : source.z(a) - source.z(p);
                double bx = b == end ? x : source.x(q) - source.x(b);
                double by = b == end ? y : source.y(q) - source.y(b);
                double bz = b == end ? z : source.z(q) - source.z(b);
                double prevSq = ax * ax + ay * ay + az * az;
                double nextSq = bx * bx + by * by + bz * bz;
                boolean curved = prevSq >= MIN_SEGMENT_SQ && nextSq >= MIN_SEGMENT_SQ
                        && ax * x + ay * y + az * z > 0 && bx * x + by * y + bz * z > 0;
                double t0x = 0, t0y = 0, t0z = 0, t1x = 0, t1y = 0, t1z = 0;
                if (curved) {
                    // Adjacent segments share two centripetal knot increments (sqrt of chord length).
                    // A skipped or linear segment leaves cachedFor behind, invalidating both.
                    double left, mid;
                    if (a == cachedFor) {
                        left = cachedLeft;
                        mid = cachedMid;
                    } else {
                        mid = Math.sqrt(Math.sqrt(spanSq));
                        left = a == start ? mid : Math.sqrt(Math.sqrt(prevSq));
                    }
                    double right = b == end ? mid : Math.sqrt(Math.sqrt(nextSq));
                    cachedFor = b;
                    cachedLeft = mid;
                    cachedMid = right;
                    t0x = tangent0(ax, x, left, mid);
                    t0y = tangent0(ay, y, left, mid);
                    t0z = tangent0(az, z, left, mid);
                    t1x = tangent1(x, bx, mid, right);
                    t1y = tangent1(y, by, mid, right);
                    t1z = tangent1(z, bz, mid, right);
                }
                for (int j = 1; j < steps; j++) {
                    double t = (double) j / steps;
                    double dx = curved ? offset(x, t0x, t1x, t) : t * x;
                    double dy = curved ? offset(y, t0y, t1y, t) : t * y;
                    double dz = curved ? offset(z, t0z, t1z, t) : t * z;
                    double u = (dx * x + dy * y + dz * z) / spanSq;
                    // Bound local overshoot without pretending a spline can fix self-crossing inputs.
                    double ex = dx - t * x, ey = dy - t * y, ez = dz - t * z;
                    if (u <= 0 || u >= 1 || ex * ex + ey * ey + ez * ez > 0.0625 * spanSq) {
                        dx = t * x;
                        dy = t * y;
                        dz = t * z;
                    }
                    append(source, a, b, (float) t, out, source.x(a) + dx, source.y(a) + dy, source.z(a) + dz,
                            softness, source.dist(end));
                }
            }
            copyPoint(source, b, out, softness, source.dist(end));
        }
        return scratch;
    }

    private static double tangent0(double prev, double chord, double a, double b) {
        return b * (prev / a - (prev + chord) / (a + b)) + chord;
    }

    private static double tangent1(double chord, double next, double b, double c) {
        return chord + b * (next / c - (chord + next) / (b + c));
    }

    private static double offset(double chord, double tangent0, double tangent1, double t) {
        double u = 1 - t;
        return t * t * (3 - 2 * t) * chord + t * u * (u * tangent0 - t * tangent1);
    }

    private void copyPoint(RibbonBuffer s, int i, int out, float softness, float headDist) {
        append(s, i, i, 0, out, s.x(i), s.y(i), s.z(i), softness, headDist);
    }

    private void append(RibbonBuffer s, int a, int b, float t, int out,
                        double x, double y, double z, float softness, float headDist) {
        float dist = mix(s.dist(a), s.dist(b), t);
        float age = mix(s.ageFraction(a), s.ageFraction(b), t);
        float width = mix(s.width(a), s.width(b), t);
        float alpha = mix(s.a(a), s.a(b), t);
        if (softness > 0) {
            // Tail uses per-sample age, not rank in the strip. Losing an old point does not retaper its neighbor.
            float tail = smoothStep((1 - age) / (0.12f + 0.65f * softness));
            float tip = smoothStep((headDist - dist) / (0.08f + 0.30f * softness));
            float taper = Math.min(tip, tail);
            width *= 0.12f + 0.88f * taper;
            alpha *= taper;
        }
        float nx = mix(s.nx(a), s.nx(b), t);
        float ny = mix(s.ny(a), s.ny(b), t);
        float nz = mix(s.nz(a), s.nz(b), t);
        float lengthSq = nx * nx + ny * ny + nz * nz;
        if (lengthSq > 1e-10f) {
            float inv = (float) (1.0 / Math.sqrt(lengthSq));
            nx *= inv;
            ny *= inv;
            nz *= inv;
        } else {
            nx = 0;
            ny = 1;
            nz = 0;
        }
        scratch.appendPoint(out, x, y, z, width, mix(s.r(a), s.r(b), t), mix(s.g(a), s.g(b), t),
                mix(s.b(a), s.b(b), t), alpha, nx, ny, nz, dist);
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float smoothStep(float value) {
        float x = Math.clamp(value, 0.0f, 1.0f);
        return x * x * (3 - 2 * x);
    }
}
