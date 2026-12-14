package dev.runrender.playback;

import dev.runrender.definition.VdfJsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EffectTimelineTest {
    private static final String FLIGHT = """
            {"id":"test:timeline","vdf_version":2,"initial_phase":"flight","phases":{
              "flight":{"duration":0.6,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}],"transitions":[
                {"on":"SIGNAL","signal":"hit","to":"impact"}, {"on":"COMPLETE","to":"miss"}]},
              "impact":{"duration":0.35,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}]},
              "miss":{"duration":0.5,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}]}}}
            """;

    private static SkillSession boundarySession() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:boundary_replay","initial_phase":"a","params":{"amp":1},
                 "phases":{
                   "a":{"duration":0.5,"elements":[{"id":"marker","duration":1,"plane":{}}],"transitions":[
                     {"on":"COMPLETE","to":"b"},{"on":"SIGNAL","signal":"go","to":"wrong"}]},
                   "b":{"duration":0.6,"transitions":[{"on":"SIGNAL","signal":"go","to":"c"}],"elements":[
                     {"id":"spark","duration":0.6,"scale":[{"param":"amp"},{"param":"amp"},{"param":"amp"}],
                      "emit":{"burst":1,"particle":{"lifetime":1,"sizeOverLife":[[0,1],[1,1]]}}}]},
                   "c":{"duration":1,"elements":[{"id":"marker","duration":1,"plane":{}}]},"wrong":{"duration":0.25,"elements":[{"id":"marker","duration":1,"plane":{}}]}}}
                """));
        session.start();
        return session;
    }

    @Test
    void replayPreservesLiveEditsAfterAutomaticTransitionAtTheSameClock() {
        var session = boundarySession();
        for (int i = 0; i < 60; i++) session.tickBuffered(1.0 / 120.0);
        assertEquals("b", session.currentPhaseId());
        assertEquals(0, session.phaseTime(), 1e-9);
        assertEquals(1, session.currentSnapshot().particles().size(0));
        session.setParam("amp", 7);
        assertTrue(session.signal("go"));
        assertEquals("c", session.currentPhaseId());

        assertEquals(1.5, session.effectTimelineDuration(), 1e-9);
        session.seekTo(0.49, 1.0 / 120.0);
        assertEquals("a", session.currentPhaseId());
        assertEquals(0.50, session.phaseTimelineDuration(), 1e-9);
        session.seekTo(0.5, 1.0 / 120.0);
        assertEquals("c", session.currentPhaseId());
        assertEquals(3, session.phaseVisit());
        assertEquals(7, session.param("amp"));
        assertEquals(1, session.currentSnapshot().particles().size(0),
                "The burst at B's entry happened before the live edit");
        session.seekTo(0.55, 0.03125);
        assertEquals("c", session.currentPhaseId());
        assertEquals(0.05, session.phaseTime(), 1e-9);
    }

    @Test
    void scheduledSignalStillWinsBeforeTheAutomaticTransitionAtTheSameClock() {
        var session = boundarySession();
        session.scheduleSignal(0.5, SignalPayload.of("go"));
        assertEquals(0.75, session.effectTimelineDuration(), 1e-9);
        session.tickBuffered(0.5);
        assertEquals("wrong", session.currentPhaseId());
        session.seekTo(0.55, 1.0 / 120.0);
        assertEquals("wrong", session.currentPhaseId());
    }

    @Test
    void seeksAcrossPhasesInBothDirectionsWithoutChangingTheRange() {
        var p = SkillSession.create(VdfJsonReader.load(FLIGHT));
        p.start();
        assertEquals(1.1, p.effectTimelineDuration(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(0.8), 1.0 / 120.0);
        assertEquals("miss", p.currentPhaseId());
        assertEquals(0.88, p.effectTime(), 1e-9);
        assertEquals(1.1, p.effectTimelineDuration(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(0.1), 1.0 / 120.0);
        assertEquals("flight", p.currentPhaseId());
        assertEquals(0.11, p.effectTime(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(1), 1.0 / 120.0);
        assertEquals("miss", p.currentPhaseId());
        assertEquals(1.1, p.effectTime(), 1e-8);
        assertEquals(SkillSession.State.RUNNING, p.state());
    }

    @Test
    void recordedSignalSupersedesTheDefaultRouteEvenAfterSeekingBack() {
        var p = SkillSession.create(VdfJsonReader.load(FLIGHT));
        p.start();
        assertEquals(1.1, p.effectTimelineDuration(), 1e-9);
        p.tick(0.2);
        p.signal("hit");
        assertEquals(0.55, p.effectTimelineDuration(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(0), 1.0 / 120.0);
        assertEquals("flight", p.currentPhaseId());
        assertEquals(0.55, p.effectTimelineDuration(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(.75), 1.0 / 120.0);
        assertEquals("impact", p.currentPhaseId());
        p.start();
        assertEquals(1.1, p.effectTimelineDuration(), 1e-9);
    }

    @Test
    void timeTransitionsUseTheActualBoundaryAndARepeatedPhaseHasAFiniteRange() {
        var p = SkillSession.create(VdfJsonReader.load("""
                {"id":"test:loop","vdf_version":2,"initial_phase":"a","phases":{
                  "a":{"duration":0.9,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}],"next":{"on":"TIME","at":0.2,"to":"b"}},
                  "b":{"duration":0.3,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}],"next":{"on":"COMPLETE","to":"a"}}}}
                """));
        p.start();
        assertEquals(.5, p.effectTimelineDuration(), 1e-9);
        p.seekTo(p.effectTimeAtEffectFraction(1), 1.0 / 120.0);
        assertEquals("b", p.currentPhaseId());
        assertEquals(.5, p.effectTime(), 1e-8);
    }
}
