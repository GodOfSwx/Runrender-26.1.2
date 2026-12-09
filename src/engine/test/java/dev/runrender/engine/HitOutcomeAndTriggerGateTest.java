package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.CombatTriggerGate;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class HitOutcomeAndTriggerGateTest {
    @Test
    void hitOutcomeDistinguishesTouchDamageAndKillConditions() {
        HitOutcome none = HitOutcome.NONE;
        assertFalse(HitOutcome.Condition.ON_TOUCH.matches(none));
        assertFalse(HitOutcome.Condition.ON_DAMAGE.matches(none));
        assertFalse(HitOutcome.Condition.ON_KILL.matches(none));

        // Contact without damage (0-damage mark or fully blocked hit)
        HitOutcome touchOnly = HitOutcome.of(true, 0.0, false);
        assertTrue(touchOnly.touched());
        assertFalse(touchOnly.dealtDamage());
        assertFalse(touchOnly.killed());
        assertTrue(HitOutcome.Condition.ON_TOUCH.matches(touchOnly));
        assertFalse(HitOutcome.Condition.ON_DAMAGE.matches(touchOnly));
        assertFalse(HitOutcome.Condition.ON_KILL.matches(touchOnly));

        // Actual damage without kill
        HitOutcome damaged = HitOutcome.of(true, 6.5, false);
        assertTrue(HitOutcome.Condition.ON_TOUCH.matches(damaged));
        assertTrue(HitOutcome.Condition.ON_DAMAGE.matches(damaged));
        assertEquals(6.5, damaged.actualDamageDealt(), 1.0e-9);
        assertFalse(HitOutcome.Condition.ON_KILL.matches(damaged));

        // Lethal hit with damage
        HitOutcome killed = HitOutcome.of(true, 4.0, true);
        assertTrue(HitOutcome.Condition.ON_TOUCH.matches(killed));
        assertTrue(HitOutcome.Condition.ON_DAMAGE.matches(killed));
        assertTrue(HitOutcome.Condition.ON_KILL.matches(killed));

        assertThrows(IllegalArgumentException.class, () -> HitOutcome.of(true, -0.5, false));
        assertThrows(IllegalArgumentException.class, () -> HitOutcome.of(true, Double.NaN, false));
    }

    @Test
    void triggerGateEnforcesReentryGuardAndPerTriggerIcdIndependently() {
        CombatTriggerGate gate = new CombatTriggerGate();
        UUID casterA = UUID.randomUUID();
        UUID casterB = UUID.randomUUID();
        HitOutcome hit = HitOutcome.of(true, 5.0, false);
        HitOutcome blocked = HitOutcome.of(true, 0.0, false);

        // Blocked hit cannot trigger ON_DAMAGE, so its ICD must not be consumed either.
        assertFalse(gate.tryBegin(casterA, "trigger:lifesteal", HitOutcome.Condition.ON_DAMAGE, 20, blocked, 100));
        assertEquals(0L, gate.icdRemaining(casterA, "trigger:lifesteal", 100));

        // Bounce / multi-hit trigger with icd=0: re-entry blocked mid-chain, allowed again after end().
        assertTrue(gate.tryBegin(casterA, "detonate:mark", HitOutcome.Condition.ON_TOUCH, 0, hit, 100));
        assertTrue(gate.isInActiveChain(casterA, "detonate:mark"));
        assertFalse(gate.tryBegin(casterA, "detonate:mark", HitOutcome.Condition.ON_TOUCH, 0, hit, 100),
                "Same trigger must not recursively re-fire inside active chain");
        // Different trigger or different actor stays independent during active chain.
        assertTrue(gate.tryBegin(casterA, "status:slow", HitOutcome.Condition.ON_TOUCH, 0, hit, 100));
        assertTrue(gate.tryBegin(casterB, "detonate:mark", HitOutcome.Condition.ON_TOUCH, 0, hit, 100));
        gate.end(casterA, "status:slow");
        gate.end(casterB, "detonate:mark");
        gate.end(casterA, "detonate:mark");
        assertTrue(gate.tryBegin(casterA, "detonate:mark", HitOutcome.Condition.ON_TOUCH, 0, hit, 100),
                "Zero-ICD bounce hit may fire again once prior chain ends");
        gate.end(casterA, "detonate:mark");

        // Per-trigger ICD does not block unrelated triggers for the same caster.
        assertTrue(gate.tryBegin(casterA, "trigger:lifesteal", HitOutcome.Condition.ON_DAMAGE, 20, hit, 100));
        gate.end(casterA, "trigger:lifesteal");
        assertFalse(gate.tryBegin(casterA, "trigger:lifesteal", HitOutcome.Condition.ON_DAMAGE, 20, hit, 119));
        assertTrue(gate.tryBegin(casterA, "trigger:other", HitOutcome.Condition.ON_DAMAGE, 10, hit, 105));
        gate.end(casterA, "trigger:other");
        assertTrue(gate.tryBegin(casterA, "trigger:lifesteal", HitOutcome.Condition.ON_DAMAGE, 20, hit, 120));
        gate.end(casterA, "trigger:lifesteal");

        gate.clearActor(casterA);
        assertEquals(0L, gate.icdRemaining(casterA, "trigger:lifesteal", 120));
    }

    @Test
    void skillJsonParsesTriggerConditionsAndPerTriggerIcd() {
        String json = """
                {
                  "schema_version": 2,
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 5.0, "horizontal_only": true },
                    "detector": { "shape": "CONE_SWEEP", "half_angle_deg": 70.0 },
                    "effects": { "damage": 4 }
                  },
                  "on_hit_statuses": [
                    { "id": "runrender:touch_mark", "kind": "MARK", "duration_ticks": 40 },
                    { "id": "runrender:dmg_slow", "kind": "SLOW", "duration_ticks": 40, "potency": 0.3,
                      "trigger": "on_damage", "icd_ticks": 15 }
                  ],
                  "detonate_marks": [
                    { "mark_id": "runrender:touch_mark", "trigger": "ON_KILL", "icd_ticks": 30,
                      "chain_radius": 3.0, "chain_damage": 5.0 }
                  ],
                  "vfx": { "asset": "runrender:prism_javelin" }
                }
                """;
        SkillSpec spec = SkillJsonReader.parseSkill(json, "test:triggers");
        assertEquals(HitOutcome.Condition.ON_TOUCH, spec.statuses().onHit().get(0).trigger());
        assertEquals(0, spec.statuses().onHit().get(0).icdTicks());
        assertEquals(HitOutcome.Condition.ON_DAMAGE, spec.statuses().onHit().get(1).trigger());
        assertEquals(15, spec.statuses().onHit().get(1).icdTicks());
        assertEquals(HitOutcome.Condition.ON_KILL, spec.statuses().detonateMarks().getFirst().trigger());
        assertEquals(30, spec.statuses().detonateMarks().getFirst().icdTicks());
    }
}
