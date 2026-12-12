package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import org.junit.jupiter.api.Test;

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
        path.sampleInto(from, pos, basis);
        double x = pos[0], y = pos[1], z = pos[2], distance = 0;
        for (int i = 1; i <= 64; i++) {
            path.sampleInto(from + (to - from) * i / 64, pos, basis);
            distance += Math.hypot(Math.hypot(pos[0] - x, pos[1] - y), pos[2] - z);
            x = pos[0]; y = pos[1]; z = pos[2];
        }
        return distance;
    }
}
