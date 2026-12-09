package dev.runrender.playback;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class SkillSessionCoalescingTest {
    private static SkillDefinition definition() {
        return VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:coalesce",
                  "initial_phase": "idle",
                  "params": {
                    "amp": { "default": 1.0, "min": 0.0, "max": 10.0 }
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
                      "elements": [{ "id": "flash", "duration": 1.0, "plane": { "width": 1.0, "height": 1.0 } }]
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
}
