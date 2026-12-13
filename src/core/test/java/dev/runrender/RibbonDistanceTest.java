package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.CoordSpace;
import dev.runrender.model.VdfException;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.simulation.RibbonSimulator;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.TerrainSample;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonDistanceTest {
    static final double STEP = 1.0 / 120;

    static SkillSession line(int cap, String fields) {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ribbon","phases":{"run":{"elements":[
                  {"id":"s","duration":10,"path":{"kind":"LINEAR","from":[0,0,0],"to":[1200,0,0]},
                   "ribbon":{"spacing":0.1,"maxPoints":%d,"lifetime":1,"facing":"TUBE","style":"FLOW"%s}}
                ]}}}
                """.formatted(cap, fields)));
        session.start();
        return session;
    }

    @Test
    void omissionAndThresholdKeepEndpointSamplingAndInvalidModesFail() {
        for (String option : new String[]{"", ",\"sampling\":\"THRESHOLD\""}) {
            var session = line(16, option);
            session.tick(STEP);
            var r = session.currentSnapshot().ribbons();
            assertEquals(3, r.pointCount());
            for (int i = 0; i < 3; i++) assertEquals(0.5 * i, r.x(i), 1e-12);
            assertEquals(0f, r.ageFraction(1));
        }
        for (String value : new String[]{"null", "true", "123", "\"distance\"", "\"OTHER\""}) {
            assertThrows(VdfException.class, () -> line(16, ",\"sampling\":" + value));
        }
    }

    @Test
    void observesCrossingTimeAndDeterministicSeek() {
        var session = line(48, ",\"sampling\":\"DISTANCE\"");
        for (int i = 0; i < 4; i++) session.tick(STEP);
        var expected = session.newRenderSnapshot();
        expected.copyFrom(session.currentSnapshot());
        session.seekTo(4 * STEP, STEP);
        var actual = session.currentSnapshot().ribbons();
        assertEquals(41, actual.pointCount());
        assertEquals(expected.ribbons().stripSeq(0), actual.stripSeq(0));
        for (int i = 0; i <= 40; i++) {
            assertEquals(i * 0.1, actual.x(i), 1e-11);
            assertEquals(i * 0.1, actual.dist(i), 1e-6);
            assertEquals(i, actual.pointSampleSeq(i));
            assertEquals((4 - 0.1 * i) * STEP, actual.ageFraction(i), 1e-7);
            assertEquals(expected.ribbons().x(i), actual.x(i));
            assertEquals(expected.ribbons().ageFraction(i), actual.ageFraction(i));
        }
    }

    @Test
    void interpolationTracksHeadWhenEntireRingHasBeenReplaced() {
        for (int cap : new int[]{2, 3, 10, 14, 48}) {
            var session = line(cap, ",\"sampling\":\"DISTANCE\"");
            var out = session.newRenderSnapshot();
            session.tick(STEP);
            session.tick(STEP);
            for (double t : new double[]{0, 0.01, 0.5, 0.95, 1}) {
                session.sample(t, out);
                var r = out.ribbons();
                assertEquals(1, r.stripCount());
                assertTrue(r.pointCount() <= cap);
                assertEquals(1 + t, r.x(r.pointCount() - 1), 1e-9);
                for (int i = 1; i < r.pointCount(); i++) {
                    assertTrue(r.x(i) > r.x(i - 1));
                    assertTrue(r.dist(i) > r.dist(i - 1));
                    assertTrue(r.pointSampleSeq(i) > r.pointSampleSeq(i - 1));
                }
            }
        }
    }

    @Test
    void shortLifetimePrunesCrossingsNotTheSegmentThatProducesThem() {
        for (String motion : new String[]{
                "\"path\":{\"kind\":\"LINEAR\",\"from\":[0,0,0],\"to\":[120,0,0]}",
                "\"offset\":[{\"mul\":[120,{\"time\":\"ELEMENT\"}]},0,0]"}) {
            for (double dt : new double[]{STEP, 0.05}) {
                double spacing = dt == STEP ? 0.1 : 0.4;
                double life = dt == STEP ? 0.003 : 0.011;
                var session = SkillSession.create(VdfJsonReader.load("""
                        {"vdf_version":2,"id":"test:short","phases":{"run":{"elements":[
                          {"id":"s","duration":1,%s,
                           "ribbon":{"sampling":"DISTANCE","spacing":%s,"lifetime":%s,"facing":"TUBE","style":"FLOW"}}]}}}
                        """.formatted(motion, spacing, life)));
                session.start();
                for (int tick = 1; tick <= 3; tick++) {
                    session.tick(dt);
                    var r = session.currentSnapshot().ribbons();
                    assertEquals(4, r.pointCount(), motion + " at dt=" + dt);
                    for (int i = 0; i < 4; i++) {
                        double remaining = (3 - i) * spacing;
                        assertEquals(tick * dt * 120 - remaining, r.x(i), 1e-10);
                        assertEquals(r.x(i), r.dist(i), 1e-6);
                        assertEquals(remaining / (120 * life), r.ageFraction(i), 1e-6);
                    }
                }
            }
        }
    }

    @Test
    void changedAnchorAtZeroElapsedTimeStartsFreshWithoutBridging() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:refresh","phases":{"run":{"elements":[
                  {"id":"s","duration":1,"path":{"kind":"LINEAR","from":[0,0,0],"to":[120,0,0]},
                   "ribbon":{"sampling":"DISTANCE","spacing":0.1}}]}}}
                """);
        var space = new SpaceTransform.MutableOrigin();
        var session = SkillSession.create(def, space);
        session.start();
        session.tick(STEP);
        space.setOriginOnly(0.5, 0, 0);
        session.refreshSnapshot();
        assertEquals(11, session.currentSnapshot().ribbons().pointCount());
        session.refreshSnapshot();
        session.tick(STEP);
        var r = session.currentSnapshot().ribbons();
        assertEquals(2, r.stripCount());
        assertEquals(1.0, r.x(10), 1e-9);
        assertEquals(1.5, r.x(11), 1e-9);
        assertEquals(0f, r.dist(11));
    }

    @Test
    void exactBudgetAtLargeWorldCoordinatesNeverBecomesAFalseJump() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:far","phases":{"run":{"elements":[
                  {"id":"s","duration":1,"path":{"kind":"LINEAR","from":[0,0,0],"to":[24,0,0]},
                   "ribbon":{"sampling":"DISTANCE","spacing":0.00625,"maxPoints":64}}]}}}
                """);
        for (double origin : new double[]{0, 1000, 29_999_980, -29_999_980}) {
            var transform = new SpaceTransform.MutableOrigin();
            transform.set(origin, 0, 0, 0);
            var session = SkillSession.create(def, transform);
            session.start();
            for (int tick = 1; tick <= 60; tick++) {
                session.tick(STEP);
                var r = session.currentSnapshot().ribbons();
                assertEquals(1, r.stripCount());
                assertEquals(0, r.stripSeq(0));
                int last = r.pointCount() - 1;
                assertEquals(32 * tick, r.pointSampleSeq(last));
                assertEquals(origin + 0.2 * tick, r.x(last), 2e-8);
                assertEquals(0.2 * tick, r.dist(last), 1e-6);
            }
        }
    }

    private static VisualSpec.Ribbon spec() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:trail","phases":{"run":{"elements":[
                  {"id":"s","duration":1,"ribbon":{"spacing":1,"sampling":"DISTANCE","lifetime":1,
                   "facing":"SURFACE","style":"FLOW","widthOverLife":[[0,1],[1,0]]}}]}}}
                """);
        return (VisualSpec.Ribbon) def.phase("run").elements().getFirst().visual();
    }

    private static void point(RibbonSimulator sim, VisualSpec.Ribbon spec, double x) {
        sim.pushSample(0, 1, spec, VisualSpec.MaterialSpec.WHITE, x, 0, 0, 1, 1, 1, 1);
    }

    @Test
    void carriesDistanceThroughTurnWithInterpolatedNormalsAndLatestStripTint() {
        var sim = new RibbonSimulator(1, 32);
        var spec = spec();
        var r = new RibbonBuffer(1, 32);
        point(sim, spec, 0);
        point(sim, spec, 0.75);
        var mat = VisualSpec.MaterialSpec.WHITE;
        sim.pushSample(0, 1, spec, mat, 0.75, 0, 0, 1, 1, 1, 1, 1, 0, 0);
        sim.advanceAges(0.25);
        sim.pushSample(0, 1, spec, mat, 0.75, 0.5, 0, 1, 1, 1, 1, 0, 0, 1);
        sim.pushSample(0, 1, spec, mat, 0.75, 2, 0, 0.3f, 0.4f, 0.5f, 0.6f, 0, 0, -1);
        sim.exportTo(r);
        assertEquals(3, r.pointCount());
        assertEquals(0.75, r.x(1));
        assertEquals(0.25, r.y(1));
        assertEquals(1.25, r.y(2));
        assertEquals(1f, r.dist(1));
        assertEquals(2f, r.dist(2));
        assertEquals(Math.sqrt(0.5), r.nx(1), 1e-6);
        assertEquals(Math.sqrt(0.5), r.nz(1), 1e-6);
        assertEquals(1f, r.ny(2)); // Opposing normals at the midpoint.
        assertEquals(0.875f, r.width(1));
        assertEquals(0.3f, r.r(0));
        assertEquals(0.6f, r.a(1));
    }

    @Test
    void breaksOnOverflowAndExplicitGapsWithoutBridgingOrCarryingResidual() {
        var sim = new RibbonSimulator(1, 64);
        var spec = spec();
        var r = new RibbonBuffer(1, 64);
        point(sim, spec, 0);
        point(sim, spec, 16.25); // Exactly 16 crossings.
        point(sim, spec, 33);
        point(sim, spec, 34.75);
        sim.markBreak(0, 1);
        point(sim, spec, 35);
        point(sim, spec, 36);
        point(sim, spec, Double.NaN);
        point(sim, spec, 37);
        point(sim, spec, 38);
        sim.exportTo(r);
        assertEquals(4, r.stripCount());
        assertEquals(17, r.stripLength(0));
        for (int i = 1; i < 4; i++) {
            int start = r.stripStart(i);
            assertEquals(2, r.stripLength(i));
            assertNotEquals(r.stripSeq(i - 1), r.stripSeq(i));
            assertEquals(0f, r.dist(start));
            assertEquals(1f, r.dist(start + 1));
            assertEquals(31 + 2 * i, r.x(start));
            assertEquals(32 + 2 * i, r.x(start + 1));
            assertEquals(start, r.pointSampleSeq(start));
        }
    }

    @Test
    void expiredRunCannotMatchNewStripWithSameSlotAndVisit() {
        var sim = new RibbonSimulator(1, 64);
        var spec = spec();
        var prev = RenderSnapshot.createDefault();
        var curr = RenderSnapshot.createDefault();
        var out = RenderSnapshot.createDefault();
        point(sim, spec, 0);
        point(sim, spec, 2.75);
        sim.exportTo(prev.ribbons());
        sim.advanceAges(1.1);
        assertFalse(sim.hasActivePoints());
        point(sim, spec, 100);
        point(sim, spec, 102);
        sim.exportTo(curr.ribbons());
        assertNotEquals(prev.ribbons().stripSeq(0), curr.ribbons().stripSeq(0));
        new FrameInterpolator().interpolate(prev, curr, 0.5, out);
        assertEquals(100, out.ribbons().x(0));
        assertEquals(101, out.ribbons().x(1));
        sim.resetAll();
        point(sim, spec, 0);
        point(sim, spec, 1);
        sim.exportTo(out.ribbons());
        assertEquals(prev.ribbons().stripSeq(0), out.ribbons().stripSeq(0));
    }

    @Test
    void missingGroundEndpointKeepsNearSideAndRestartsAcrossGap() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ground","phases":{"run":{"elements":[
                  {"id":"s","duration":1,"path":{"kind":"LINEAR","from":[0,0,0],"to":[120,0,0]},
                   "ground":{"whenMissing":"HIDE","offsetY":0.05,"tintFromBlock":1},
                   "ribbon":{"sampling":"DISTANCE","spacing":0.5,"facing":"SURFACE"}}]}}}
                """);
        var space = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}
            @Override public boolean sampleTerrain(double x, double y, double z, double up, double drop, TerrainSample out) {
                out.reset();
                out.surfaceY = 1;
                out.r = 0.5f;
                return x < 5.5 || x > 7.5;
            }
        };
        var session = SkillSession.create(def, space);
        session.start();
        session.tick(0.05);
        var r = session.currentSnapshot().ribbons();
        assertEquals(11, r.pointCount());
        assertEquals(5.0, r.x(10), 1e-10);
        session.tick(0.05);
        assertEquals(2, r.stripCount());
        assertEquals(8, r.x(r.stripStart(1)), 1e-10);
        assertEquals(0f, r.dist(r.stripStart(1)));
        for (int i = 0; i < r.pointCount(); i++) {
            assertTrue(r.x(i) < 5.5 || r.x(i) > 7.5);
            assertEquals(1.05, r.y(i), 1e-10);
            assertEquals(0.5f, r.r(i));
        }
    }
}
