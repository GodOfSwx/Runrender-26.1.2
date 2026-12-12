package dev.runrender.model;

import static dev.runrender.model.EmitterSpec.MeshForwardAxis.POS_Z;

/**
 * Bézier with a precomputed rotation-minimizing frame. Positions and timing still come from
 * the selected Bézier sampler. No previous-frame state is required for renders or scrubbing.
 */
public final class TransportedBezier implements PathSpec {
    private static final int MAX_STEPS_PER_SEGMENT = 64;
    private static final int MAX_STEPS = 1024;
    private static final double JOIN_EPSILON = 1e-7;
    private final PathSpec.Bezier curve;
    private final ArcLengthBezier distance;
    private final int steps;
    private final int samples;
    private final double[] frames;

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
        steps = Math.min(MAX_STEPS_PER_SEGMENT, MAX_STEPS / count);
        samples = steps + 1;
        frames = new double[count * samples * 9];
        compileFrames();
    }

    @Override public CoordSpace space() { return curve.space(); }

    private void compileFrames() {
        double[] frame = new double[9];
        double[] tangent = new double[3];
        Orientation.setIdentity(frame, 0);
        // Seed with the first usable tangent, even when the curve starts with stationary knots.
        seedFrame(frame, tangent);
        for (int i = 0; i < curve.segments().size(); i++) {
            var segment = curve.segments().get(i);
            for (int j = 0; j < samples; j++) {
                PathSpec.Bezier.tangentInto(segment, j / (double) steps, tangent);
                if (usable(tangent)) Orientation.alignBasisShortestArc(frame, 0, POS_Z, tangent[0], tangent[1], tangent[2]);
                System.arraycopy(frame, 0, frames, (i * samples + j) * 9, 9);
            }
        }
    }

    private void seedFrame(double[] frame, double[] tangent) {
        for (var segment : curve.segments()) {
            for (int j = 0; j < samples; j++) {
                PathSpec.Bezier.tangentInto(segment, j / (double) steps, tangent);
                if (usable(tangent)) {
                    Orientation.fromForward(tangent[0], tangent[1], tangent[2], frame, 0);
                    return;
                }
            }
        }
    }

    private static boolean usable(double[] tangent) {
        return Double.isFinite(Math.hypot(Math.hypot(tangent[0], tangent[1]), tangent[2]))
                && (Math.abs(tangent[0]) > 1e-10 || Math.abs(tangent[1]) > 1e-10 || Math.abs(tangent[2]) > 1e-10);
    }

    @Override
    public void sampleInto(double progress, double[] outPos, double[] outBasis) {
        if (distance == null) curve.sampleInto(progress, outPos, outBasis);
        else distance.sampleInto(progress, outPos, outBasis);
        if (Double.isNaN(progress)) return;
        int count = curve.segments().size();
        double raw = distance == null ? Math.clamp(progress, 0.0, 1.0) * count : distance.rawParameterAt(progress);
        int segment = Math.min(count - 1, (int) raw);
        double t = raw - segment;
        int knot = Math.min(steps, (int) (t * steps));
        PathSpec.Bezier.tangentInto(curve.segments().get(segment), t, outBasis);
        boolean valid = usable(outBasis);
        double tx = outBasis[0], ty = outBasis[1], tz = outBasis[2];
        System.arraycopy(frames, (segment * samples + knot) * 9, outBasis, 0, 9);
        // Follow the exact tangent at sub-knot times; only the twist reference is tabulated.
        if (valid) Orientation.alignBasisShortestArc(outBasis, 0, POS_Z, tx, ty, tz);
    }
}
