package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ParticleDampingTest {
    private static String emitter(String id, double drag, double lift, boolean trail) {
        String vortex = lift == 0 ? "" : """
                ,"vortex":{"swirlSpeed":0,"pullIn":0,"lift":%s,"baseRadius":0.7,"topRadius":0.7,"height":2}
                """.formatted(lift);
        String tail = trail ? """
                ,"trail":{"lifetime":0.3,"spacing":0.0001,"maxPoints":16}
                """ : "";
        return """
                {"id":"%s","duration":1,"emit":{
                  "burst":4,"motion":{"shape":"POINT","vel":[0,0.4,0],"drag":%s%s},
                  "particle":{"capacity":8,"lifetime":1%s}}}
                """.formatted(id, drag, vortex, tail);
    }

    @Test
    void matchesAnalyticDragAcrossChangingStepsAndOverlappingPhaseEmitters() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:mixed_drag","initial_phase":"first","phases":{
                    "first":{"duration":0.05,"elements":[%s,%s],"next":{"on":"COMPLETE","to":"second"}},
                    "second":{"duration":1,"elements":[%s]}}}
                """.formatted(emitter("a", 1.8, 0, false), emitter("b", 4.2, 0, false), emitter("c", 0, 0, false))));
        session.start();
        var a = new VerticalMotion(1.8, 0, 0);
        var b = new VerticalMotion(4.2, 0, 0);
        var c = new VerticalMotion(0, 0, 0);
        session.tick(0.05);
        a.advance(0.05);
        b.advance(0.05);
        assertEquals("second", session.currentPhaseId());
        for (double dt : new double[]{0.0, 1.0 / 120, 1.0 / 240, 0.011, 1.0 / 120}) {
            session.tick(dt);
            a.advance(dt);
            b.advance(dt);
            c.advance(dt);
            check(session, a, b, c);
        }
    }

    @Test
    void vortexUsesSeparateSingleAndTripleStepCoefficientsWithoutChangingTrail() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:mixed_vortex","phases":{
                    "phase":{"duration":1,"elements":[%s,%s]}}}
                """.formatted(emitter("single", 1.8, 1.1, false), emitter("triple", 4.2, 0.9, true))));
        session.start();
        var a = new VerticalMotion(1.8, 1.1, 1);
        var b = new VerticalMotion(4.2, 0.9, 3);
        for (double dt : new double[]{1.0 / 120, 0.019, 1.0 / 240, 1.0 / 120, 0.016}) {
            session.tick(dt);
            a.advance(dt);
            b.advance(dt);
            check(session, a, b);
            var tr = session.currentSnapshot().trails();
            assertEquals(4, tr.stripCount());
            for (int j = 0; j < tr.stripCount(); j++) {
                assertTrue(tr.stripLength(j) <= 16);
                assertEquals(b.y, tr.y(tr.stripStart(j) + tr.stripLength(j) - 1), 1e-13);
            }
        }
    }

    private static void check(SkillSession s, VerticalMotion... groups) {
        var p = s.currentSnapshot().particles();
        assertEquals(4 * groups.length, p.count());
        for (int i = 0; i < p.count(); i++) assertEquals(groups[i / 4].y, p.y(i), 1e-13, "particle " + i);
    }

    private static final class VerticalMotion {
        private final double drag, lift;
        private final int substeps;
        private double y, velocity = 0.4;

        private VerticalMotion(double drag, double lift, int substeps) {
            this.drag = drag;
            this.lift = lift;
            this.substeps = substeps;
        }

        private void advance(double dt) {
            velocity *= Math.exp(-drag * dt);
            if (substeps == 0) {
                y += velocity * dt;
                return;
            }
            double h = dt / substeps;
            for (int n = 0; n < substeps; n++) {
                double target = lift * (0.75 + 0.55 * Math.clamp(y / 2, 0, 1));
                y += (velocity + (target - velocity) * Math.min(1, 5 * h)) * h;
                double carry = Math.exp(-3 * h);
                velocity = velocity * carry + target * (1 - carry);
            }
        }
    }
}
