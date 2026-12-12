package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import org.junit.jupiter.api.Test;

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
    private static PathSpec load(String path) {
        return VdfJsonReader.load(DOCUMENT.formatted(path)).phases().get("show").elements().getFirst().path();
    }

    private static double dot(double[] a, int ai, double[] b, int bi) {
        return a[ai] * b[bi] + a[ai + 1] * b[bi + 1] + a[ai + 2] * b[bi + 2];
    }
}
