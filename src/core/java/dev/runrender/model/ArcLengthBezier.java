package dev.runrender.model;

import java.util.Arrays;

/** Opt-in distance-based sampling of a continuous piecewise cubic Bézier. */
public final class ArcLengthBezier implements PathSpec {
    public static final int MAX_SEGMENTS = 64;
    private static final int MAX_INTERVALS = 2048;
    private static final double JOIN_EPSILON = 1e-7;
    private final PathSpec.Bezier curve;
    private final double[] endDistance;
    private final double[] from;
    private final double[] to;

    public ArcLengthBezier(PathSpec.Bezier curve) {
        this.curve = curve;
        var segments = curve.segments();
        int count = segments.size();
        if (count > MAX_SEGMENTS) {
            throw new VdfException("MODEL_PATH", "segments", "ARC_LENGTH supports at most " + MAX_SEGMENTS + " segments");
        }
        // A uniform depth ceiling per segment gives a strict path-wide table bound.
        int depth = 31 - Integer.numberOfLeadingZeros(MAX_INTERVALS / count);
        Builder builder = new Builder();
        Vec3 end = null;
        for (int i = 0; i < count; i++) {
            var s = segments.get(i);
            if (end != null && distance(end, s.p0()) > JOIN_EPSILON) {
                throw new VdfException("MODEL_PATH", "segments[" + i + "].p0",
                        "ARC_LENGTH segments must join end to start");
            }
            double perimeter = distance(s.p0(), s.p1()) + distance(s.p1(), s.p2()) + distance(s.p2(), s.p3());
            if (!Double.isFinite(perimeter)) {
                throw new VdfException("MODEL_PATH", "segments[" + i + "]", "ARC_LENGTH path length must be finite");
            }
            subdivide(s.p0(), s.p1(), s.p2(), s.p3(), i, i + 1.0, depth,
                    Math.max(1e-8, perimeter * 0.0002), builder);
            end = s.p3();
        }
        endDistance = Arrays.copyOf(builder.endDistance, builder.size);
        from = Arrays.copyOf(builder.from, builder.size);
        to = Arrays.copyOf(builder.to, builder.size);
    }

    @Override public CoordSpace space() { return curve.space(); }

    @Override
    public void sampleInto(double progress, double[] outPos, double[] outBasis) {
        if (endDistance.length == 0 || Double.isNaN(progress) || progress <= 0.0 || progress >= 1.0) {
            curve.sampleInto(progress, outPos, outBasis);
            return;
        }
        double target = progress * endDistance[endDistance.length - 1];
        int interval = findInterval(target);
        int segment = (int) from[interval];
        double t = (from[interval] - segment) + parameterDelta(interval, target);
        PathSpec.Bezier.sampleSegmentInto(curve.segments().get(segment), t, outPos, outBasis);
    }

    /** Raw segment + local t for independently sampling the transported frame. */
    double rawParameterAt(double progress) {
        double unit = Math.clamp(progress, 0.0, 1.0);
        if (endDistance.length == 0 || unit <= 0.0 || unit >= 1.0) return unit * curve.segments().size();
        double target = unit * endDistance[endDistance.length - 1];
        int interval = findInterval(target);
        return from[interval] + parameterDelta(interval, target);
    }

    private int findInterval(double target) {
        int found = Arrays.binarySearch(endDistance, target);
        return found < 0 ? -found - 1 : found;
    }

    private double parameterDelta(int interval, double target) {
        double start = interval == 0 ? 0.0 : endDistance[interval - 1];
        double ratio = (target - start) / (endDistance[interval] - start);
        return (to[interval] - from[interval]) * ratio;
    }

    private static void subdivide(Vec3 a, Vec3 b, Vec3 c, Vec3 d, double t0, double t1,
                                  int remaining, double tolerance, Builder out) {
        double chord = distance(a, d);
        if (remaining == 0 || (distance(b, a.mix(d, 1.0 / 3)) <= tolerance
                && distance(c, a.mix(d, 2.0 / 3)) <= tolerance)) {
            // Control-point deviation also catches collinear curves with nonlinear speed.
            out.append(chord, t0, t1);
            return;
        }
        Vec3 ab = a.mix(b, 0.5), bc = b.mix(c, 0.5), cd = c.mix(d, 0.5);
        Vec3 abc = ab.mix(bc, 0.5), bcd = bc.mix(cd, 0.5), middle = abc.mix(bcd, 0.5);
        double tm = (t0 + t1) * 0.5;
        subdivide(a, ab, abc, middle, t0, tm, remaining - 1, tolerance, out);
        subdivide(middle, bcd, cd, d, tm, t1, remaining - 1, tolerance, out);
    }

    private static double distance(Vec3 a, Vec3 b) {
        return Math.hypot(Math.hypot(a.x() - b.x(), a.y() - b.y()), a.z() - b.z());
    }

    private static final class Builder {
        private double[] endDistance = new double[32];
        private double[] from = new double[32];
        private double[] to = new double[32];
        private int size;
        private double length;

        private void append(double chord, double t0, double t1) {
            double next = length + chord;
            if (!Double.isFinite(next)) throw new VdfException("MODEL_PATH", "segments", "ARC_LENGTH path length must be finite");
            if (next <= length) return;
            if (size == endDistance.length) {
                int capacity = size * 2;
                endDistance = Arrays.copyOf(endDistance, capacity);
                from = Arrays.copyOf(from, capacity);
                to = Arrays.copyOf(to, capacity);
            }
            endDistance[size] = next;
            from[size] = t0;
            to[size] = t1;
            length = next;
            size++;
        }
    }
}
