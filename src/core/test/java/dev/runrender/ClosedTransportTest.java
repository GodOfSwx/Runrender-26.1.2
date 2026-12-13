package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.PathSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.TransportedBezier;
import dev.runrender.model.VdfException;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ClosedTransportTest {
    private static final String LOOP = """
            {"p0":[0,0,0],"p1":[1,0,0],"p2":[3,0,0],"p3":[3,1,0]},
            {"p0":[3,1,0],"p1":[3,2,0],"p2":[2,4,-1],"p3":[1,4,-2]},
            {"p0":[1,4,-2],"p1":[0,4,-3],"p2":[-1,0,0],"p3":[0,0,0]}
            """;

    private static SkillDefinition definition(String timing, String orientation, String segments) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:loop","phases":{"show":{"duration":2,"elements":[{
                  "id":"marker","duration":2,"path":{"kind":"BEZIER","parameterization":"%s",
                  "orientationMode":"%s","segments":[%s]},"mesh":{"shape":"CUBE","followPathBetweenTicks":true}
                }]}}}
                """.formatted(timing, orientation, segments));
    }

    static PathSpec closed(String timing) {
        return definition(timing, "TRANSPORT_CLOSED", LOOP).phase("show").elements().getFirst().path();
    }

    @Test
    void correctsSignedRollByDistanceWithoutMovingTheCurveOrChangingItsTangent() {
        String mirror = LOOP.replace("4,-1]", "4,1]").replace("4,-2]", "4,2]").replace("4,-3]", "4,3]");
        for (String segments : new String[]{LOOP, mirror}) {
            for (String timing : new String[]{"PARAMETRIC", "ARC_LENGTH"}) {
                var legacy = definition(timing, "TRANSPORT", segments).phase("show").elements().getFirst().path();
                var path = definition(timing, "TRANSPORT_CLOSED", segments).phase("show").elements().getFirst().path();
                assertInstanceOf(TransportedBezier.class, path);
                var p = new double[3]; var q = new double[3];
                var start = new double[9]; var a = new double[9]; var b = new double[9];
                legacy.sampleInto(0, p, start);
                legacy.sampleInto(1, q, a);
                double residual = roll(a, start);
                assertTrue(Math.abs(residual) > 0.05, "Legacy transport must keep the observable seam");
                path.sampleInto(0, p, b);
                assertArrayEquals(start, b);
                path.sampleInto(1, q, b);
                assertArrayEquals(p, q);
                assertArrayEquals(start, b);
                path.sampleInto(Math.nextDown(1.0), q, b);
                assertArrayEquals(start, b, 1e-10, "The correction must not snap at 1");

                // Independent dense polyline oracle: PARAMETRIC does not traverse equal distances per second.
                int steps = 12_000;
                var length = new double[steps + 1];
                for (int i = 1; i <= steps; i++) {
                    legacy.sampleInto((double) i / steps, q, a);
                    length[i] = length[i - 1] + Math.hypot(Math.hypot(q[0] - p[0], q[1] - p[1]), q[2] - p[2]);
                    System.arraycopy(q, 0, p, 0, 3);
                }
                for (int i = steps - 1; i >= 0; i -= 7) {
                    double t = (double) i / steps;
                    legacy.sampleInto(t, p, a);
                    path.sampleInto(t, q, b);
                    assertArrayEquals(p, q);
                    for (int j = 6; j < 9; j++) assertEquals(a[j], b[j]);
                    assertEquals(residual * length[i] / length[steps], roll(a, b), 2e-5);
                }
            }
        }
    }

    private static double roll(double[] a, double[] b) {
        return Math.atan2(a[3]*b[0] + a[4]*b[1] + a[5]*b[2], a[0]*b[0] + a[1]*b[1] + a[2]*b[2]);
    }

    @Test
    void meshFollowsTheCorrectedPoseWhenScrubbingBetweenTicks() {
        var def = definition("ARC_LENGTH", "TRANSPORT_CLOSED", LOOP);
        var path = def.phase("show").elements().getFirst().path();
        var session = SkillSession.create(def);
        session.start();
        session.tick(1);
        session.tick(1.0 / 120);
        var snapshot = RenderSnapshot.createDefault();
        var xyz = new double[3]; var basis = new double[9];
        for (double partial : new double[]{0.875, 0.125, 0.5, 0.875}) {
            session.sample(partial, snapshot);
            var element = snapshot.elements();
            path.sampleInto((1 + partial / 120) / 2, xyz, basis);
            assertEquals(xyz[0], element.x(0), 1e-12);
            assertEquals(xyz[1], element.y(0), 1e-12);
            assertEquals(xyz[2], element.z(0), 1e-12);
            for (int j = 0; j < 9; j++) assertEquals(basis[j], element.basisAt(0, j), 1e-12);
        }
    }

    @Test
    void validatesPositionAndTrueEndpointDerivativesOnlyForTheOptIn() {
        for (String timing : new String[]{"PARAMETRIC", "ARC_LENGTH"}) {
            for (String bad : new String[]{
                    LOOP.replace("\"p3\":[0,0,0]", "\"p3\":[0,1e-9,0]"),
                    LOOP.replace("[-1,0,0]", "[1,0,0]"),
                    LOOP.replace("[-1,0,0]", "[0,1,0]"),
                    LOOP.replace("[-1,0,0]", "[0,0,0]"),
                    LOOP.replace("[1,0,0]", "[0,0,0]"),
                    LOOP.replace("[3,2,0]", "[3,0,0]"),
                    // Identical seam directions, but this collinear cubic doubles back twice.
                    "{\"p0\":[0,0,0],\"p1\":[1,0,0],\"p2\":[-1,0,0],\"p3\":[0,0,0]}"}) {
                assertDoesNotThrow(() -> definition(timing, "TRANSPORT", bad));
                var error = assertThrows(VdfException.class, () -> definition(timing, "TRANSPORT_CLOSED", bad));
                assertEquals("DEF_PATH", error.code());
                assertTrue(error.path().startsWith("phases.show.elements[0].path.segments["));
            }
            assertDoesNotThrow(() -> definition(timing, "TRANSPORT_CLOSED", LOOP.replace("[-1,0,0]", "[-2,0,0]")));
            assertDoesNotThrow(() -> definition(timing, "transport", LOOP));
            assertThrows(VdfException.class, () -> definition(timing, "transport_closed", LOOP));
            assertThrows(VdfException.class, () -> definition(timing, "TRANSPORT_CLOSED",
                    LOOP.replace("[1,0,0]", "[1e308,0,0]")));
            assertThrows(VdfException.class, () -> definition(timing, "TRANSPORT_CLOSED", (LOOP + ",").repeat(21) + LOOP));
        }
    }
}
