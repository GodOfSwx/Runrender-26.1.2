package dev.runrender.model;

import java.util.Arrays;

import static dev.runrender.model.EmitterSpec.MeshForwardAxis.POS_Z;

/**
 * Bézier with a precomputed rotation-minimizing frame. Positions and timing still come from
 * the selected Bézier sampler. No previous-frame state is required for renders or scrubbing.
 */
public final class TransportedBezier implements PathSpec {
    private static final int MAX_STEPS_PER_SEGMENT = 64;
    private static final int MAX_STEPS = 1024;
    private static final int MAX_EXTRA_STEPS_PER_SEGMENT = 96;
    private static final int MAX_DEPTH = 36;
    private static final double CONE_COS = 0.984807753012208; // 10 degrees
    private static final double JOIN_EPSILON = 1e-7;
    private final PathSpec.Bezier curve;
    private final ArcLengthBezier distance;
    private final SegmentFrames[] segments;

    public TransportedBezier(PathSpec.Bezier curve, boolean arcLength) {
        this.curve = curve;
        int count = curve.segments().size();
        if (count > ArcLengthBezier.MAX_SEGMENTS) {
            throw new VdfException("MODEL_PATH", "segments",
                    "TRANSPORT supports at most " + ArcLengthBezier.MAX_SEGMENTS + " segments");
        }
        for (int i = 1; i < count; i++) {
            Vec3 a = curve.segments().get(i - 1).p3();
            Vec3 b = curve.segments().get(i).p0();
            if (Math.hypot(Math.hypot(a.x() - b.x(), a.y() - b.y()), a.z() - b.z()) > JOIN_EPSILON) {
                throw new VdfException("MODEL_PATH", "segments[" + i + "].p0", "TRANSPORT segments must join end to start");
            }
        }
        distance = arcLength ? new ArcLengthBezier(curve) : null;
        int baseSteps = Math.min(MAX_STEPS_PER_SEGMENT, MAX_STEPS / count);
        int baseDepth = 31 - Integer.numberOfLeadingZeros(baseSteps);
        segments = new SegmentFrames[count];
        compileFrames(baseDepth);
    }

    @Override public CoordSpace space() { return curve.space(); }

    private void compileFrames(int baseDepth) {
        for (int i = 0; i < segments.length; i++) {
            var segment = curve.segments().get(i);
            KnotBuilder knots = new KnotBuilder(baseDepth);
            knots.subdivide(edge(segment.p0(), segment.p1()), edge(segment.p1(), segment.p2()),
                    edge(segment.p2(), segment.p3()), 0, 0.0, 1.0);
            double[] times = Arrays.copyOf(knots.times, knots.size);
            segments[i] = new SegmentFrames(times, new double[times.length * 9]);
        }

        double[] frame = new double[9];
        double[] tangent = new double[3];
        Orientation.setIdentity(frame, 0);
        // Seed with the first usable tangent, even when the curve starts with stationary knots.
        seedFrame(frame, tangent);
        for (int i = 0; i < segments.length; i++) {
            var segment = curve.segments().get(i);
            var table = segments[i];
            for (int j = 0; j < table.times.length; j++) {
                PathSpec.Bezier.tangentInto(segment, table.times[j], tangent);
                if (usable(tangent)) Orientation.alignBasisShortestArc(frame, 0, POS_Z, tangent[0], tangent[1], tangent[2]);
                System.arraycopy(frame, 0, table.frames, j * 9, 9);
            }
        }
    }

    private void seedFrame(double[] frame, double[] tangent) {
        for (int i = 0; i < segments.length; i++) {
            var segment = curve.segments().get(i);
            for (double t : segments[i].times) {
                PathSpec.Bezier.tangentInto(segment, t, tangent);
                if (usable(tangent)) {
                    Orientation.fromForward(tangent[0], tangent[1], tangent[2], frame, 0);
                    return;
                }
            }
        }
    }

    // Quadratic derivative control points, scaled uniformly to avoid overflowing edge differences.
    private static Vec3 edge(Vec3 a, Vec3 b) {
        return new Vec3(b.x() * 0.25 - a.x() * 0.25, b.y() * 0.25 - a.y() * 0.25,
                b.z() * 0.25 - a.z() * 0.25);
    }

    private static Vec3 midpoint(Vec3 a, Vec3 b) {
        return new Vec3(a.x() * 0.5 + b.x() * 0.5, a.y() * 0.5 + b.y() * 0.5, a.z() * 0.5 + b.z() * 0.5);
    }

    private static boolean sameDirection(Vec3 a, double am, Vec3 b, double bm) {
        if (am == 0.0 || bm == 0.0) return true;
        double ax = a.x() / am, ay = a.y() / am, az = a.z() / am;
        double bx = b.x() / bm, by = b.y() / bm, bz = b.z() / bm;
        return ax * bx + ay * by + az * bz >= CONE_COS * Math.sqrt(
                (ax * ax + ay * ay + az * az) * (bx * bx + by * by + bz * bz));
    }

    private static double maxComponent(Vec3 v) {
        return Math.max(Math.abs(v.x()), Math.max(Math.abs(v.y()), Math.abs(v.z())));
    }

    private record SegmentFrames(double[] times, double[] frames) {}

    private static final class KnotBuilder {
        private final int baseDepth;
        private final double[] times;
        private int budget = MAX_EXTRA_STEPS_PER_SEGMENT;
        private int size = 1; // first knot at t = 0

        private KnotBuilder(int baseDepth) {
            this.baseDepth = baseDepth;
            times = new double[(1 << baseDepth) + budget + 1];
        }

        private void subdivide(Vec3 a, Vec3 b, Vec3 c, int depth, double from, double to) {
            if (depth >= baseDepth) {
                if (budget == 0 || depth == MAX_DEPTH || inCone(a, b, c)) {
                    times[size++] = to;
                    return;
                }
                budget--;
            }
            Vec3 ab = midpoint(a, b), bc = midpoint(b, c), center = midpoint(ab, bc);
            double mid = (from + to) * 0.5;
            subdivide(a, ab, center, depth + 1, from, mid);
            subdivide(center, bc, c, depth + 1, mid, to);
        }

        private static boolean inCone(Vec3 a, Vec3 b, Vec3 c) {
            // The derivative is a nonnegative blend of these vectors. Testing all pairs
            // also handles coincident endpoints and detects turns missed by midpoint sampling.
            double am = maxComponent(a), bm = maxComponent(b), cm = maxComponent(c);
            return sameDirection(a, am, b, bm) && sameDirection(a, am, c, cm) && sameDirection(b, bm, c, cm);
        }
    }

    private static boolean usable(double[] tangent) {
        return Double.isFinite(Math.hypot(Math.hypot(tangent[0], tangent[1]), tangent[2]))
                && (Math.abs(tangent[0]) > 1e-10 || Math.abs(tangent[1]) > 1e-10 || Math.abs(tangent[2]) > 1e-10);
    }

    @Override
    public void sampleInto(double progress, double[] outPos, double[] outBasis) {
        if (Double.isNaN(progress)) {
            curve.sampleInto(progress, outPos, outBasis);
            return;
        }
        double target = distance == null ? Double.NaN : distance.targetDistance(progress);
        int segment;
        double t;
        if (Double.isNaN(target)) {
            double raw = Math.clamp(progress, 0.0, 1.0) * segments.length;
            segment = Math.min(segments.length - 1, (int) raw);
            t = raw - segment;
        } else {
            // Keep the segment index separate from t: summing them can round up
            // to the outgoing segment even when the arc-length interval is incoming.
            int interval = distance.intervalAtDistance(target);
            segment = distance.segmentAtInterval(interval);
            t = distance.localParameterAt(interval, target);
        }
        var cubic = curve.segments().get(segment);
        PathSpec.Bezier.positionInto(cubic, t, outPos);
        var table = segments[segment];
        int found = Arrays.binarySearch(table.times, t);
        int knot = found < 0 ? -found - 2 : found;
        PathSpec.Bezier.tangentInto(cubic, t, outBasis);
        boolean valid = usable(outBasis);
        double tx = outBasis[0], ty = outBasis[1], tz = outBasis[2];
        System.arraycopy(table.frames, knot * 9, outBasis, 0, 9);
        // Follow the exact tangent at sub-knot times; only the twist reference is tabulated.
        if (valid) Orientation.alignBasisShortestArc(outBasis, 0, POS_Z, tx, ty, tz);
    }
}
