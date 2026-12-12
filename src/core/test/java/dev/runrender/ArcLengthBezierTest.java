package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ArcLengthBezierTest {
    private static final String BODY = """
            {"vdf_version":2,"id":"test:distance","phases":{"show":{"duration":3,"elements":[
              {"id":"marker","duration":3,"path":%s,"plane":{"width":1,"height":1}}]}}}
            """;
    private static final String PATH = """
            {"kind":"BEZIER"%s,"segments":[
              {"p0":[0,0,0],"p1":[0,0,0],"p2":[1,0,0],"p3":[1,0,0]},
              {"p0":[1,0,0],"p1":[1,0,0],"p2":[10,0,0],"p3":[10,0,0]}]}
            """;

    private final double[] pos = new double[3];
    private final double[] basis = new double[9];

    @Test
    void omittedModeRemainsLegacyAndDistanceModeHandlesNonlinearCollinearCubics() {
        var legacy = loadPath(PATH.formatted(""));
        var explicitLegacy = loadPath(PATH.formatted(",\"parameterization\":\"PARAMETRIC\""));
        var distance = loadPath(PATH.formatted(",\"parameterization\":\"ARC_LENGTH\""));
        assertInstanceOf(PathSpec.Bezier.class, legacy);
        assertEquals(legacy, explicitLegacy);
        assertInstanceOf(ArcLengthBezier.class, distance);
        assertEquals(1, x(legacy, 0.5), 1e-12);
        for (int i = 0; i <= 100; i++) {
            assertEquals(i / 10.0, x(distance, i / 100.0), 0.004, "Distance at " + i + "%");
        }
        assertEquals(0, x(distance, -1), 0);
        assertEquals(10, x(distance, 2), 0);
    }

    @Test
    void curvedSegmentsAdvanceByNearlyEqualDistancesAndPreserveEndpoints() {
        var a = new PathSpec.BezierSegment(new Vec3(0, 0, 0), new Vec3(1, 0, 0), new Vec3(1, 2, 0), new Vec3(2, 2, 0));
        var b = new PathSpec.BezierSegment(a.p3(), new Vec3(4, 2, 0), new Vec3(7, -4, 0), new Vec3(11, 0, 0));
        var legacy = new PathSpec.Bezier(CoordSpace.WORLD, List.of(a, b));
        var byDistance = new ArcLengthBezier(legacy);
        double first = stepDistance(byDistance, 0.0, 0.1);
        for (int i = 1; i < 10; i++) {
            assertEquals(first, stepDistance(byDistance, i / 10.0, (i + 1) / 10.0), 0.01);
        }
        assertEquals(CoordSpace.WORLD, byDistance.space());
        for (double endpoint : new double[] {0, 1}) {
            legacy.sampleInto(endpoint, pos, basis);
            double[] expected = pos.clone(), orientation = basis.clone();
            byDistance.sampleInto(endpoint, pos, basis);
            assertArrayEquals(expected, pos);
            assertArrayEquals(orientation, basis);
        }
    }

    @Test
    void zeroLengthSegmentsDoNotGetTimeAndStationaryPathsStayFinite() {
        var point = new Vec3(2, 0, 0);
        var zero = new PathSpec.BezierSegment(point, point, point, point);
        var last = new PathSpec.BezierSegment(point, new Vec3(3, 0, 0), new Vec3(4, 0, 0), new Vec3(5, 0, 0));
        var stationary = new ArcLengthBezier(new PathSpec.Bezier(CoordSpace.LOCAL, List.of(zero)));
        assertEquals(2, x(stationary, 0.5), 0);
        assertEquals(1, basis[0], 0);
        var mixed = new ArcLengthBezier(new PathSpec.Bezier(CoordSpace.LOCAL, List.of(zero, last)));
        assertEquals(3.5, x(mixed, 0.5), 1e-9);
    }

    @Test
    void stationarySegmentsNeverStarveAReversingCurveOfSamples() {
        var zero = Vec3.ZERO;
        var pause = new PathSpec.BezierSegment(zero, zero, zero, zero);
        var reverse = new PathSpec.BezierSegment(zero, new Vec3(100, 0, 0), new Vec3(-100, 0, 0), zero);
        var compact = new ArcLengthBezier(new PathSpec.Bezier(CoordSpace.WORLD, List.of(reverse)));
        var segments = new ArrayList<>(Collections.nCopies(31, pause));
        segments.add(reverse);
        segments.addAll(Collections.nCopies(32, pause));
        var padded = new ArcLengthBezier(new PathSpec.Bezier(CoordSpace.WORLD, segments));
        double expected = (200 / Math.sqrt(3)) / 100;
        for (int i = 0; i < 100; i++) {
            double a = i / 100.0, b = (i + 1) / 100.0;
            double distance = stepDistance(padded, a, b);
            assertEquals(expected, distance, expected * 0.001);
            assertEquals(stepDistance(compact, a, b), distance, 1e-9);
        }
    }

    @Test
    void splitsBudgetAcrossSixtyFourMovingSegmentsWithUnequalCurvature() {
        var segments = new ArrayList<PathSpec.BezierSegment>();
        // 63 straight but nonuniform segments of length 1, then an out-and-back of length >115.
        for (int i = 0; i < 63; i++) {
            var point = new Vec3(i, 0, 0);
            segments.add(new PathSpec.BezierSegment(point, point, point, new Vec3(i + 1, 0, 0)));
        }
        var joint = new Vec3(63, 0, 0);
        segments.add(new PathSpec.BezierSegment(joint, new Vec3(163, 0, 0), new Vec3(-37, 0, 0), joint));
        var path = new ArcLengthBezier(new PathSpec.Bezier(CoordSpace.WORLD, segments));
        double expected = (63 + 200 / Math.sqrt(3)) / 100;
        for (int i = 0; i < 100; i++) {
            assertEquals(expected, stepDistance(path, i / 100.0, (i + 1) / 100.0, 2048), expected * 0.004);
        }
        assertEquals(0, x(path, 0), 0);
        assertEquals(63, x(path, 1), 0);
    }

    @Test
    void invalidOptionAndNonJoiningSegmentsHaveSpecificErrorsWithoutBreakingLegacyPaths() {
        String invalidMode = PATH.formatted(",\"parameterization\":\"FAST\"");
        assertTrue(assertThrows(VdfException.class, () -> loadPath(invalidMode)).path().endsWith("parameterization"));
        String gap = PATH.replace("\"p0\":[1,0,0]", "\"p0\":[2,0,0]");
        assertInstanceOf(PathSpec.Bezier.class, loadPath(gap.formatted("")));
        assertTrue(assertThrows(VdfException.class,
                () -> loadPath(gap.formatted(",\"parameterization\":\"ARC_LENGTH\""))).path().endsWith("segments[1].p0"));
    }

    @Test
    void arcLengthRejectsMissingHandlesBeforeBuildingItsTable() {
        String missingP1 = PATH.replace("\"p1\":[0,0,0],", "")
                .formatted(",\"parameterization\":\"ARC_LENGTH\"");
        assertEquals("phases.show.elements[0].path.segments[0].p1",
                assertThrows(VdfException.class, () -> loadPath(missingP1)).path());
    }

    private static PathSpec loadPath(String path) {
        return VdfJsonReader.load(BODY.formatted(path)).phases().get("show").elements().getFirst().path();
    }

    private double x(PathSpec path, double progress) {
        path.sampleInto(progress, pos, basis);
        return pos[0];
    }

    private double stepDistance(PathSpec path, double from, double to) {
        return stepDistance(path, from, to, 64);
    }

    private double stepDistance(PathSpec path, double from, double to, int samples) {
        path.sampleInto(from, pos, basis);
        double x = pos[0], y = pos[1], z = pos[2], distance = 0;
        for (int i = 1; i <= samples; i++) {
            path.sampleInto(from + (to - from) * i / samples, pos, basis);
            distance += Math.hypot(Math.hypot(pos[0] - x, pos[1] - y), pos[2] - z);
            x = pos[0]; y = pos[1]; z = pos[2];
        }
        return distance;
    }
}
