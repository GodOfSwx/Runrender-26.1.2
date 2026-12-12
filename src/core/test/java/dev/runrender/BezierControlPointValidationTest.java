package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.PathSpec;
import dev.runrender.model.VdfException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class BezierControlPointValidationTest {
    private static final String INLINE = """
            {"vdf_version":2,"id":"test:bezier_points","phases":{"show":{"duration":1,"elements":[
              {"id":"e","duration":1,"path":{"kind":"BEZIER","segments":[{%s}]},"plane":{"width":1,"height":1}}]}}}
            """;
    private static final String NAMED = """
            {"vdf_version":2,"id":"test:bezier_points","paths":{"move":{"kind":"BEZIER","segments":[{%s}]}},
             "phases":{"show":{"duration":1,"elements":[
              {"id":"e","duration":1,"path":"move","plane":{"width":1,"height":1}}]}}}
            """;
    private static final String[] POINTS = {"\"p0\":[10,0,0]", "\"p1\":[11,0,0]", "\"p2\":[12,0,0]", "\"p3\":[13,0,0]"};

    @Test
    void reportsEveryMissingControlKeyAtItsOwnPath() {
        for (int i = 0; i < POINTS.length; i++) {
            var fields = new java.util.StringJoiner(",");
            for (int j = 0; j < POINTS.length; j++) if (i != j) fields.add(POINTS[j]);
            String key = "p" + i;
            var error = assertThrows(VdfException.class, () -> VdfJsonReader.load(INLINE.formatted(fields.toString())));
            assertEquals("phases.show.elements[0].path.segments[0]." + key, error.path());
        }
    }

    @Test
    void rejectsTheReportedTwoMissingHandlesAndNullInNamedPaths() {
        var missing = assertThrows(VdfException.class, () -> VdfJsonReader.load(
                NAMED.formatted("\"p0\":[10,0,0],\"p3\":[13,0,0]")));
        assertEquals("paths.move.segments[0].p1", missing.path());
        var nil = assertThrows(VdfException.class, () -> VdfJsonReader.load(
                NAMED.formatted("\"p0\":[10,0,0],\"p1\":[11,0,0],\"p2\":null,\"p3\":[13,0,0]")));
        assertEquals("paths.move.segments[0].p2", nil.path());
    }

    @Test
    void preservesExplicitOriginAndCorrectedCurve() {
        var origin = VdfJsonReader.load(INLINE.formatted(
                "\"p0\":[10,0,0],\"p1\":[0,0,0],\"p2\":[12,0,0],\"p3\":[13,0,0]"));
        var bezier = assertInstanceOf(PathSpec.Bezier.class, origin.phase("show").elements().getFirst().path());
        assertEquals(dev.runrender.model.Vec3.ZERO, bezier.segments().getFirst().p1());

        var path = VdfJsonReader.load(INLINE.formatted(String.join(",", POINTS))).phase("show").elements().getFirst().path();
        double[] xyz = new double[3], basis = new double[9];
        for (int i = 0; i <= 100; i++) {
            path.sampleInto(i / 100.0, xyz, basis);
            assertEquals(10 + 3.0 * i / 100.0, xyz[0], 1e-10);
        }
    }
}
