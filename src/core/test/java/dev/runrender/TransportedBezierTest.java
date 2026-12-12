package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SkillSimulator;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class TransportedBezierTest {
    static final String PATH = """
            {"kind":"BEZIER"%s,"segments":[
              {"p0":[-3,0,0],"p1":[-1.5,0.15,0],"p2":[0,1.5,0],"p3":[0.25,4.5,0]},
              {"p0":[0.25,4.5,0],"p1":[0.5,7.5,0],"p2":[2,8.85,0],"p3":[3.5,9,0]}]}
            """;
    private static final String DOCUMENT = """
            {"vdf_version":2,"id":"test:transport","phases":{"show":{"duration":3,"elements":[
              {"id":"marker","duration":3,"path":%s,"plane":{"width":1,"height":1}}]}}}
            """;

    @Test
    void removesReferenceAxisFlipWithoutChangingPositionOrForward() {
        var old = path("");
        var stable = path(",\"orientationMode\":\"TRANSPORT\"");
        assertInstanceOf(PathSpec.Bezier.class, old);
        assertInstanceOf(TransportedBezier.class, stable);
        var a = new double[3]; var b = new double[3];
        var fa = new double[9]; var fb = new double[9];
        var oldPrev = new double[9]; var stablePrev = new double[9];
        double worstOldDot = 1.0, worstStableDot = 1.0;
        for (int i = 0; i <= 360; i++) {
            double t = i / 360.0;
            old.sampleInto(t, a, fa);
            stable.sampleInto(t, b, fb);
            assertArrayEquals(a, b);
            assertEquals(1.0, dot(fa, 6, fb, 6), 1e-10);
            assertEquals(1.0, dot(fb, 0, fb, 0), 1e-10);
            assertEquals(0.0, dot(fb, 0, fb, 6), 1e-10);
            if (i > 0) {
                worstOldDot = Math.min(worstOldDot, dot(fa, 0, oldPrev, 0));
                worstStableDot = Math.min(worstStableDot, dot(fb, 0, stablePrev, 0));
            }
            System.arraycopy(fa, 0, oldPrev, 0, 9);
            System.arraycopy(fb, 0, stablePrev, 0, 9);
        }
        assertTrue(worstOldDot < -0.99, "Authoring example must cross the reference switch");
        assertTrue(worstStableDot > 0.9999, "No roll flip for a planar path");
    }

    @Test
    void distanceParameterizedTransportIsIndependentOfSeekOrder() {
        var distance = path(",\"parameterization\":\"ARC_LENGTH\"");
        var stable = path(",\"parameterization\":\"ARC_LENGTH\",\"orientationMode\":\"TRANSPORT\"");
        var position = new double[3]; var actual = new double[3];
        var frame = new double[9]; var expected = new double[9];
        for (double t : new double[]{0, 0.12, 0.43, 0.75, 0.999, 1}) {
            distance.sampleInto(t, position, frame);
            stable.sampleInto(t, actual, expected);
            assertArrayEquals(position, actual);
            assertEquals(1.0, dot(frame, 6, expected, 6), 1e-10);
            stable.sampleInto(0.97, actual, frame);
            stable.sampleInto(0.01, actual, frame);
            stable.sampleInto(t, actual, frame);
            assertArrayEquals(position, actual);
            assertArrayEquals(expected, frame);
        }
    }

    static final String TIGHT_TURN = """
            {"kind":"BEZIER"%s,"segments":[{
              "p0":[0,0,0],"p1":[-0.16933333333333334,0.00017204266666666669,1e-7],
              "p2":[-0.17200000000000001,0.000005418666666666683,2e-7],
              "p3":[-0.008000000000000007,0.00016679466666666664,3e-7]}]}
            """;

    @Test
    void smoothNearReversalDoesNotRollAbruptlyInEitherTimingMode() {
        for (boolean arcLength : new boolean[]{false, true}) {
            String timing = arcLength ? ",\"parameterization\":\"ARC_LENGTH\"" : "";
            var legacy = load(TIGHT_TURN.formatted(timing));
            var stable = load(TIGHT_TURN.formatted(timing + ",\"orientationMode\":\"TRANSPORT\""));
            double a = arcLength ? 0.515996111215803 : 0.5109345;
            double b = arcLength ? 0.515996111590794 : 0.510935;
            var position = new double[3];
            var expected = new double[3];
            var before = new double[9];
            var after = new double[9];
            var scratch = new double[9];
            stable.sampleInto(a, position, before);
            legacy.sampleInto(a, expected, scratch);
            assertArrayEquals(expected, position);
            stable.sampleInto(b, position, after);
            legacy.sampleInto(b, expected, scratch);
            assertArrayEquals(expected, position);
            assertEquals(1.0, dot(after, 6, scratch, 6), 1e-10);
            assertTrue(dot(before, 0, after, 0) > 0.999999, "Roll must stay continuous");
            stable.sampleInto(0.99, position, scratch);
            stable.sampleInto(0.01, position, scratch);
            stable.sampleInto(b, position, scratch);
            assertArrayEquals(after, scratch);
        }
    }

    @Test
    void tightTurnMatchesDenseReferenceEvenWithSixtyFourSegments() {
        var source = assertInstanceOf(PathSpec.Bezier.class, load(TIGHT_TURN.formatted("")));
        var segment = source.segments().getFirst();
        var path = new ArrayList<PathSpec.BezierSegment>();
        for (int i = 0; i < 31; i++) path.add(pauseAt(segment.p0()));
        path.add(segment);
        for (int i = 0; i < 32; i++) path.add(pauseAt(segment.p3()));
        var stable = new TransportedBezier(new PathSpec.Bezier(CoordSpace.LOCAL, path), false);
        var pos = new double[3];
        var basis = new double[9];
        var tangentBasis = new double[9];
        var reference = new double[9];
        source.sampleInto(0, pos, reference);
        for (int i = 0; i <= 8000; i++) {
            double t = 0.5079 + i * 2.5e-8;
            source.sampleInto(t, pos, tangentBasis);
            Orientation.alignBasisShortestArc(reference, 0, EmitterSpec.MeshForwardAxis.POS_Z,
                    tangentBasis[6], tangentBasis[7], tangentBasis[8]);
            if (i % 97 == 0) {
                stable.sampleInto((31 + t) / 64, pos, basis);
                assertTrue(dot(reference, 0, basis, 0) > 0.99999, "Mismatch at " + t);
                assertEquals(1.0, dot(basis, 6, tangentBasis, 6), 1e-10);
                assertEquals(1.0, dot(basis, 0, basis, 0), 1e-10);
                assertEquals(0.0, dot(basis, 0, basis, 6), 1e-10);
            }
        }
        stable.sampleInto(1.0, pos, basis);
        assertArrayEquals(new double[]{segment.p3().x(), segment.p3().y(), segment.p3().z()}, pos);
    }

    private static final String CORNER_DOCUMENT = """
            {"vdf_version":2,"id":"test:corner","phases":{"show":{"duration":2,"elements":[
              {"id":"marker","duration":2,"path":{"kind":"BEZIER","parameterization":"%s",
              "orientationMode":"%s","segments":[%s]},"mesh":{"shape":"CUBE"}}]}}}
            """;
    private static final String STATIONARY_SEGMENT = """
            {"p0":[0,0,0],"p1":[0,0,0],"p2":[0,0,0],"p3":[0,0,0]},
            """;
    private static final String CORNER_SEGMENTS = """
            {"p0":[0,0,0],"p1":[1,0,0],"p2":[2,0,0],"p3":[3,0,0]},
            {"p0":[3,0,0],"p1":[3,0,1],"p2":[3,0,2],"p3":[3,0,3]}
            """;

    @Test
    void arcLengthPositionsAndTransportedFramesUseTheSameSideAtARightAngle() {
        for (int padding : new int[]{0, 31, 62}) {
            assertCorner("ARC_LENGTH", padding, true);
        }
    }

    @Test
    void parametricRightAngleStillSelectsOutgoingSideAtTheExactJoin() {
        assertCorner("PARAMETRIC", 0, false);
    }

    private static void assertCorner(String timing, int padding, boolean incomingAtJoin) {
        var ref = corner(timing, "REFERENCE_UP", padding).phase("show").elements().getFirst().path();
        var definition = corner(timing, "TRANSPORT", padding);
        var sim = new SkillSimulator(definition, SpaceTransform.IDENTITY);
        var snapshot = RenderSnapshot.createDefault();
        var phase = definition.phase("show");
        var position = new double[3];
        var basis = new double[9];
        var keys = new String[0];
        var values = new double[0];
        for (double t : new double[]{Math.nextUp(0.5), 0.5, Math.nextDown(0.5), 0.5 - 1.0/240, 0.5 + 1.0/240}) {
            ref.sampleInto(t, position, basis);
            sim.stepPhaseTick(phase, 1, t * 2, t * 2, 0, keys, values, 0, snapshot);
            var element = snapshot.elements();
            assertTrue(element.active(0));
            assertEquals(position[0], element.x(0));
            assertEquals(position[1], element.y(0));
            assertEquals(position[2], element.z(0));
            if (t == 0.5) assertArrayEquals(new double[]{3, 0, 0}, position);
            boolean incoming = t < 0.5 || (t == 0.5 && incomingAtJoin);
            assertEquals(incoming ? 1.0 : 0.0, element.rawBasis()[6], 1e-12, "Forward X at " + t);
            assertEquals(0.0, element.rawBasis()[7], 1e-12, "Forward Y at " + t);
            assertEquals(incoming ? 0.0 : 1.0, element.rawBasis()[8], 1e-12, "Forward Z at " + t);
            assertEquals(1.0, dot(basis, 6, element.rawBasis(), 6), 1e-12);
        }
    }

    static SkillDefinition corner(String timing, String orientation, int padding) {
        return VdfJsonReader.load(CORNER_DOCUMENT.formatted(timing, orientation,
                STATIONARY_SEGMENT.repeat(padding) + CORNER_SEGMENTS));
    }

    @Test
    void stationaryKnotsAndPathsDoNotCreateAnInvalidBasis() {
        var p0 = new Vec3(0, 0, 0);
        var p1 = new Vec3(0, 3, 0);
        var pause = new PathSpec.BezierSegment(p0, p0, p0, p0);
        var vertical = new PathSpec.BezierSegment(p0, p0, p1, p1);
        var stable = new TransportedBezier(new PathSpec.Bezier(CoordSpace.LOCAL, List.of(pause, vertical, pauseAt(p1))), false);
        var xyz = new double[3]; var basis = new double[9];
        for (int i = 0; i <= 100; i++) {
            stable.sampleInto(i / 100.0, xyz, basis);
            assertEquals(1.0, basis[7], 1e-10);
            assertEquals(1.0, dot(basis, 0, basis, 0), 1e-10);
        }
        var point = new TransportedBezier(new PathSpec.Bezier(CoordSpace.LOCAL, List.of(pause)), true);
        point.sampleInto(0.5, xyz, basis);
        assertArrayEquals(new double[] {1,0,0,0,1,0,0,0,1}, basis);
    }

    @Test
    void aTrueCuspCanReverseForwardWithoutFlippingTheRightAxis() {
        var origin = Vec3.ZERO;
        var tip = new Vec3(1, 0, 0);
        var segment = new PathSpec.BezierSegment(origin, tip, tip, origin);
        var path = new TransportedBezier(new PathSpec.Bezier(CoordSpace.LOCAL, List.of(segment)), false);
        var p = new double[3];
        var before = new double[9];
        var at = new double[9];
        var after = new double[9];
        path.sampleInto(0.499, p, before);
        path.sampleInto(0.5, p, at);
        path.sampleInto(0.501, p, after);
        assertEquals(-1.0, dot(before, 6, after, 6), 1e-10);
        assertEquals(1.0, dot(before, 0, after, 0), 1e-10);
        assertEquals(1.0, dot(at, 0, at, 0), 1e-10);
        assertEquals(0.0, dot(at, 0, at, 6), 1e-10);
    }

    @Test
    void optionIsValidatedAndRejectsAPathGapOnlyWhenEnabled() {
        assertInstanceOf(PathSpec.Bezier.class, path(",\"orientationMode\":\"REFERENCE_UP\""));
        assertTrue(assertThrows(VdfException.class,
                () -> path(",\"orientationMode\":\"INVALID\"")).path().endsWith("orientationMode"));
        String gap = PATH.replace("\"p0\":[0.25,4.5,0]", "\"p0\":[2,4.5,0]");
        assertInstanceOf(PathSpec.Bezier.class, load(gap.formatted("")));
        assertTrue(assertThrows(VdfException.class,
                () -> load(gap.formatted(",\"orientationMode\":\"TRANSPORT\""))).path().endsWith("segments[1].p0"));
    }

    @Test
    void transportAndArcLengthStillRejectMissingControlPoints() {
        String missingP1 = PATH.replace("\"p1\":[-1.5,0.15,0],", "")
                .formatted(",\"parameterization\":\"ARC_LENGTH\",\"orientationMode\":\"TRANSPORT\"");
        assertEquals("phases.show.elements[0].path.segments[0].p1",
                assertThrows(VdfException.class, () -> load(missingP1)).path());
    }

    private static PathSpec.BezierSegment pauseAt(Vec3 p) { return new PathSpec.BezierSegment(p, p, p, p); }
    static PathSpec path(String options) { return load(PATH.formatted(options)); }
    static PathSpec load(String path) {
        return VdfJsonReader.load(DOCUMENT.formatted(path)).phases().get("show").elements().getFirst().path();
    }

    private static double dot(double[] a, int ai, double[] b, int bi) {
        return a[ai] * b[bi] + a[ai + 1] * b[bi + 1] + a[ai + 2] * b[bi + 2];
    }
}
