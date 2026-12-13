package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SkillSimulator;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class EmitterWindowTest {
    private static SkillDefinition emitter(double delay, double duration, int burst, double rate) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:window","phases":{"p":{"duration":2,"elements":[{
                  "id":"e","delay":%s,"duration":%s,"emit":{"burst":%d,"rate":%s,
                  "particle":{"capacity":256,"lifetime":1.5}}}]}}}
                """.formatted(delay, duration, burst, rate));
    }

    private static SkillSession play(SkillDefinition definition) {
        var session = SkillSession.create(definition);
        session.start();
        return session;
    }

    private static int count(SkillSession session) {
        assertNotEquals(SkillSession.State.FAILED, session.state());
        return session.currentSnapshot().particles().count();
    }

    private static void gameTick(SkillSession session) {
        double dt = .05 / 6;
        for (int i = 0; i < 6; i++) session.tick(i == 5 ? .05 - 5 * dt : dt);
    }

    @Test
    void delayShiftsTheRateWindowWithoutCreditingTimeBeforeIt() {
        for (double delay : new double[]{0, .05, .10, .013}) {
            var def = emitter(delay, .05, 0, 245);
            var live = play(def);
            var coarse = play(def);
            for (int i = 0; i < 4; i++) {
                gameTick(live);
                coarse.tick(.05);
            }
            assertEquals(12, count(live), "120 Hz, delay=" + delay);
            assertEquals(12, count(coarse), "20 Hz, delay=" + delay);
            live.seekTo(.2, .05 / 6);
            assertEquals(12, count(live), "seek, delay=" + delay);
        }
    }

    @Test
    void integerBoundariesDoNotLoseTheLastParticleOrRoundUpRealFractions() {
        for (double rate : new double[]{1, 5, 24, 35, 120, 119.9999}) {
            var live = play(emitter(0, 1, 0, rate));
            for (int i = 0; i < 22; i++) gameTick(live);
            assertEquals((int) rate, count(live), "rate=" + rate);
        }
    }

    @Test
    void nearIntegerToleranceDoesNotAddCreditEveryStep() {
        var session = play(emitter(0, 1, 0, 99.9999999925));
        for (int i = 0; i < 100; i++) session.tick(.01);
        assertEquals(99, count(session));
    }

    @Test
    void burstAtStartButNoRateAtZeroElapsedTimeOrRefresh() {
        var immediate = play(emitter(0, .02, 3, 200));
        assertEquals(3, count(immediate));
        immediate.refreshSnapshot();
        immediate.tick(0);
        assertEquals(3, count(immediate));
        var delayed = play(emitter(.05, .02, 3, 200));
        delayed.tick(.05);
        delayed.refreshSnapshot();
        assertEquals(3, count(delayed));
        delayed.tick(.02);
        assertEquals(7, count(delayed));
        delayed.tick(.05);
        assertEquals(7, count(delayed));
    }

    @Test
    void crossingBothEdgesSamplesEndClocksWithoutResurrectingVisualsOrAnchors() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:short","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","delay":0.010,"duration":0.005,
                  "path":{"kind":"LINEAR","from":[0,0,0],"to":[2,0,0]},
                  "offset":[{"time":"LIFE"},{"time":"ELEMENT"},{"add":[{"time":"PHASE"},{"time":"EFFECT"}]}],
                  "ribbon":{"maxPoints":8},"emit":{"burst":3,"rate":{"mul":[200,{"time":"LIFE"}]},
                  "particle":{"lifetime":1}}}]}}}
                """);
        var session = play(def);
        gameTick(session);
        assertEquals(4, count(session));
        session.refreshSnapshot();
        session.tick(.05);
        assertEquals(4, count(session));
        session.seekTo(.05, .05 / 6);
        assertEquals(4, count(session));

        var sim = new SkillSimulator(def, SpaceTransform.IDENTITY);
        var out = RenderSnapshot.createDefault();
        sim.stepPhaseTick(def.phase("p"), 2, .05, .25, .05, new String[0], new double[0], 0, out);
        assertFalse(out.elements().active(0));
        assertFalse(sim.readAnchor("e", new double[3]));
        assertEquals(0, out.ribbons().pointCount());
        assertEquals(4, out.particles().count());
        assertEquals(3, out.particles().x(0), 1e-12);
        assertEquals(.005, out.particles().y(0), 1e-12);
        assertEquals(.230, out.particles().z(0), 1e-12);
    }

    @Test
    void missedWindowHonorsMissingGroundAndPhaseEndDrainsWithoutRespawning() {
        var session = play(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:drain","phases":{"p":{"duration":0.05,"elements":[
                  {"id":"hidden","delay":0.010,"duration":0.005,"ground":{"whenMissing":"HIDE"},
                   "emit":{"burst":7,"particle":{"lifetime":1}}},
                  {"id":"shown","delay":0.010,"duration":0.005,
                   "emit":{"burst":3,"particle":{"lifetime":0.1}}}]}}}
                """));
        session.tick(.05);
        assertTrue(session.isTrailingDrain());
        assertEquals(3, count(session));
        session.tick(.05);
        assertEquals(3, count(session));
        session.tick(.1);
        assertEquals(SkillSession.State.COMPLETED, session.state());
    }

    @Test
    void phaseChangeResetsBurstAndFractionalCarryEvenWithinOneTick() {
        var session = play(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:split","phases":{
                  "p":{"duration":0.05,"next":{"on":"COMPLETE","to":"q"},"elements":[
                    {"id":"e","delay":0.044,"duration":0.02,
                     "emit":{"burst":1,"rate":100,"particle":{"lifetime":1}}}]},
                  "q":{"duration":1,"elements":[{"id":"e","delay":0.01,"duration":0.005,
                     "emit":{"burst":2,"rate":100,"particle":{"lifetime":1}}}]}}}
                """));
        session.tick(.1);
        assertEquals("q", session.currentPhaseId());
        assertEquals(3, count(session)); // .6 and .5 are on different visits; neither reaches 1
        session.seekTo(.1, .05 / 6);
        assertEquals(3, count(session));
    }

    @Test
    void saturationConsumesExcessAndKeepsOnlyFractionalCarry() {
        var session = play(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:cap","params":{"rate":{"default":0,"max":1e11}},"phases":{"p":{"duration":1,"elements":[{
                  "id":"e","duration":1,"emit":{"rate":{"param":"rate"},"particle":{"capacity":2,"lifetime":1}}}]}}}
                """));
        session.setParam("rate", 50_000_000_005.0);
        session.tick(.05);
        assertEquals(2, count(session));
        session.setParam("rate", 15);
        session.tick(.05);
        assertEquals(3, count(session)); // carried .25 plus .75, not a backlog of whole births
    }

    private static SkillDefinition delayedWindow(double rate, int duration, int phaseDuration, String transitions) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:late","phases":{
                  "p":{"duration":%d,"transitions":[%s],"elements":[{
                    "id":"e","delay":25,"duration":%d,"emit":{"burst":3,"rate":%s,
                    "motion":{"shape":"BOX","spread":[1,2,3],"seed":71},
                    "particle":{"capacity":256,"lifetime":2}}}]},
                  "q":{"duration":1,"elements":[{"id":"marker","duration":1}]}}}
                """.formatted(phaseDuration, transitions, duration, rate));
    }

    @Test
    void automaticEndClosesTheFinalRateIntervalWithoutChangingTheClockOrRandomOrder() {
        var def = delayedWindow(120, 1, 26, "");
        var live = play(def);
        var coarse = play(def);
        double elapsed = 0.0;
        for (int i = 0; i < 520; i++) {
            gameTick(live);
            coarse.tick(.05);
            for (int k = 0; k < 6; k++) elapsed += k == 5 ? .05 - 5 * (.05 / 6) : .05 / 6;
        }
        assertTrue(live.isTrailingDrain());
        assertEquals(elapsed, live.effectTime());
        assertEquals(elapsed, live.phaseTime());
        assertEquals(123, count(coarse));
        assertEquals(123, count(live));
        var a = live.currentSnapshot().particles();
        var b = coarse.currentSnapshot().particles();
        for (int i = 0; i < a.count(); i++) {
            assertEquals(b.x(i), a.x(i));
            assertEquals(b.y(i), a.y(i));
            assertEquals(b.z(i), a.z(i));
        }
        live.seekTo(26, .05 / 6);
        assertEquals(123, count(live));
        live.tick(.05);
        assertEquals(123, count(live)); // no second birth once draining
    }

    @Test
    void earliestTimeBoundaryClipsTheRateEvenWhenTheElementWouldContinue() {
        var def = delayedWindow(120, 2, 27, """
                {"on":"TIME","at":26.75,"to":"q"},{"on":"TIME","at":26,"to":"q"}
                """);
        var live = play(def);
        for (int i = 0; i < 520; i++) gameTick(live);
        assertEquals("q", live.currentPhaseId());
        assertEquals(123, count(live));
        live.seekTo(26, .05 / 6);
        assertEquals(123, count(live));
    }

    @Test
    void noExtraRateForEarlierSignalHeldPoseRealFractionOrOrdinaryCrossing() {
        var def = delayedWindow(120, 1, 26, """
                {"on":"SIGNAL","signal":"cut","to":"q"}
                """);
        var cut = play(def);
        cut.scheduleSignal(26 - 5e-10, SignalPayload.of("cut"));
        cut.tick(26);
        assertEquals("q", cut.currentPhaseId());
        assertEquals(122, count(cut));
        cut.seekTo(26, .05 / 6);
        assertEquals(122, count(cut));

        var exact = play(def);
        exact.scheduleSignal(26, SignalPayload.of("cut"));
        exact.seekTo(26, .05 / 6);
        assertEquals("q", exact.currentPhaseId());
        assertEquals(123, count(exact));

        var held = play(def);
        held.startAtPhase("p", true);
        held.holdIsolatedEnd();
        held.tick(26 - 5e-10);
        assertEquals(122, count(held));
        held.tick(.05);
        held.refreshSnapshot();
        held.tick(.05);
        assertEquals(123, count(held));

        var fractional = play(delayedWindow(119.9999999995, 1, 26, ""));
        fractional.seekTo(26, .05 / 6);
        assertEquals(122, count(fractional));
        var crossing = play(delayedWindow(120, 1, 27, ""));
        crossing.seekTo(26 - 2e-9, .05 / 6);
        assertEquals(122, count(crossing));
        crossing.tick(.05);
        crossing.tick(.05);
        assertEquals(123, count(crossing));
    }
}
