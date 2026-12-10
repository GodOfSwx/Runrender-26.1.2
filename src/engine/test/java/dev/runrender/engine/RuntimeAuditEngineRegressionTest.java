package dev.runrender.engine;

import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.rules.CombatTriggerGate;
import dev.runrender.engine.rules.RecastTracker;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeAuditEngineRegressionTest {

    @Test
    void combatTriggerGatePrunesExpiredIcdEntries() {
        CombatTriggerGate gate = new CombatTriggerGate();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        HitOutcome touch = HitOutcome.of(true, 1.0, false);

        assertTrue(gate.tryBegin(a, "hit_icd:cast1:s0", HitOutcome.Condition.ON_TOUCH, 10, touch, 100L));
        gate.end(a, "hit_icd:cast1:s0");
        assertTrue(gate.tryBegin(b, "hit_icd:cast2:s0", HitOutcome.Condition.ON_TOUCH, 40, touch, 100L));
        gate.end(b, "hit_icd:cast2:s0");
        assertEquals(2, gate.icdEntryCount());

        gate.pruneExpired(115L);
        assertEquals(1, gate.icdEntryCount());
        assertEquals(0L, gate.icdRemaining(a, "hit_icd:cast1:s0", 115L));
        assertEquals(25L, gate.icdRemaining(b, "hit_icd:cast2:s0", 115L));

        gate.pruneExpired(150L);
        assertEquals(0, gate.icdEntryCount());
    }

    @Test
    void recastTrackerPeekDoesNotDisarmBeforeTryConsume() {
        RecastTracker tracker = new RecastTracker();
        UUID caster = UUID.randomUUID();
        RecastSpec spec = new RecastSpec(true, 5, 40, 10.0, true, "");

        tracker.arm(caster, "runrender:test_recast", 77L, 105L, 140L, spec);
        assertEquals(RecastTracker.Status.TOO_EARLY, tracker.peek(caster, "runrender:test_recast", 102L).status());
        assertEquals(RecastTracker.Status.READY, tracker.peek(caster, "runrender:test_recast", 110L).status());
        // Still armed after peek (e.g., if recast was rejected for insufficient energy).
        assertTrue(tracker.isArmed(caster, "runrender:test_recast", 110L));

        RecastTracker.ConsumeResult consumed = tracker.tryConsume(caster, "runrender:test_recast", 110L);
        assertEquals(RecastTracker.Status.READY, consumed.status());
        assertEquals(77L, consumed.activeId());
        assertFalse(tracker.isArmed(caster, "runrender:test_recast", 110L));
    }

    @Test
    void usesTargetLockIsTrueOnlyForHomingOrFixedTargetSkills() {
        var homing = dev.runrender.engine.definition.SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:homing_lock",
                  "allow_lock_on": true,
                  "stage": {
                    "motion": {
                      "mode": "STRAIGHT",
                      "speed_per_tick": 1.6,
                      "max_range": 18.0,
                      "hit_radius": 0.5,
                      "homing": { "enabled": true, "turn_rate_deg_per_tick": 8.0, "seek_radius": 10.0 }
                    },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.5 },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "runrender:nebula_vortex/galaxy" }
                }
                """, "test:homing_lock");
        assertTrue(homing.usesTargetLock());
        assertTrue(homing.toAimPreviewSpec().allowLockOn());

        var straight = dev.runrender.engine.definition.SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:straight_shot",
                  "allow_lock_on": true,
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 2.0, "max_range": 20.0, "hit_radius": 0.5 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.5 },
                    "effects": { "damage": 5.0 }
                  },
                  "vfx": { "asset": "runrender:nebula_vortex/galaxy" }
                }
                """, "test:straight_shot");
        assertFalse(straight.usesTargetLock(), "Non-homing straight skill should not use target lock");
        assertFalse(straight.toAimPreviewSpec().allowLockOn());
    }
}
