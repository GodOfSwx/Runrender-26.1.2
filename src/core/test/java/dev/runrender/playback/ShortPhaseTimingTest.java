package dev.runrender.playback;

import dev.runrender.definition.VdfJsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ShortPhaseTimingTest {
    private static final double EPS = 1e-9;

    @Test
    void completeUsesMinimumButElementRetainsItsAuthoredLifetime() {
        var session = start("""
                {"on":"COMPLETE","to":"next"}
                """);
        assertEquals(0.05, session.phaseDuration(), EPS);
        assertEquals(0.05, session.phaseTimelineDuration(), EPS);

        session.tick(0.02);
        assertTrue(session.currentSnapshot().elements().active(0));
        session.tick(0.01);
        assertEquals("short", session.currentPhaseId());
        assertFalse(session.currentSnapshot().elements().active(0));
        session.tick(0.02);
        assertEquals("next", session.currentPhaseId());
    }

    @Test
    void timeAndSignalCanTransitionBeforeTheCompleteBoundary() {
        var timed = start("""
                {"on":"TIME","at":0.02,"to":"next"}
                """);
        assertEquals(0.02, timed.phaseTimelineDuration(), EPS);
        timed.tick(0.02);
        assertEquals("next", timed.currentPhaseId());

        var signaled = start("""
                {"on":"SIGNAL","signal":"continue","to":"next"}
                """);
        signaled.tick(0.01);
        assertTrue(signaled.signal("continue"));
        assertEquals("next", signaled.currentPhaseId());
    }

    private static SkillSession start(String transition) {
        var session = SkillSession.create(VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:short_phase",
                  "initial_phase": "short",
                  "phases": {
                    "short": {
                      "duration": 0.02,
                      "elements": [{"id":"flash","duration":0.02,"plane":{"width":1,"height":1}}],
                      "transitions": [%s]
                    },
                    "next": {
                      "duration": 1,
                      "elements": [{"id":"next_plane","duration":1,"plane":{"width":1,"height":1}}]
                    }
                  }
                }
                """.formatted(transition)));
        session.start();
        return session;
    }
}
