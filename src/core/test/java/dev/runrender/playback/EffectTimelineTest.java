package dev.runrender.playback;

import dev.runrender.definition.VdfJsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class EffectTimelineTest {
    private static final String FLIGHT = """
            {"id":"test:timeline","vdf_version":2,"initial_phase":"flight","phases":{
              "flight":{"duration":0.6,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}],"transitions":[
                {"on":"SIGNAL","signal":"hit","to":"impact"}, {"on":"COMPLETE","to":"miss"}]},
              "impact":{"duration":0.35,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}]},
              "miss":{"duration":0.5,"elements":[{"id":"marker","duration":1,"billboard":{"width":1,"height":1}}]}}}
            """;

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
