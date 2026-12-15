package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.CoordSpace;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.Vec3;
import dev.runrender.presentation.FrameBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.TrailBuffer;
import dev.runrender.playback.SkillSession;
import dev.runrender.playback.SignalPayload;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.TerrainSample;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class SkillPlaybackTest {
    private static final String TIMED_EFFECT = """
            {"vdf_version":2,"id":"test:timed_effect","initial_phase":"travel",
             "phases":{
               "travel":{"duration":0.6,"elements":[
                 {"id":"head","duration":0.6,"billboard":{"width":1,"height":1},
                  "path":{"kind":"LINEAR","space":"WORLD","from":[0,0,0],"to":[0,0,6]}}],
                 "transitions":[{"on":"SIGNAL","signal":"hit","to":"impact","anchor":"head"},
                                {"on":"COMPLETE","to":"miss","anchor":"head"}]},
               "impact":{"duration":0.5,"elements":[{"id":"flash","duration":0.5,"billboard":{"width":1,"height":1}}]},
               "miss":{"duration":0.5,"elements":[{"id":"fade","duration":0.5,"billboard":{"width":1,"height":1}}]}
             }}
            """;

    @Test
    void scheduledAnchorChangeRetainsSignalOrderAndReplaysWithTheSession() {
        var definition = VdfJsonReader.load(TIMED_EFFECT);
        var space = new SpaceTransform.MutableOrigin();
        space.set(0, 0, 0, 0);
        var session = SkillSession.create(definition, space);
        session.start();
        assertThrows(IllegalArgumentException.class, () -> session.scheduleAnchorChange(0, null));
        session.scheduleSignal(0.25, new SignalPayload("hit", java.util.Map.of(), new Vec3(3, 0, 0), null));
        session.scheduleAnchorChange(0.25, anchor -> anchor.anchorToWorld(8, 0, 0));
        session.tickBuffered(0.25);
        assertEquals("impact", session.currentPhaseId());
        assertEquals(8.0, session.currentSnapshot().elements().x(0));
        session.seekTo(0.2, 1.0 / 120);
        assertEquals(0.0, space.originX());
        session.seekTo(0.25, 1.0 / 120);
        assertEquals(8.0, space.originX());
        assertEquals(8.0, session.currentSnapshot().elements().x(0));
    }

    @Test
    void tickUsesTheRemainderAfterHandoffAndSamplesTheTerminalPose() {
        var definition = VdfJsonReader.load(TIMED_EFFECT);
        var single = SkillSession.create(definition);
        var split = SkillSession.create(definition);
        var terminal = new AtomicReference<Vec3>();
        single.setAnchorHandoffListener((from, to, anchor, x, y, z) -> terminal.set(new Vec3(x, y, z)));
        single.start();
        split.start();
        single.tick(0.75);
        split.tick(0.60);
        split.tick(0.15);
        assertEquals("miss", single.currentPhaseId());
        assertEquals(split.currentPhaseId(), single.currentPhaseId());
        assertEquals(0.15, single.phaseTime(), 1e-9);
        assertEquals(split.phaseTime(), single.phaseTime(), 1e-9);
        assertEquals(new Vec3(0, 0, 6), terminal.get());
    }

    @Test
    void exactBoundaryAnchorsSampleOnlyTheFinalPoseWithoutAdvancingParticlesTwice() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:handoff","phases":{"live":{"duration":1,"elements":[
                  {"id":"trail","duration":1,"ribbon":{"spacing":0.1,"maxPoints":8,"lifetime":1},
                   "emit":{"burst":2,"rate":20,"particle":{"capacity":16,"lifetime":1,"space":"WORLD"}}},
                  {"id":"pulse","delay":0.05,"duration":0.5,
                   "emit":{"burst":3,"particle":{"capacity":8,"lifetime":1,"space":"WORLD"}}}
                ]}}}
                """));
        session.start();
        var forward = new Vec3(0, 0, 1);
        session.scheduleAnchor(0.05, new Vec3(3, 0, 0), forward);
        session.scheduleAnchor(0.05, new Vec3(9, 0, 0), forward);
        session.tick(0.05);
        var frame = session.currentSnapshot();
        assertEquals(1, session.tickCount());
        assertEquals(0, session.previousSnapshot().elements().x(0));
        assertEquals(9, frame.elements().x(0));
        assertEquals(2, frame.ribbons().pointCount());
        assertEquals(0, frame.ribbons().x(0));
        assertEquals(9, frame.ribbons().x(1));
        assertEquals(6, frame.particles().count()); // 2 initial, 1 from rate, 3 delayed
        for (int i = 0; i < 6; i++) assertEquals(0, frame.particles().x(i));
        session.tick(0.05);
        assertEquals(2, frame.ribbons().pointCount());
        assertEquals(7, frame.particles().count());
        for (int i = 0; i < 6; i++) assertEquals(0, frame.particles().x(i));
        assertEquals(9, frame.particles().x(6));
    }

    @Test
    void transitionAtTheAnchorBoundaryAlreadyPublishesItsNewPhase() {
        class CountingSpace implements SpaceTransform {
            int samples;
            @Override public void resolvePoint(CoordSpace space, double[] point, int offset) { samples++; }
            @Override public void resolveVector(CoordSpace space, double[] vector, int offset) {}
            @Override public void resolveBasis(CoordSpace space, double[] basis, int offset) {}
        }
        for (boolean hit : new boolean[]{false, true}) {
            var space = new CountingSpace();
            var session = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT), space);
            session.start();
            session.scheduleAnchor(0.6, Vec3.ZERO, new Vec3(0, 0, 1));
            if (hit) session.scheduleSignal(0.6, SignalPayload.of("hit"));
            session.tick(0.6);
            assertEquals(hit ? "impact" : "miss", session.currentPhaseId());
            assertEquals(3, space.samples); // initial, terminal, then the new phase exactly once
        }
    }

    @Test
    void scheduledHitWinsAtThePhaseBoundaryAndAnchorsTheImpact() {
        var session = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT));
        session.start();
        session.scheduleSignal(0.60, SignalPayload.of("hit", new Vec3(8, 9, 10)));
        session.tick(0.75);
        assertEquals("impact", session.currentPhaseId());
        assertEquals(0.15, session.phaseTime(), 1e-9);
        assertImpactPosition(session);
    }

    @Test
    void seekReplaysAnEarlySignalAndRestoresTheOriginalAnchorBeforeIt() {
        var session = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT));
        session.start();
        session.tick(0.25);
        assertTrue(session.signal(SignalPayload.of("hit", new Vec3(8, 9, 10))));
        session.tick(0.10);
        assertImpactPosition(session);
        session.seekTo(0.20, 0.05);
        assertEquals("travel", session.currentPhaseId());
        assertEquals(2.0, session.currentSnapshot().elements().z(0), 1e-9);
        session.seekTo(0.35, 0.05);
        assertEquals("impact", session.currentPhaseId());
        assertEquals(0.10, session.phaseTime(), 1e-9);
        assertImpactPosition(session);
    }

    @Test
    void phaseScrubUsesRecordedExitAndKeepsBothEndpointsInTheCurrentVisit() {
        var session = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT));
        session.start();
        double hitTime = 0.2500005;
        session.scheduleSignal(hitTime, SignalPayload.of("hit", new Vec3(8, 9, 10)));
        assertEquals(hitTime, session.phaseTimelineDuration(), 1e-10);
        session.seekTo(session.effectTimeAtPhaseFraction(1.0), 0.05);
        assertEquals("travel", session.currentPhaseId());
        session.tick(0.05);
        session.seekTo(session.effectTimeAtPhaseFraction(0.0), 0.05);
        assertEquals("impact", session.currentPhaseId());
        assertEquals(0.0, session.phaseTime(), 1e-9);
        assertImpactPosition(session);
        session.seekTo(session.effectTimeAtPhaseFraction(1.0), 0.05);
        assertEquals(SkillSession.State.RUNNING, session.state());
        assertEquals(0.5, session.phaseTime(), 1e-8);
    }

    @Test
    void isolatedLoopScrubsTheCurrentIteration() {
        var session = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT));
        session.startAtPhase("impact", true);
        session.setLoopIsolatedPhase(true);
        session.tick(1.15);
        session.seekTo(session.effectTimeAtPhaseFraction(0.5), 0.05);
        assertEquals(3, session.phaseVisit());
        assertEquals(1.25, session.effectTime(), 1e-9);
        assertEquals(0.25, session.phaseTime(), 1e-9);
    }

    @Test
    void reloadKeepsLocalPhaseTimeWhenAnEarlierPhaseChangesDuration() {
        var original = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT));
        original.start();
        original.tick(0.8);
        original.setPaused(true);
        var edited = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT.replace("0.6", "1.2")));
        assertTrue(edited.restorePreviewFrom(original, 0.05));
        assertEquals("miss", edited.currentPhaseId());
        assertEquals(0.2, edited.phaseTime(), 1e-8);
        assertEquals(1.4, edited.effectTime(), 1e-8);
        assertEquals(SkillSession.State.PAUSED, edited.state());

        var renamed = SkillSession.create(VdfJsonReader.load(TIMED_EFFECT.replace("miss", "fadeOut")));
        assertFalse(renamed.restorePreviewFrom(original, 0.05));
        assertEquals("miss", original.currentPhaseId());
        assertEquals(0.2, original.phaseTime(), 1e-8);
    }

    private static void assertImpactPosition(SkillSession session) {
        var frame = session.currentSnapshot().elements();
        assertEquals(8.0, frame.x(0), 1e-9);
        assertEquals(9.0, frame.y(0), 1e-9);
        assertEquals(10.0, frame.z(0), 1e-9);
    }

    private static String loadResource(String path) throws IOException {
        try (InputStream in = SkillPlaybackTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void multiPhaseSignalAndCompleteTransitionsPerformAnchorHandoffAndDrainSmoothly() throws IOException {
        SkillDefinition def = VdfJsonReader.load(loadResource("/vdf/multi_phase_skill.vdf.json"));
        SpaceTransform.MutableOrigin origin = new SpaceTransform.MutableOrigin();
        origin.set(10.0, 20.0, 30.0, 0.0);

        SkillSession session = SkillSession.create(def, origin);
        AtomicReference<String> handoffLog = new AtomicReference<>();
        AtomicBoolean handedOff = new AtomicBoolean(false);
        session.setAnchorHandoffListener((from, to, anchor, wx, wy, wz) -> {
            handedOff.set(true);
            handoffLog.set(from + "->" + to + "@" + anchor);
            origin.setOriginOnly(wx, wy, wz);
        });

        assertEquals(SkillSession.State.CREATED, session.state());
        session.start();
        assertEquals(SkillSession.State.RUNNING, session.state());
        assertEquals("charge", session.currentPhaseId());

        // Step ticks while active channels run, verify multi-channel interpolation
        RenderSnapshot midInterp = RenderSnapshot.createDefault();
        for (int i = 0; i < 6; i++) {
            session.tick(0.05);
            session.sample(0.5, midInterp);
        }
        assertTrue(midInterp.elements().active(0));
        assertTrue(midInterp.particles().count() > 0);

        assertTrue(session.signal("release"));
        assertTrue(handedOff.get());
        assertEquals("charge->release@orb", handoffLog.get());
        assertEquals("release", session.currentPhaseId());
        assertEquals(2, session.phaseVisit());

        // Advance into release and verify trailing charge particles & ribbons interpolate smoothly
        for (int i = 0; i < 5; i++) {
            session.tick(0.05);
            session.sample(0.5, midInterp);
        }
        assertTrue(session.currentSnapshot().elements().active(0));
        assertTrue(midInterp.ribbons().stripCount() >= 1);
        assertTrue(origin.originZ() > 30.0);

        // Interpolate cleanly across sub-tick at impact phase too
        RenderSnapshot interp = RenderSnapshot.createDefault();
        for (int i = 0; i < 6; i++) {
            session.tick(0.05);
            session.sample(0.5, interp);
        }
        assertEquals("impact", session.currentPhaseId());
        assertTrue(interp.volumes().count() >= 1);

        // Step until impact phase arrives naturally, then finish trailing drain
        for (int i = 0; i < 60 && session.state() == SkillSession.State.RUNNING; i++) {
            session.tick(0.05);
        }
        assertEquals(SkillSession.State.COMPLETED, session.state());
    }

    @Test
    void phaseIsolationLocksSelectedPhaseAndSupportsLoopingAndSeek() throws IOException {
        SkillDefinition def = VdfJsonReader.load(loadResource("/vdf/multi_phase_skill.vdf.json"));
        SkillSession locked = SkillSession.createAtPhase(def, SpaceTransform.IDENTITY, "release", true);
        locked.setLoopIsolatedPhase(true);

        assertTrue(locked.isPhaseLocked());
        assertEquals("release", locked.currentPhaseId());
        assertFalse(locked.signal("any"));

        for (int i = 0; i < 25; i++) {
            locked.tick(0.05);
        }
        assertEquals("release", locked.currentPhaseId());
        assertEquals(SkillSession.State.RUNNING, locked.state());
        assertTrue(locked.phaseVisit() >= 2, "Looped isolated phase should advance phaseVisit on rewind");

        // Pause freezes simulation
        double beforePause = locked.effectTime();
        locked.setPaused(true);
        locked.tick(0.1);
        assertEquals(beforePause, locked.effectTime(), 1e-9);
        locked.setPaused(false);

        // Deterministic seek
        locked.setLoopIsolatedPhase(false);
        locked.seekTo(0.25, 0.05);
        assertEquals("release", locked.currentPhaseId());
        assertEquals(0.25, locked.phaseTime(), 1e-6);

        locked.stop();
        assertEquals(SkillSession.State.COMPLETED, locked.state());
    }

    @Test
    void failingExpressionIsContainedIntoFailedStateWithoutUncaughtThrow() throws IOException {
        SkillDefinition def = VdfJsonReader.load(loadResource("/vdf/failing_expr.vdf.json"));
        SkillSession session = SkillSession.create(def);
        session.start();

        for (int i = 0; i < 20 && session.state() == SkillSession.State.RUNNING; i++) {
            session.tick(0.05);
        }

        assertEquals(SkillSession.State.FAILED, session.state());
        assertNotNull(session.failure());
        assertEquals("EVAL_DIV_ZERO", session.failure().code());
        assertEquals(0, session.currentSnapshot().elements().count());
    }

    @Test
    void ribbonAndParticleTrailsAccumulateAndFadeOutAcrossPhaseEnd() throws IOException {
        SkillDefinition def = VdfJsonReader.load(loadResource("/vdf/ribbon_trail.vdf.json"));
        SkillSession session = SkillSession.create(def);
        session.start();

        for (int i = 0; i < 16; i++) {
            session.tick(0.05);
        }
        assertTrue(session.currentSnapshot().ribbons().stripCount() >= 1);
        assertTrue(session.currentSnapshot().particles().count() > 0);
        assertTrue(session.currentSnapshot().trails().stripCount() > 0);

        // Finish emitter duration and verify smooth trailing drain before COMPLETED
        for (int i = 0; i < 15; i++) {
            session.tick(0.05);
        }
        assertEquals(SkillSession.State.RUNNING, session.state());
        assertTrue(session.isTrailingDrain());
        assertEquals(FrameBuffer.KIND_NONE, session.currentSnapshot().elements().count());

        for (int i = 0; i < 40 && session.state() == SkillSession.State.RUNNING; i++) {
            session.tick(0.05);
        }
        assertEquals(SkillSession.State.COMPLETED, session.state());
    }

    @Test
    void elementOffsetUsesPathSpaceWhileBasisUsesOrientationSpace() {
        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:offset_path_space",
                  "phases": {
                    "cast": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "ring",
                          "duration": 1.0,
                          "path": { "kind": "POINT", "space": "LOCAL" },
                          "offset": [0.0, 0.45, 0.0],
                          "orientationSpace": "WORLD",
                          "plane": { "width": 1.0, "height": 1.0 }
                        },
                        {
                          "id": "grounded_ring",
                          "duration": 1.0,
                          "path": { "kind": "POINT", "space": "LOCAL" },
                          "offset": [0.0, 0.45, 0.0],
                          "orientationSpace": "WORLD",
                          "ground": { "stepUp": 2.0, "maxDrop": 4.0 },
                          "plane": { "width": 1.0, "height": 1.0 }
                        }
                      ]
                    }
                  }
                }
                """);

        // LOCAL rotates +Y by 45 degrees toward +X (yaw=90°, pitched forward); WORLD leaves vectors/basis identity.
        double c = Math.cos(Math.PI / 4.0);
        double s = Math.sin(Math.PI / 4.0);
        SpaceTransform pitchedLocalWorldBasis = new SpaceTransform() {
            private void rotateVector(double[] v, int off) {
                double x = v[off], y = v[off + 1];
                v[off] = x * c + y * s;
                v[off + 1] = -x * s + y * c;
            }

            @Override public void resolvePoint(CoordSpace space, double[] posInOut, int offset) {
                if (space == CoordSpace.LOCAL) rotateVector(posInOut, offset);
            }

            @Override public void resolveVector(CoordSpace space, double[] vecInOut, int offset) {
                if (space == CoordSpace.LOCAL) rotateVector(vecInOut, offset);
            }

            @Override public void resolveBasis(CoordSpace space, double[] basisInOut, int offset) {
                if (space == CoordSpace.LOCAL) {
                    rotateVector(basisInOut, offset);
                    rotateVector(basisInOut, offset + 3);
                    rotateVector(basisInOut, offset + 6);
                }
            }

            @Override public boolean sampleTerrain(double worldX, double refY, double worldZ,
                                                 double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = 1.0;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, pitchedLocalWorldBasis);
        session.start();
        session.tick(0.05);

        FrameBuffer fb = session.currentSnapshot().elements();
        assertEquals(2, fb.count());
        assertEquals(0.45 * s, fb.x(0), 1e-9, "LOCAL offset must tilt with path.space");
        assertEquals(0.45 * c, fb.y(0), 1e-9);
        assertEquals(0.0, fb.z(0), 1e-9);
        // WORLD orientationSpace keeps identity basis (+Y up)
        assertEquals(1.0, fb.basisAt(0, 4), 1e-9);
        assertEquals(0.0, fb.basisAt(0, 3), 1e-9);

        // Ground-follow branch calls resolveWorldPointWithOffset: XZ offset tilts with path.space (LOCAL) before Y snaps to surfaceY + default offsetY (0.02)
        assertEquals(0.45 * s, fb.x(1), 1e-9, "Ground-follow offset must tilt with path.space");
        assertEquals(1.02, fb.y(1), 1e-9);
        assertEquals(1.0, fb.basisAt(1, 4), 1e-9);
    }

    @Test
    void ribbonAndParticleTrailRingBuffersWrapCleanlyWhenCapSmallerThanPoolMax() {
        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:ring_buffer_wrap",
                  "phases": {
                    "run": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "ribbon_long",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "space": "WORLD", "from": [20, 5, 1], "to": [20, 5, 11] },
                          "ribbon": { "maxPoints": 24, "spacing": 0.05, "lifetime": 2.0 }
                        },
                        {
                          "id": "ribbon_short",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "space": "WORLD", "from": [10, 5, 1], "to": [10, 5, 21] },
                          "ribbon": { "maxPoints": 4, "spacing": 0.05, "lifetime": 2.0 }
                        },
                        {
                          "id": "trail_long",
                          "duration": 1.0,
                          "path": { "kind": "POINT", "space": "WORLD", "at": [20, 5, 1] },
                          "emit": {
                            "burst": 1,
                            "rate": 0,
                            "motion": { "shape": "POINT", "vel": [0, 0, 10], "seed": 1 },
                            "particle": {
                              "capacity": 4,
                              "lifetime": 2.0,
                              "trail": { "maxPoints": 24, "spacing": 0.05, "lifetime": 2.0 }
                            }
                          }
                        },
                        {
                          "id": "trail_short",
                          "duration": 1.0,
                          "path": { "kind": "POINT", "space": "WORLD", "at": [10, 5, 1] },
                          "emit": {
                            "burst": 1,
                            "rate": 0,
                            "motion": { "shape": "POINT", "vel": [0, 0, 10], "seed": 2 },
                            "particle": {
                              "capacity": 4,
                              "lifetime": 2.0,
                              "trail": { "maxPoints": 4, "spacing": 0.05, "lifetime": 2.0 }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """);

        SkillSession session = SkillSession.create(def);
        session.start();
        for (int i = 0; i < 10; i++) {
            session.tick(0.05);
        }

        RibbonBuffer rb = session.currentSnapshot().ribbons();
        boolean sawShortRibbon = false;
        for (int s = 0; s < rb.stripCount(); s++) {
            if (rb.elementSlot(s) == 1) {
                sawShortRibbon = true;
                int len = rb.stripLength(s);
                assertEquals(4, len);
                int start = rb.stripStart(s);
                double prevZ = Double.NEGATIVE_INFINITY;
                for (int k = 0; k < len; k++) {
                    int p = start + k;
                    assertEquals(10.0, rb.x(p), 1e-6);
                    assertEquals(5.0, rb.y(p), 1e-6);
                    assertTrue(rb.z(p) > 1.0 && rb.z(p) > prevZ,
                            "Ribbon ring buffer must stay monotonic without reading uninitialized slots");
                    prevZ = rb.z(p);
                }
            }
        }
        assertTrue(sawShortRibbon);

        TrailBuffer tb = session.currentSnapshot().trails();
        boolean sawShortTrail = false;
        for (int s = 0; s < tb.stripCount(); s++) {
            int start = tb.stripStart(s);
            int len = tb.stripLength(s);
            if (Math.abs(tb.x(start) - 10.0) < 1e-6) {
                sawShortTrail = true;
                assertEquals(4, len);
                double prevZ = Double.NEGATIVE_INFINITY;
                for (int k = 0; k < len; k++) {
                    int p = start + k;
                    assertEquals(10.0, tb.x(p), 1e-6);
                    assertEquals(5.0, tb.y(p), 1e-6);
                    assertTrue(tb.z(p) > 1.0 && tb.z(p) > prevZ,
                            "Particle trail ring buffer must stay monotonic without reading uninitialized slots");
                    prevZ = tb.z(p);
                }
            }
        }
        assertTrue(sawShortTrail);
    }

    @Test
    void phaseTransitionClearsGroundAnchorYAndEmitterPastElement64StillSpawns() {
        StringBuilder secondPhaseElements = new StringBuilder();
        secondPhaseElements.append("""
                {
                  "id": "p2_ground",
                  "duration": 1.0,
                  "path": { "kind": "POINT", "space": "WORLD", "at": [0, 2, 0] },
                  "ground": { "stepUp": 2.0, "maxDrop": 4.0, "offsetY": 0.0 },
                  "plane": { "width": 1.0, "height": 1.0 }
                }
                """);
        for (int i = 1; i < 65; i++) {
            secondPhaseElements.append("""
                    ,{
                      "id": "pad_%d",
                      "duration": 1.0,
                      "plane": { "width": 0.2, "height": 0.2 }
                    }
                    """.formatted(i));
        }
        secondPhaseElements.append("""
                ,{
                  "id": "late_emitter",
                  "duration": 1.0,
                  "emit": {
                    "burst": 3,
                    "rate": 0,
                    "motion": { "shape": "POINT", "vel": [0, 1, 0], "seed": 5 },
                    "particle": { "capacity": 8, "lifetime": 1.0 }
                  }
                }
                """);

        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:phase_anchor_and_late_emitter",
                  "initial_phase": "p1",
                  "phases": {
                    "p1": {
                      "duration": 0.2,
                      "elements": [{
                        "id": "p1_ground",
                        "duration": 0.2,
                        "path": { "kind": "POINT", "space": "WORLD", "at": [0, 20, 0] },
                        "ground": { "stepUp": 2.0, "maxDrop": 4.0, "offsetY": 0.0 },
                        "plane": { "width": 1.0, "height": 1.0 }
                      }],
                      "transitions": [{ "on": "COMPLETE", "to": "p2" }]
                    },
                    "p2": {
                      "duration": 1.0,
                      "elements": [%s]
                    }
                  }
                }
                """.formatted(secondPhaseElements));

        double[] lastRefY = { Double.NaN };
        SpaceTransform probe = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace space, double[] posInOut, int offset) {}
            @Override public void resolveVector(CoordSpace space, double[] vecInOut, int offset) {}
            @Override public void resolveBasis(CoordSpace space, double[] basisInOut, int offset) {}
            @Override public boolean sampleTerrain(double worldX, double refY, double worldZ,
                                                 double stepUp, double maxDrop, TerrainSample out) {
                lastRefY[0] = refY;
                out.found = true;
                out.surfaceY = refY;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, probe);
        session.start();
        session.tick(0.05);
        assertEquals(20.0, lastRefY[0], 1e-6);

        // Advance past p1 (0.2s) into p2
        for (int i = 0; i < 4; i++) {
            session.tick(0.05);
        }
        assertEquals("p2", session.currentPhaseId());
        assertEquals(2.0, lastRefY[0], 1e-6, "p2 ground probe must not inherit p1's stale anchorY");
        assertEquals(3, session.currentSnapshot().particles().count(),
                "Emitter at element index >= 64 must still emit particles");
    }

    @Test
    void bufferedStepsMatchStableSnapshotsThroughSignalsBoundariesAndSeek() {
        var definition = VdfJsonReader.load(TIMED_EFFECT);
        for (boolean hit : new boolean[]{false, true}) {
            var stable = SkillSession.create(definition);
            var buffered = SkillSession.create(definition);
            stable.start();
            buffered.start();
            if (hit) {
                stable.scheduleSignal(0.35, SignalPayload.of("hit"));
                buffered.scheduleSignal(0.35, SignalPayload.of("hit"));
            }
            var stableCurrent = stable.currentSnapshot();
            var stablePrevious = stable.previousSnapshot();
            var first = buffered.currentSnapshot();
            var expected = stable.newRenderSnapshot();
            var actual = buffered.newRenderSnapshot();
            for (double dt : new double[]{0.1, 0, 0.1, 0.2, 0.2, 0.1, 0.5}) {
                stable.tick(dt);
                buffered.tickBuffered(dt);
                if (stable.tickCount() == 1) assertSame(first, buffered.previousSnapshot());
                assertSame(stableCurrent, stable.currentSnapshot());
                assertSame(stablePrevious, stable.previousSnapshot());
                assertEquals(stable.state(), buffered.state());
                assertEquals(stable.currentPhaseId(), buffered.currentPhaseId());
                assertSamePose(stable.previousSnapshot(), buffered.previousSnapshot());
                assertSamePose(stable.currentSnapshot(), buffered.currentSnapshot());
                stable.sample(0.5, expected);
                buffered.sample(0.5, actual);
                assertSamePose(expected, actual);
            }
            stable.seekTo(0.25, 0.05);
            buffered.seekTo(0.25, 0.05);
            stable.tick(0.05);
            buffered.tickBuffered(0.05);
            assertSamePose(stable.previousSnapshot(), buffered.previousSnapshot());
            assertSamePose(stable.currentSnapshot(), buffered.currentSnapshot());
        }
    }

    private static void assertSamePose(RenderSnapshot expected, RenderSnapshot actual) {
        var a = expected.elements();
        var b = actual.elements();
        assertEquals(a.phaseId(), b.phaseId());
        assertEquals(a.phaseVisit(), b.phaseVisit());
        assertEquals(a.effectTime(), b.effectTime());
        assertEquals(a.phaseTime(), b.phaseTime());
        assertEquals(a.count(), b.count());
        for (int i = 0; i < a.count(); i++) {
            assertEquals(a.id(i), b.id(i));
            assertEquals(a.z(i), b.z(i));
            assertEquals(a.age(i), b.age(i));
        }
    }
}
