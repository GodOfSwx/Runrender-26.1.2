package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.EmitterSpec;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.TrailBuffer;
import dev.runrender.simulation.ParticleSimulator;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ParticleTrailPoolTest {
    private static final double STEP = 1.0 / 128;

    private static String linearTrail(int cap) {
        return """
                {"id":"ring_%d","duration":1,"emit":{"burst":1,"motion":{"vel":[1,0,0]},
                  "particle":{"capacity":1,"lifetime":%s,"trail":{
                    "maxPoints":%d,"spacing":0.001,"lifetime":%s,"widthOverLife":[[0,1],[1,2]]}}}}
                """.formatted(cap, 57 * STEP, cap, 16 * STEP);
    }

    @Test
    void differentCapsShareOneStrideAcrossWrapExpiryAndDrain() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:mixed_rings","phases":{"p":{"duration":1,
                  "elements":[%s,%s,%s]}}}
                """.formatted(linearTrail(2), linearTrail(5), linearTrail(18))));
        int[] caps = {2, 5, 18};
        session.start();
        for (int now = 1; now <= 74; now++) {
            session.tick(STEP);
            var trails = session.currentSnapshot().trails();
            int visible = 0;
            // The particle dies before moving on step 57. A knot at exactly its lifetime survives.
            int last = Math.min(now, 56);
            for (int cap : caps) {
                int first = Math.max(0, Math.max(now - 16, last - cap + 1));
                if (first >= last) continue;
                int strip = visible++;
                assertEquals(last - first + 1, trails.stripLength(strip));
                for (int birth = first; birth <= last; birth++) {
                    int p = trails.stripStart(strip) + birth - first;
                    assertEquals(birth * STEP, trails.x(p));
                    assertEquals(1.0f + (now - birth) / 16.0f, trails.width(p));
                }
            }
            assertEquals(visible, trails.stripCount());
        }
    }

    private static EmitterSpec.Spec emitter(double width, double red) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:trail_style","phases":{"p":{"duration":1,"elements":[{
                    "id":"e","emit":{"burst":1,"motion":{"vel":[1,0,0]},
                    "particle":{"capacity":1,"lifetime":1,"trail":{
                        "maxPoints":18,"spacing":0.0001,"lifetime":0.75,
                        "widthOverLife":[[0,%s],[0.123,0.225],[1,0.003]],
                        "colorOverLife":[[0,[%s,0.1,0.8,0.85]],[1,[0,0.9,0.2,0.25]]]}}}
                }]}}}
                """.formatted(width, red)).phase("p").elements().getFirst().emitter();
    }

    static ParticleSimulator groupedTrails() {
        var pool = new ParticleSimulator(32, 18);
        addPair(pool, 1, emitter(0.312, 0.45));
        addPair(pool, 2, emitter(0.743, 0.88));
        return pool;
    }

    private static void addPair(ParticleSimulator pool, int visit, EmitterSpec.Spec spec) {
        pool.beginTick(visit, 0);
        for (int j = 0; j < 2; j++) {
            float tint = j == 0 ? 0.67f : 0.43f;
            pool.emitForElement(j, visit, spec, VisualSpec.MaterialSpec.WHITE,
                    0, 0, 0, j == 0 ? 0.531f : 1.12f, tint, tint, tint, tint, 0, 0, SpaceTransform.IDENTITY);
        }
    }

    @Test
    void sharedCurvesPreserveExactAgeSpecTintAndScaleAcrossVisits() {
        var pool = new ParticleSimulator(32, 18);
        var a = emitter(0.312, 0.45);
        var b = emitter(0.743, 0.88);
        var particles = new ParticleBuffer(32, 32);
        var trails = new TrailBuffer(4, 72);
        float[] rgba = new float[4];
        for (int run = 0; run < 2; run++) {
            pool.resetAll();
            addPair(pool, 1, a);
            addPair(pool, 2, b);
            // The first two fractional steps share a 120 Hz bucket with the fresh knot.
            double[] steps = {1.0 / 512, 1.0 / 1024, STEP, 0.0, 0.03125, 0.0625};
            double[] births = new double[steps.length + 1];
            int knots = 1;
            double now = 0;
            for (double dt : steps) {
                pool.beginTick(2, dt);
                now += dt;
                if (dt > 0) births[knots++] = now;
                pool.exportTo(particles, trails);
                assertEquals(4, trails.stripCount());
                for (int s = 0; s < 4; s++) {
                    var trail = (s < 2 ? a : b).trail();
                    float tint = (s & 1) == 0 ? 0.67f : 0.43f;
                    float scale = (s & 1) == 0 ? 0.531f : 1.12f;
                    assertEquals(s / 2 + 1, trails.stripPhaseVisit(s));
                    assertEquals(knots, trails.stripLength(s));
                    for (int i = 0; i < knots; i++) {
                        int p = trails.stripStart(s) + i;
                        double f = (now - births[i]) / trail.lifetime();
                        trail.colorOverLife().sample(f, rgba, 0);
                        assertEquals((float) (trail.widthOverLife().sample(f) * scale), trails.width(p));
                        assertEquals(rgba[0] * tint, trails.r(p));
                        assertEquals(rgba[1] * tint, trails.g(p));
                        assertEquals(rgba[2] * tint, trails.b(p));
                        assertEquals((float) (rgba[3] * tint * (1.0 - f * 0.25)), trails.a(p));
                    }
                }
            }
        }
    }
}
