package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.TrailBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleTrailSamplingTest {
    static SkillSession vortex(int cap, double spacing, double particleLife, double trailLife) {
        var s = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:trail","params":{"split":0},"phases":{"p":{"duration":1,"elements":[{
                  "id":"e","duration":1,"emit":{"burst":1,
                  "motion":{"shape":"RING","spread":[1,0,1],
                    "vortex":{"swirlSpeed":6,"lift":1,"baseRadius":1,"topRadius":1}},
                  "particle":{"lifetime":%s,"trail":{"maxPoints":%d,"spacing":%s,"lifetime":%s,
                    "widthOverLife":[[0,0.1],[1,0.01]],"colorOverLife":[[0,[1,0,0,1]],[1,[0,0,1,0]]]}}}
                }]}}}
                """.formatted(particleLife, cap, spacing, trailLife)));
        s.start();
        return s;
    }

    private static final double DT = .05 / 6;
    private static void firstTick(SkillSession s) {
        for (int k = 0; k < 6; k++) s.tick(k < 5 ? DT : .05 - 5 * DT);
    }

    private static void samePoints(TrailBuffer expected, TrailBuffer actual) {
        assertEquals(expected.stripCount(), actual.stripCount());
        assertEquals(expected.pointCount(), actual.pointCount());
        for (int p = 0; p < expected.pointCount(); p++) {
            assertEquals(expected.x(p), actual.x(p));
            assertEquals(expected.y(p), actual.y(p));
            assertEquals(expected.z(p), actual.z(p));
            assertEquals(expected.width(p), actual.width(p));
            assertEquals(expected.a(p), actual.a(p));
            assertEquals(expected.r(p), actual.r(p));
            assertEquals(expected.b(p), actual.b(p));
        }
    }

    @Test
    void threeNewSamplesAdvanceInOrderAcrossWrapAndCopiedSubframes() {
        for (int cap : new int[]{2, 3, 4, 32}) {
            var s = vortex(cap, .01, .6, .5);
            firstTick(s);
            var prev = RenderSnapshot.createDefault();
            var curr = RenderSnapshot.createDefault();
            var out = RenderSnapshot.createDefault();
            prev.copyFrom(s.previousSnapshot());
            curr.copyFrom(s.currentSnapshot());
            var from = prev.trails();
            var to = curr.trails();
            assertEquals(Math.min(cap, 16), from.pointCount());
            assertEquals(Math.min(cap, 19), to.pointCount());
            double lastY = from.y(from.pointCount() - 1);
            for (double t : new double[]{0, .25, 1.0 / 3, .5, 2.0 / 3, .75, 1}) {
                s.sampleBetween(prev, curr, t, out);
                var b = out.trails();
                if (t == 0) samePoints(from, b);
                if (t == 1) samePoints(to, b);
                assertTrue(b.pointCount() <= cap);
                assertTrue(b.pointCount() >= 2);
                for (int i = 1; i < b.pointCount(); i++) {
                    assertTrue(b.y(i) > b.y(i - 1), "fold or duplicate at t=" + t + ", cap=" + cap);
                }
                double y = b.y(b.pointCount() - 1);
                assertTrue(y >= lastY);
                lastY = y;
                if (cap >= 3 && t == 1.0 / 3) assertEquals(to.y(to.pointCount() - 3), y, 1e-12);
                if (t == 2.0 / 3) assertEquals(to.y(to.pointCount() - 2), y, 1e-12);
            }
            assertEquals(curr.particles().y(0), lastY, 1e-12);
        }
    }

    @Test
    void unevenInputSplitRevealsOnlyKnotsWhoseSimulationTimeHasArrived() {
        var s = vortex(32, .001, .6, .5);
        s.tick(DT);
        s.scheduleParam(DT + .25 * DT, "split", 1);
        s.tick(DT);
        var prev = s.previousSnapshot().trails();
        var curr = s.currentSnapshot().trails();
        assertEquals(prev.pointCount() + 6, curr.pointCount());
        var out = RenderSnapshot.createDefault();
        s.sample(.25, out);
        var b = out.trails();
        assertEquals(prev.pointCount() + 3, b.pointCount());
        assertEquals(curr.y(b.pointCount() - 1), b.y(b.pointCount() - 1), 1e-12);
        assertEquals(curr.a(0), b.a(0));
        assertEquals(curr.width(0), b.width(0));
    }

    @Test
    void noNewSampleAndDrainNeverRestoreOrMoveAnExpiredTail() {
        var s = vortex(32, .01, .026, .026);
        for (int i = 0; i < 4; i++) s.tick(DT);
        var prev = s.previousSnapshot().trails();
        var curr = s.currentSnapshot().trails();
        assertTrue(curr.pointCount() >= 2 && curr.pointCount() < prev.pointCount());
        var out = RenderSnapshot.createDefault();
        for (double t : new double[]{0, .25, .75, 1}) {
            s.sample(t, out);
            var b = out.trails();
            assertEquals(curr.pointCount(), b.pointCount());
            for (int p = 0; p < b.pointCount(); p++) assertEquals(curr.y(p), b.y(p));
        }
    }

    @Test
    void aCompletelyExpiredStripDoesNotBridgeToNewSamplesOfTheSameParticle() {
        var s = vortex(32, .01, .6, .004);
        s.tick(DT);
        s.tick(DT);
        var out = RenderSnapshot.createDefault();
        s.sample(.25, out);
        assertEquals(0, out.trails().pointCount()); // not even the first new knot is due yet
        s.sample(.75, out);
        assertEquals(3, out.trails().pointCount());
        assertEquals(s.currentSnapshot().trails().y(0), out.trails().y(0));
    }

    @Test
    void birthAndSkippedSpacingDoNotInventFutureRows() {
        var born = vortex(32, .01, .6, .5);
        born.tick(DT);
        var out = RenderSnapshot.createDefault();
        born.sample(0, out);
        assertEquals(0, out.trails().stripCount());
        born.sample(.25, out);
        assertEquals(2, out.trails().pointCount());
        born.sample(1.0 / 3, out);
        assertEquals(2, out.trails().pointCount());
        born.sample(1, out);
        assertEquals(4, out.trails().pointCount());

        var spaced = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:spaced","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","emit":{"burst":1,"motion":{"vel":[1,0,0]},
                  "particle":{"lifetime":1,"trail":{"spacing":0.02}}}
                }]}}}
                """));
        spaced.start();
        for (int k = 0; k < 4; k++) spaced.tick(DT);
        assertEquals(2, spaced.previousSnapshot().trails().pointCount());
        assertEquals(2, spaced.currentSnapshot().trails().pointCount());
        for (double t : new double[]{0, .25, .75, 1}) {
            spaced.sample(t, out);
            assertEquals(2, out.trails().pointCount());
            assertEquals(0, out.trails().x(0));
            assertEquals(.025, out.trails().x(1), 1e-12);
            double from = spaced.previousSnapshot().trails().a(1);
            double to = spaced.currentSnapshot().trails().a(1);
            assertEquals(from + t * (to - from), out.trails().a(1), 1e-6);
        }
    }

    @Test
    void simultaneousExpiryAndBirthNeverRestoreAgeEvictions() {
        var s = vortex(12, .01, .6, .026);
        for (int i = 0; i < 4; i++) s.tick(DT);
        var out = RenderSnapshot.createDefault();
        s.sample(0, out);
        assertEquals(10, s.previousSnapshot().trails().pointCount());
        assertEquals(9, out.trails().pointCount()); // spawn point expired before three more were added
        assertEquals(s.previousSnapshot().trails().y(1), out.trails().y(0));
    }

    @Test
    void recycledSlotCannotBridgeEpochOrPhaseVisitEvenAfterBufferGrowth() {
        var prev = new RenderSnapshot(1, 1, 1, 1, 1, 1, 1);
        var curr = new RenderSnapshot(1, 1, 1, 1, 1, 1, 1);
        var copy = new RenderSnapshot(1, 1, 1, 1, 1, 1, 1);
        var out = RenderSnapshot.createDefault();
        prev.trails().beginSnapshot(1);
        curr.trails().beginSnapshot(2);
        for (int id = 0; id < 20; id++) {
            int a = prev.trails().beginStrip(id, 1, 1, true, null);
            int b = curr.trails().beginStrip(id, id % 2 == 0 ? 2 : 1, id % 2 == 0 ? 1 : 2, true, null);
            for (int i = 1; i <= 4; i++) {
                prev.trails().appendPoint(a, -i, 0, 0, 1, 1, 1, 1, 1, i * .25);
                curr.trails().appendPoint(b, i, 0, 0, 1, 1, 1, 1, 1, 1 + i * .25);
            }
        }
        copy.copyFrom(curr);
        var interpolator = new FrameInterpolator();
        interpolator.interpolate(prev, copy, .125, out);
        assertEquals(0, out.trails().stripCount());
        interpolator.interpolate(prev, copy, .375, out);
        assertEquals(20, out.trails().stripCount());
        for (int s = 0; s < 20; s++) {
            int p = out.trails().stripStart(s);
            assertEquals(2, out.trails().stripLength(s));
            assertEquals(1, out.trails().x(p));
            assertEquals(1.5, out.trails().x(p + 1));
        }
    }

    @Test
    void heldPoseHasNoArtificialTrailMotionOrDuplicatedHead() {
        var s = vortex(8, .01, 1.5, .5);
        s.startAtPhase("p", true);
        s.holdIsolatedEnd();
        for (int i = 0; i < 120; i++) s.tick(DT);
        s.tick(.1);
        s.tick(.5);
        var out = RenderSnapshot.createDefault();
        s.sample(.25, out);
        assertEquals(8, out.trails().pointCount());
        samePoints(s.previousSnapshot().trails(), out.trails());
        samePoints(s.currentSnapshot().trails(), out.trails());
    }
}
