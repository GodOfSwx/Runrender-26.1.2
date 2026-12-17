package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VdfException;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MeshPathInterpolationTest {
    static final double HALF_STEP = 1.0 / 240;

    static SkillDefinition corner(boolean followPath, String elementOptions) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:corner","phases":{"show":{"duration":2,"elements":[{
                  "id":"cube","duration":2,%s"path":{"kind":"BEZIER","parameterization":"ARC_LENGTH",
                  "orientationMode":"TRANSPORT","segments":[
                    {"p0":[0,0,0],"p1":[1,0,0],"p2":[2,0,0],"p3":[3,0,0]},
                    {"p0":[3,0,0],"p1":[3,0,1],"p2":[3,0,2],"p3":[3,0,3]}]},
                  "mesh":{"shape":"CUBE"%s}}]}}}
                """.formatted(elementOptions, followPath ? ",\"followPathBetweenTicks\":true" : ""));
    }

    @Test
    void optInKeepsPositionAndForwardOnTheCorrectSideOfAHardCorner() {
        var path = corner(true, "").phase("show").elements().getFirst().path();
        var session = SkillSession.create(corner(true, ""));
        session.start();
        session.tick(1 - HALF_STEP);
        var before = RenderSnapshot.createDefault();
        before.copyFrom(session.currentSnapshot());
        session.tick(2 * HALF_STEP);
        var after = RenderSnapshot.createDefault();
        after.copyFrom(session.currentSnapshot());
        var out = RenderSnapshot.createDefault();
        var p = new double[3];
        var basis = new double[9];
        for (double partial : new double[]{0, .25, .5, .75, 1}) {
            session.sampleBetween(before, after, partial, out);
            var e = out.elements();
            path.sampleInto(e.phaseTime() / 2, p, basis);
            assertEquals(p[0], e.x(0), 1e-12);
            assertEquals(p[1], e.y(0), 1e-12);
            assertEquals(p[2], e.z(0), 1e-12);
            for (int j = 0; j < 9; j++) assertEquals(basis[j], e.basisAt(0, j), 1e-12);
        }
    }

    @Test
    void interiorPathPoseIgnoresStoredEndpointsButBoundarySamplesKeepThem() {
        var session = SkillSession.create(corner(true, ""));
        var before = RenderSnapshot.createDefault();
        var after = RenderSnapshot.createDefault();
        session.start();
        session.tick(1 - HALF_STEP);
        before.copyFrom(session.currentSnapshot());
        session.tick(2 * HALF_STEP);
        after.copyFrom(session.currentSnapshot());

        // Change stored endpoint poses without changing the mesh path inputs.
        var shiftedBefore = RenderSnapshot.createDefault();
        shiftedBefore.copyFrom(before);
        shiftedBefore.elements().applyAnchorDelta(0, 0, 0, 4, 5, 6,
                new double[]{0, 1, 0, -1, 0, 0, 0, 0, 1});
        var shiftedAfter = RenderSnapshot.createDefault();
        shiftedAfter.copyFrom(after);
        shiftedAfter.elements().applyAnchorDelta(0, 0, 0, -7, 8, 9,
                new double[]{0, 0, 1, 0, 1, 0, -1, 0, 0});

        var expected = RenderSnapshot.createDefault();
        var actual = RenderSnapshot.createDefault();
        for (double t : new double[]{Math.nextUp(0.0), .25, .5, .75, Math.nextDown(1.0)}) {
            session.sampleBetween(before, after, t, expected);
            session.sampleBetween(shiftedBefore, shiftedAfter, t, actual);
            assertSamePose(expected.elements(), actual.elements(), 0.0);
        }
        session.sampleBetween(shiftedBefore, shiftedAfter, 0.0, actual);
        assertSamePose(shiftedBefore.elements(), actual.elements(), 1e-12);
        session.sampleBetween(shiftedBefore, shiftedAfter, 1.0, actual);
        assertSamePose(shiftedAfter.elements(), actual.elements(), 1e-12);
    }

    private static void assertSamePose(FrameBuffer expected, FrameBuffer actual, double delta) {
        assertEquals(expected.x(0), actual.x(0), delta);
        assertEquals(expected.y(0), actual.y(0), delta);
        assertEquals(expected.z(0), actual.z(0), delta);
        for (int i = 0; i < 9; i++) assertEquals(expected.basisAt(0, i), actual.basisAt(0, i), delta);
    }

    @Test
    void omittedOptionKeepsLegacyChordAndOrientationSmoothing() {
        var session = SkillSession.create(corner(false, ""));
        session.start();
        session.tick(1 - HALF_STEP);
        session.tick(2 * HALF_STEP);
        var out = RenderSnapshot.createDefault();
        session.sample(.5, out);
        assertEquals(3 - .00625, out.elements().x(0), 1e-12);
        assertEquals(.00625, out.elements().z(0), 1e-12);
        assertEquals(Math.sqrt(.5), out.elements().basisAt(0, 6), 1e-12);
        assertEquals(Math.sqrt(.5), out.elements().basisAt(0, 8), 1e-12);
    }

    @Test
    void preservesMovingAnchorSeparateOrientationSpaceAndAuthoredRotation() {
        var definition = corner(true, """
                "orientationSpace":"WORLD","offset":[0,2,0],"baseRotationDeg":[0,30,0],
                """);
        var anchor = new SpaceTransform.MutableOrigin();
        anchor.set(10, 3, 0, Math.PI / 2);
        var session = SkillSession.create(definition, anchor);
        session.start();
        session.tick(1 - HALF_STEP);
        anchor.setOriginOnly(12, 3, 0);
        session.tick(2 * HALF_STEP);
        var result = RenderSnapshot.createDefault();
        session.sample(.5, result);
        var referenceTransform = new SpaceTransform.MutableOrigin();
        referenceTransform.set(11, 3, 0, Math.PI / 2);
        var reference = SkillSession.create(definition, referenceTransform);
        reference.start();
        reference.tick(1);
        var a = result.elements();
        var b = reference.currentSnapshot().elements();
        assertEquals(b.x(0), a.x(0), 1e-12);
        assertEquals(b.y(0), a.y(0), 1e-12);
        assertEquals(b.z(0), a.z(0), 1e-12);
        for (int j = 0; j < 9; j++) assertEquals(b.basisAt(0, j), a.basisAt(0, j), 1e-12);
    }

    @Test
    void rejectsUnsupportedGroundFollowingWithAnExactFieldPath() {
        assertTrue(assertThrows(VdfException.class, () -> corner(true, "\"ground\":{},"))
                .path().endsWith("mesh.followPathBetweenTicks"));
        assertDoesNotThrow(() -> corner(false, "\"ground\":{},"));
    }
}
