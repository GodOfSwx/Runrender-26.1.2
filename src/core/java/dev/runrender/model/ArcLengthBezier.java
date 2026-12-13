package dev.runrender.model;

import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Opt-in distance-based sampling of a continuous piecewise cubic Bézier. */
public final class ArcLengthBezier implements PathSpec {
    public static final int MAX_SEGMENTS = 64;
    private static final int MAX_INTERVALS = 2048;
    private static final int MAX_DEPTH = 24;
    private static final double RELATIVE_TOLERANCE = 1e-7;
    private static final Comparator<Interval> WORST_FIRST = Comparator
            .comparingDouble(Interval::error).reversed().thenComparingDouble(Interval::from);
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
        var leaves = new PriorityQueue<>(WORST_FIRST);
        double scale = 0.0;
        Vec3 end = null;
        for (int i = 0; i < count; i++) {
            var s = segments.get(i);
            if (end != null && distance(end, s.p0()) > JOIN_EPSILON) {
                throw new VdfException("MODEL_PATH", "segments[" + i + "].p0",
                        "ARC_LENGTH segments must join end to start");
            }
            var interval = interval(s.p0(), s.p1(), s.p2(), s.p3(), i, i + 1.0, 0);
            if (!Double.isFinite(interval.length)) {
                throw new VdfException("MODEL_PATH", "segments[" + i + "]", "ARC_LENGTH path length must be finite");
            }
            // Stationary segments contribute no time and do not occupy the refinement budget.
            if (interval.length > 0.0) {
                leaves.add(interval);
                scale = Math.max(scale, interval.length);
            }
            end = s.p3();
        }
        // Spend the shared interval budget on the largest remaining error anywhere on the path.
        double tolerance = scale * RELATIVE_TOLERANCE;
        while (leaves.size() < MAX_INTERVALS && !leaves.isEmpty() && leaves.element().error > tolerance) {
            subdivide(leaves.remove(), leaves);
        }
        var ordered = leaves.toArray(Interval[]::new);
        Arrays.sort(ordered, Comparator.comparingDouble(Interval::from));
        Builder builder = new Builder();
        for (var interval : ordered) builder.append(interval.length, interval.from, interval.to);
        endDistance = Arrays.copyOf(builder.endDistance, builder.size);
        from = Arrays.copyOf(builder.from, builder.size);
        to = Arrays.copyOf(builder.to, builder.size);
    }

    @Override public CoordSpace space() { return curve.space(); }

    @Override
    public void sampleInto(double progress, double[] outPos, double[] outBasis) {
        double target = targetDistance(progress);
        if (Double.isNaN(target)) {
            curve.sampleInto(progress, outPos, outBasis);
            return;
        }
        int interval = intervalAtDistance(target);
        int segment = segmentAtInterval(interval);
        double t = localParameterAt(interval, target);
        PathSpec.Bezier.sampleSegmentInto(curve.segments().get(segment), t, outPos, outBasis);
    }

    // NaN delegates endpoints, stationary paths and invalid progress to the base curve.
    double targetDistance(double progress) {
        return progress > 0.0 && progress < 1.0 && endDistance.length != 0
                ? progress * endDistance[endDistance.length - 1] : Double.NaN;
    }

    int intervalAtDistance(double target) {
        int found = Arrays.binarySearch(endDistance, target);
        // Exact ties belong to the interval ending at the target, not the next interval.
        return found < 0 ? -found - 1 : found;
    }

    int segmentAtInterval(int interval) {
        return (int) from[interval];
    }

    double localParameterAt(int interval, double target) {
        double start = interval == 0 ? 0.0 : endDistance[interval - 1];
        double ratio = (target - start) / (endDistance[interval] - start);
        return (from[interval] - segmentAtInterval(interval)) + (to[interval] - from[interval]) * ratio;
    }

    // Forward lookup in the same bounded table. A gap (stationary piece) adds no distance.
    double distanceFractionAt(int segment, double t) {
        double parameter = segment + t;
        int found = Arrays.binarySearch(to, parameter);
        int i = found < 0 ? -found - 1 : found;
        if (i == to.length) return 1.0;
        double start = i == 0 ? 0.0 : endDistance[i - 1];
        double ratio = Math.max(0.0, (parameter - from[i]) / (to[i] - from[i]));
        return (start + ratio * (endDistance[i] - start)) / endDistance[endDistance.length - 1];
    }

    private record Interval(Vec3 a, Vec3 b, Vec3 c, Vec3 d, double from, double to,
                            int depth, double length, double error) {}

    private static Interval interval(Vec3 a, Vec3 b, Vec3 c, Vec3 d, double from, double to, int depth) {
        double chord = distance(a, d);
        double polygon = distance(a, b) + distance(b, c) + distance(c, d);
        // Chord and control polygon respectively under- and over-estimate distance.
        double length = chord + (polygon - chord) * 0.5;
        // Chord-vs-polygon alone misses collinear motion with nonuniform speed.
        double error = depth == MAX_DEPTH || polygon == 0.0 ? 0.0
                : Math.max(distance(b, a.mix(d, 1.0 / 3)), distance(c, a.mix(d, 2.0 / 3)));
        return new Interval(a, b, c, d, from, to, depth, length, error);
    }

    private static void subdivide(Interval i, PriorityQueue<Interval> out) {
        Vec3 ab = i.a.mix(i.b, 0.5), bc = i.b.mix(i.c, 0.5), cd = i.c.mix(i.d, 0.5);
        Vec3 abc = ab.mix(bc, 0.5), bcd = bc.mix(cd, 0.5), middle = abc.mix(bcd, 0.5);
        double tm = (i.from + i.to) * 0.5;
        out.add(interval(i.a, ab, abc, middle, i.from, tm, i.depth + 1));
        out.add(interval(middle, bcd, cd, i.d, tm, i.to, i.depth + 1));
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
