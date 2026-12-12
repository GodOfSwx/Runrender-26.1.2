package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.EnergyPool;
import dev.runrender.engine.rules.SustainTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SustainWindupTest {
    private static SkillSpec skill(String mode) {
        return SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:windup",
                  "vfx": {"asset": "test:windup"},
                  "stage": {
                    "motion": {"mode": "CASTER_ATTACHED", "range": 10},
                    "detector": {"shape": "RAY_CAPSULE"},
                    "cadence": {"mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 4},
                    "effects": {"damage": 2}
                  },
                  "sustain": {
                    "mode": "%s",
                    "energy_per_tick": 2,
                    "tick_interval_ticks": 2,
                    "repeat_interval_ticks": 3,
                    "max_duration_ticks": 5
                  }
                }
                """.formatted(mode));
    }

    @Test
    void windupDoesNotDrainRepeatOrExpireAndClocksStartAtActivation() {
        for (String mode : new String[] {"CHANNEL", "TOGGLE"}) {
            var tracker = new SustainTracker();
            var player = UUID.randomUUID();
            var spec = skill(mode);
            var energy = new EnergyPool(new SkillSpec.EngineResourceConfig(20.0, 0.0, "", 3));
            var stopped = new ArrayList<SustainTracker.StopEvent>();
            var repeats = new ArrayList<SustainTracker.ActiveSustain>();

            var cast = tracker.prepare(player, spec, 1);
            assertTrue(cast.isPreparing());
            assertTrue(tracker.isSustaining(player, spec.id()));
            assertTrue(tracker.activeTargetIds().contains(player));
            for (int tick = 0; tick <= 10; tick++) {
                tracker.stepTick(tick, energy, null, stopped, repeats);
                assertTrue(stopped.isEmpty());
                assertTrue(repeats.isEmpty());
                assertEquals(20.0, energy.current(player, tick));
            }

            assertTrue(tracker.activate(player, 1, 10));
            assertFalse(cast.isPreparing());
            assertEquals(10, cast.startedTick());
            assertEquals(15, cast.expiresTick());
            assertFalse(tracker.activate(player, 1, 11));

            tracker.stepTick(12, energy, null, stopped, repeats);
            assertEquals(16.0, energy.current(player, 12));
            assertTrue(repeats.isEmpty());

            tracker.stepTick(13, energy, null, stopped, repeats);
            assertEquals(1, repeats.size());
            assertSame(cast, repeats.getFirst());

            tracker.stepTick(15, energy, null, stopped, repeats);
            assertEquals(SustainTracker.StopReason.EXPIRED, stopped.getFirst().reason());
            assertFalse(stopped.getFirst().wasPreparing());
            assertTrue(repeats.isEmpty());
        }
    }

    @Test
    void onlyTheCurrentPreparingSessionCanActivate() {
        var tracker = new SustainTracker();
        var player = UUID.randomUUID();
        var spec = skill("CHANNEL");

        tracker.prepare(player, spec, 1);
        var stop = tracker.stop(player, SustainTracker.StopReason.RELEASE);
        assertTrue(stop.wasPreparing());
        assertEquals(1, stop.sessionId());
        assertFalse(tracker.activate(player, 1, 10));

        tracker.prepare(player, spec, 2);
        assertFalse(tracker.activate(player, 1, 10));
        assertTrue(tracker.active(player).isPreparing());
        assertTrue(tracker.activate(player, 2, 11));
        assertEquals(2, tracker.active(player).sessionId());
    }
}
