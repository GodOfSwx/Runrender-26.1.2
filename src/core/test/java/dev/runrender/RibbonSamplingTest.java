package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.simulation.RibbonSimulator;
import dev.runrender.presentation.RenderSnapshot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonSamplingTest {
    private static SkillSession ribbon(String offset, int maxPoints) {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ribbon","phases":{"run":{"elements":[
                  {"id":"s","duration":1,"offset":%s,"path":{"kind":"LINEAR","from":[0,0,0],"to":[120,0,0]},
                   "ribbon":{"spacing":0.01,"maxPoints":%d,"lifetime":1,"facing":"TUBE","style":"FLOW"}}
                ]}}}
                """.formatted(offset, maxPoints)));
        session.start();
        return session;
    }

    @Test
    void timedOffsetUsesEachSubsamplesClocksRatherThanTheEndOfTick() {
        var session = ribbon("""
                [0,{"mul":[60,{"add":[{"time":"LIFE"},{"time":"ELEMENT"}]}]},
                   {"mul":[60,{"add":[{"time":"PHASE"},{"time":"EFFECT"}]}]}]
                """, 32);
        session.tick(0.05);
        var r = session.currentSnapshot().ribbons();
        assertEquals(7, r.pointCount());
        for (int i = 0; i < r.pointCount(); i++) {
            assertEquals(i, r.x(i), 1e-9);
            assertEquals(i, r.y(i), 1e-9);
            assertEquals(i, r.z(i), 1e-9);
        }
    }

    @Test
    void multipleNewSamplesCannotRunAheadOfTheInterpolatedHead() {
        for (int cap : new int[]{2, 3, 4, 32}) {
            var session = ribbon("[0,0,0]", cap);
            var out = RenderSnapshot.createDefault();
            for (int tick = 1; tick <= 6; tick++) {
                session.tick(1.0 / 120);
                if (tick == 1) continue;
                for (double t : new double[]{0, 0.25, 0.5, 0.75, 1}) {
                    session.sample(t, out);
                    var r = out.ribbons();
                    assertEquals(1, r.stripCount());
                    assertEquals(tick - 1 + t, r.x(r.pointCount() - 1), 1e-9);
                    for (int i = 1; i < r.pointCount(); i++) {
                        assertTrue(r.x(i) > r.x(i - 1), "straight ribbon folded back at t=" + t);
                        assertTrue(r.dist(i) > r.dist(i - 1), "UV distance regressed at t=" + t);
                        assertTrue(r.pointSampleSeq(i) > r.pointSampleSeq(i - 1));
                    }
                }
            }
        }
    }

    @Test
    void thresholdSamplesKeepExactAgeAndCurrentTintAcrossWrapAndReuse() {
        var pool = new RibbonSimulator(8, 17);
        var out = new RibbonBuffer(8, 17);
        float[] rgba = new float[4];
        for (int visit = 1; visit <= 2; visit++) {
            pool.resetAll();
            var element = VdfJsonReader.load("""
                    {"vdf_version":2,"id":"test:cached_ribbon","phases":{"run":{"elements":[
                      {"id":"s","duration":1,"ribbon":{"spacing":0.01,"maxPoints":17,"lifetime":1,
                       "facing":"TUBE","style":"FLOW","widthOverLife":[[0,%d],[1,0.02]],
                       "colorOverLife":[[0,[0.2,0.4,0.8,1]],[1,[1,0.6,0.3,0.1]]]}}
                    ]}}}
                    """.formatted(visit)).phase("run").elements().getFirst();
            var spec = (VisualSpec.Ribbon) element.visual();
            float[] births = new float[30];
            float now = 0;
            for (int n = 0; n < births.length; n++) {
                // The first two steps share the bucket for age zero.
                float dt = n < 3 ? 1f / 1024 : 1f / 128;
                now += dt;
                births[n] = now;
                pool.advanceAges(dt);
                float tint = (n & 1) == 0 ? 0.5f : 0.75f;
                pool.pushSample(0, visit, spec, VisualSpec.MaterialSpec.WHITE, n, 0, 0, tint, tint, tint, tint);
                pool.exportTo(out);
                if (n == 0) continue;
                assertEquals(Math.min(n + 1, 17), out.pointCount());
                for (int i = 0; i < out.pointCount(); i++) {
                    int birth = n + 1 - out.pointCount() + i;
                    float age = now - births[birth];
                    assertEquals(birth, out.x(i));
                    assertEquals(age, out.ageFraction(i));
                    assertEquals((float) spec.widthOverLife().sample(age), out.width(i));
                    spec.colorOverLife().sample(age, rgba, 0);
                    assertEquals(rgba[0] * tint, out.r(i));
                    assertEquals(rgba[1] * tint, out.g(i));
                    assertEquals(rgba[2] * tint, out.b(i));
                    assertEquals(rgba[3] * tint, out.a(i));
                }
            }
        }
    }
}
