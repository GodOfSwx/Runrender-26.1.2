package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class PathPositionTest {
    static PathSpec[] paths() {
        var origin = new Vec3(-1, 2, 0.5);
        var first = new PathSpec.BezierSegment(origin, origin, new Vec3(4, -3, 1), Vec3.ZERO);
        var last = new PathSpec.BezierSegment(Vec3.ZERO, Vec3.UP, new Vec3(3, 1, -2), Vec3.ONE);
        var curve = new PathSpec.Bezier(CoordSpace.LOCAL, List.of(first, last));
        var still = new PathSpec.Bezier(CoordSpace.WORLD,
                List.of(new PathSpec.BezierSegment(origin, origin, origin, origin)));
        return new PathSpec[]{
                new PathSpec.Point(CoordSpace.LOCAL, origin),
                new PathSpec.Linear(CoordSpace.WORLD, origin, Vec3.ONE),
                new PathSpec.Helix(CoordSpace.LOCAL, origin, PathSpec.Axis.X, 0, 2, -4, 3, 0.5),
                new PathSpec.Helix(CoordSpace.WORLD, origin, PathSpec.Axis.Y, 4, 1, 3, -1, -0.75),
                new PathSpec.Helix(CoordSpace.LOCAL, origin, PathSpec.Axis.Z, 0, 0, 0, 0),
                curve, new ArcLengthBezier(curve), new TransportedBezier(curve, false),
                new TransportedBezier(curve, true), new ArcLengthBezier(still), new TransportedBezier(still, true)
        };
    }

    @Test
    void xyzMatchesFullPoseExactlyIncludingClampsNaNAndStationarySegments() {
        var expected = new double[3];
        var actual = new double[3];
        var basis = new double[9];
        for (var path : paths()) {
            for (double t : new double[]{Double.NaN, Double.NEGATIVE_INFINITY, -1, -0.0, 0, Double.MIN_VALUE,
                    Math.nextDown(0.5), 0.5, Math.nextUp(0.5), Math.nextDown(1.0), 1, 2, Double.POSITIVE_INFINITY}) {
                path.sampleInto(t, expected, basis);
                path.samplePositionInto(t, actual);
                assertArrayEquals(expected, actual);
            }
            for (int i = 1023; i > 0; i--) {
                double t = i / 1024.0;
                path.sampleInto(t, expected, basis);
                path.samplePositionInto(t, actual);
                assertArrayEquals(expected, actual);
            }
        }
    }

    @Test
    void incomingArcLengthKnotIsNotRoundedToTheOutgoingSegment() {
        // A sub-epsilon join makes the two sides distinguishable, even at the exact tie.
        double x = 3 + 0x1.0p-26;
        var first = new PathSpec.BezierSegment(Vec3.ZERO, new Vec3(1, 0, 0), new Vec3(2, 0, 0), new Vec3(3, 0, 0));
        var last = new PathSpec.BezierSegment(new Vec3(x, 0, 0), new Vec3(x, 1, 0), new Vec3(x, 2, 0), new Vec3(x, 3, 0));
        var curve = new PathSpec.Bezier(CoordSpace.LOCAL, List.of(first, last));
        var out = new double[3];
        for (PathSpec path : new PathSpec[]{new ArcLengthBezier(curve), new TransportedBezier(curve, true)}) {
            path.samplePositionInto(0.5, out);
            assertArrayEquals(new double[]{3, 0, 0}, out);
            path.samplePositionInto(Math.nextUp(0.5), out);
            assertTrue(out[0] > 3 && out[1] > 0);
        }
    }

    @Test
    void transportedRibbonAndRateBirthsFollowTheSameAuthoredPose() {
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:path","phases":{"p":{"duration":1,"elements":[{
                  "id":"trail","duration":1,
                  "path":{"kind":"BEZIER","parameterization":"ARC_LENGTH","orientationMode":"TRANSPORT",
                    "segments":[{"p0":[0,0,0],"p1":[2,1,0],"p2":[3,2,1],"p3":[4,3,2]}]},
                  "ribbon":{"spacing":0.01,"maxPoints":32,"lifetime":1,"facing":"TUBE","style":"FLOW"},
                  "emit":{"rate":128,"ratePlacement":"BIRTH_TIME","particle":{"lifetime":1}}}]}}}
                """);
        var path = definition.phase("p").elements().getFirst().path();
        var session = SkillSession.create(definition);
        session.start();
        session.tick(1.0 / 32); // four ribbon intervals and four exact rate crossings
        var particles = session.currentSnapshot().particles();
        var ribbon = session.currentSnapshot().ribbons();
        assertEquals(4, particles.count());
        assertEquals(5, ribbon.pointCount());
        var xyz = new double[3];
        var basis = new double[9];
        for (int i = 1; i <= 4; i++) {
            path.sampleInto(i / 128.0, xyz, basis);
            assertArrayEquals(xyz, new double[]{ribbon.x(i), ribbon.y(i), ribbon.z(i)});
            assertArrayEquals(xyz, new double[]{particles.x(i - 1), particles.y(i - 1), particles.z(i - 1)});
        }
    }
}
