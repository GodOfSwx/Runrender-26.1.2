package dev.runrender.playback;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SkillSessionCoalescingTest {
    private static SkillDefinition definition() {
        return VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:coalesce",
                  "initial_phase": "idle",
                  "params": {
                    "amp": { "default": 1.0, "min": 0.0, "max": 10.0 },
                    "freq": 1.0
                  },
                  "phases": {
                    "idle": {
                      "duration": 2.0,
                      "elements": [{
                        "id": "body",
                        "duration": 2.0,
                        "scale": [{ "param": "amp" }, 1.0, 1.0],
                        "plane": { "width": 1.0, "height": 1.0 }
                      }],
                      "transitions": [{ "on": "SIGNAL", "signal": "boom", "to": "hit" }]
                    },
                    "hit": {
                      "duration": 1.0,
                      "elements": [{ "id": "flash", "duration": 1.0,
                                     "scale": [{"param":"amp"}, {"param":"freq"}, 1.0], "plane": { "width": 1.0, "height": 1.0 } }]
                    }
                  }
                }
                """);
    }

    @Test
    void setParamCoalescesSameTimeEditsAndPreservesScheduledFutureSignals() {
        SkillSession session = SkillSession.create(definition());
        session.start();
        session.scheduleSignal(0.50, SignalPayload.of("boom"));
        session.tick(0.10);

        for (int i = 0; i < 1000; i++) {
            session.setParam("amp", 1.0 + i * 0.005);
        }
        assertEquals(2, session.recordedInputCount(),
                "Repeated setParam calls at the same effectTime must coalesce into 1 param input + 1 future signal");
        assertEquals(1.0 + 999 * 0.005, session.param("amp"), 1e-6);

        // Future scheduled signal must still fire intact
        session.tick(0.50);
        assertEquals("hit", session.currentPhaseId());

        // Seek back past the coalesced setParam and verify exact final value replayed
        session.seekTo(0.20, 0.05);
        assertEquals("idle", session.currentPhaseId());
        assertEquals(1.0 + 999 * 0.005, session.param("amp"), 1e-6);
    }

    @Test
    void setParamAndTruncateFutureDropsScheduledFutureSignalsAndStillCoalesces() {
        SkillSession session = SkillSession.create(definition());
        session.start();
        session.scheduleSignal(0.50, SignalPayload.of("boom"));
        session.tick(0.10);

        for (int i = 0; i < 10; i++) {
            session.setParamAndTruncateFuture("amp", 2.0 + i * 0.1);
        }
        assertEquals(1, session.recordedInputCount());
        session.tick(0.60);
        assertEquals("idle", session.currentPhaseId());
    }

    @Test
    void aLiveTransitionKeepsPriorEditsAndSeparatesLaterEditsAtTheSameTime() {
        var session = SkillSession.create(definition());
        session.start();
        session.tick(0.10);
        session.setParam("amp", 3);
        assertTrue(session.signal("boom"));
        assertEquals(3, session.currentSnapshot().elements().scaleX(0));
        session.setParam("amp", 7);
        assertEquals(3, session.recordedInputCount());

        session.seekTo(0.10, 0.05);
        assertEquals("hit", session.currentPhaseId());
        assertEquals(3, session.currentSnapshot().elements().scaleX(0), "Transition must still see the earlier value");
        assertEquals(7, session.param("amp"));
        session.tick(0.05);
        assertEquals(7, session.currentSnapshot().elements().scaleX(0));
    }

    @Test
    void truncationKeepsOtherEditsAlreadyAppliedAtTheCursor() {
        var session = SkillSession.create(definition());
        session.start();
        session.tick(0.10);
        session.scheduleSignal(0.40, SignalPayload.of("boom"));
        session.setPaused(true);
        session.setParamAndTruncateFuture("amp", 3);
        session.setParamAndTruncateFuture("freq", 4);
        session.setParamAndTruncateFuture("amp", 5);
        assertEquals(2, session.recordedInputCount());
        session.seekTo(0.50, 0.05);
        assertEquals("idle", session.currentPhaseId());
        assertEquals(5, session.param("amp"));
        assertEquals(4, session.param("freq"));
    }

    @Test
    void rejectedSignalWithoutOverridesCannotDeleteTheFuture() {
        var session = SkillSession.create(definition());
        session.start();
        session.scheduleParam(0.15, "amp", 5);
        session.scheduleSignal(0.20, SignalPayload.of("boom"));
        session.tick(0.10);
        assertFalse(session.signal("typo"));
        assertEquals(1, session.param("amp"));
        assertEquals(2, session.recordedInputCount());
        session.tick(0.15);
        assertEquals("hit", session.currentPhaseId());
        assertEquals(5, session.currentSnapshot().elements().scaleX(0));
        session.seekTo(0.25, 0.05);
        assertEquals("hit", session.currentPhaseId());
        assertEquals(5, session.currentSnapshot().elements().scaleX(0));
    }

    @Test
    void unmatchedSignalsRetainParameterOverridesWithoutTruncatingTheFuture() {
        var session = SkillSession.create(definition());
        session.start();
        session.scheduleSignal(0.15, new SignalPayload("other", Map.of("freq", 4.0), null));
        session.scheduleSignal(0.20, SignalPayload.of("boom"));
        session.tick(0.10);
        assertFalse(session.signal(new SignalPayload("other", Map.of("amp", 8.0), null)));
        assertEquals(8, session.param("amp"));
        session.tick(0.15);
        assertEquals("hit", session.currentPhaseId());
        session.seekTo(0.25, 0.05);
        assertEquals("hit", session.currentPhaseId());
        assertEquals(8, session.currentSnapshot().elements().scaleX(0));
        assertEquals(4, session.currentSnapshot().elements().scaleY(0));
    }

    @Test
    void scheduledChangeAtTheSameTimeIsNotRewrittenByALiveEdit() {
        var session = SkillSession.create(definition());
        session.start();
        session.scheduleParam(0.10, "amp", 2);
        session.tick(0.10);
        session.setParam("amp", 7);
        session.setParam("amp", 9);
        assertEquals(2, session.recordedInputCount());
        session.seekTo(0.15, 0.05);
        assertEquals(9, session.currentSnapshot().elements().scaleX(0));
    }

    @Test
    void lateControlBeforeFirstLiveEditRemainsSortedAndWaitsForReplay() {
        var session = SkillSession.create(definition());
        session.start();
        session.tick(0.30);
        session.scheduleParam(0.10, "amp", 5);
        session.setParam("freq", 7);
        session.tick(0.05);
        assertEquals(1, session.param("amp"), "Adding history is not a live control");
        session.seekTo(0.20, 0.05);
        assertEquals(5, session.param("amp"));
        assertEquals(1, session.param("freq"));
        session.seekTo(0.35, 0.05);
        assertEquals(7, session.param("freq"));
        assertEquals(5, session.param("amp"));
    }
}
