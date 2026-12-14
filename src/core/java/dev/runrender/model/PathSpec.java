package dev.runrender.model;

import java.util.List;

/** Spatial trajectories supporting zero-allocation position and tangent basis sampling. */
public sealed interface PathSpec permits PathSpec.Point, PathSpec.Linear, PathSpec.Bezier, PathSpec.Helix, ArcLengthBezier, TransportedBezier {
    enum Axis { X, Y, Z }
    record BezierSegment(Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3) {}

    CoordSpace space();

    /** Write XYZ to outPos and, when outBasis is non-null, the tangent frame to outBasis. */
    void sampleInto(double progress, double[] outPos, double[] outBasis);

    /** Use the same parameterization and knot selection as a full pose, without computing its frame. */
    default void samplePositionInto(double progress, double[] outPos) {
        sampleInto(progress, outPos, null);
    }

    record Point(CoordSpace space, Vec3 offset) implements PathSpec {
        @Override public void sampleInto(double progress, double[] outPos, double[] outBasis) {
            outPos[0] = offset.x(); outPos[1] = offset.y(); outPos[2] = offset.z();
            if (outBasis != null) Orientation.setIdentity(outBasis, 0);
        }
    }

    record Linear(CoordSpace space, Vec3 from, Vec3 to) implements PathSpec {
        @Override public void sampleInto(double progress, double[] outPos, double[] outBasis) {
            double t = Math.clamp(progress, 0.0, 1.0);
            outPos[0] = from.x() + (to.x() - from.x()) * t;
            outPos[1] = from.y() + (to.y() - from.y()) * t;
            outPos[2] = from.z() + (to.z() - from.z()) * t;
            if (outBasis == null) return;
            double dx = to.x() - from.x(), dy = to.y() - from.y(), dz = to.z() - from.z();
            Orientation.fromForward(dx, dy, dz, outBasis, 0);
        }
    }

    record Bezier(CoordSpace space, List<BezierSegment> segments) implements PathSpec {
        public Bezier {
            if (segments == null || segments.isEmpty()) {
                throw new VdfException("MODEL_PATH", "bezier", "Bezier path needs at least one segment");
            }
            segments = List.copyOf(segments);
        }

        @Override public void sampleInto(double progress, double[] outPos, double[] outBasis) {
            double u = Math.clamp(progress, 0.0, 1.0) * segments.size();
            int idx = Math.min(segments.size() - 1, (int) Math.floor(u));
            sampleSegmentInto(segments.get(idx), u - idx, outPos, outBasis);
        }

        static void sampleSegmentInto(BezierSegment s, double t, double[] outPos, double[] outBasis) {
            positionInto(s, t, outPos);
            if (outBasis == null) return;
            tangentInto(s, t, outBasis);
            Orientation.fromForward(outBasis[0], outBasis[1], outBasis[2], outBasis, 0);
        }

        static void positionInto(BezierSegment s, double t, double[] outPos) {
            double inv = 1.0 - t;
            double b0 = inv * inv * inv;
            double b1 = 3.0 * inv * inv * t;
            double b2 = 3.0 * inv * t * t;
            double b3 = t * t * t;
            outPos[0] = b0 * s.p0().x() + b1 * s.p1().x() + b2 * s.p2().x() + b3 * s.p3().x();
            outPos[1] = b0 * s.p0().y() + b1 * s.p1().y() + b2 * s.p2().y() + b3 * s.p3().y();
            outPos[2] = b0 * s.p0().z() + b1 * s.p1().z() + b2 * s.p2().z() + b3 * s.p3().z();
        }

        static void tangentInto(BezierSegment s, double t, double[] out) {
            double inv = 1.0 - t;
            double d0 = 3.0 * inv * inv;
            double d1 = 6.0 * inv * t;
            double d2 = 3.0 * t * t;
            out[0] = d0 * (s.p1().x() - s.p0().x()) + d1 * (s.p2().x() - s.p1().x()) + d2 * (s.p3().x() - s.p2().x());
            out[1] = d0 * (s.p1().y() - s.p0().y()) + d1 * (s.p2().y() - s.p1().y()) + d2 * (s.p3().y() - s.p2().y());
            out[2] = d0 * (s.p1().z() - s.p0().z()) + d1 * (s.p2().z() - s.p1().z()) + d2 * (s.p3().z() - s.p2().z());
        }
    }

    record Helix(CoordSpace space, Vec3 center, Axis axis, double startRadius, double endRadius,
                 double height, double turns, double startAngle) implements PathSpec {
        public Helix(CoordSpace space, Vec3 center, Axis axis, double startRadius, double endRadius,
                     double height, double turns) {
            this(space, center, axis, startRadius, endRadius, height, turns, 0.0);
        }

        @Override public void sampleInto(double progress, double[] outPos, double[] outBasis) {
            double t = Math.clamp(progress, 0.0, 1.0);
            double r = startRadius + (endRadius - startRadius) * t;
            double omega = turns * Math.PI * 2.0;
            double theta = startAngle + omega * t;
            double cos = Math.cos(theta), sin = Math.sin(theta);

            double localA = r * cos;
            double localB = r * sin;
            double localH = height * t;
            switch (axis) {
                case X -> {
                    outPos[0] = center.x() + localH; outPos[1] = center.y() + localA; outPos[2] = center.z() + localB;
                }
                case Y -> {
                    outPos[0] = center.x() + localA; outPos[1] = center.y() + localH; outPos[2] = center.z() + localB;
                }
                case Z -> {
                    outPos[0] = center.x() + localA; outPos[1] = center.y() + localB; outPos[2] = center.z() + localH;
                }
            }
            if (outBasis == null) return;
            double dr = endRadius - startRadius;
            double dA = dr * cos - r * omega * sin;
            double dB = dr * sin + r * omega * cos;
            switch (axis) {
                case X -> Orientation.fromForward(height, dA, dB, outBasis, 0);
                case Y -> Orientation.fromForward(dA, height, dB, outBasis, 0);
                case Z -> Orientation.fromForward(dA, dB, height, outBasis, 0);
            }
        }
    }
}
