package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.CombatTriggerGate;
import dev.runrender.engine.rules.DisplacementMath;
import dev.runrender.engine.rules.StatusReactionResolver;
import dev.runrender.engine.rules.StatusTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class Package2B1Test {
    @Test
    void displacementSpecAndMathComputeResistanceScaledImpulsesAndWallSlamThreshold() {
        SkillSpec pushSkill = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:kinetic_ram",
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.2, "max_range": 14.0 },
                    "effects": { "damage": 2.0 }
                  },
                  "displacements": [
                    {
                      "id": "ram_push",
                      "trigger": "ON_ENTITY_HIT",
                      "target_role": "TARGET",
                      "mode": "PUSH",
                      "direction_source": "STAGE_AIM",
                      "strength": 1.6,
                      "lift": 0.2,
                      "respect_knockback_resistance": true,
                      "resistance_scale": 0.5,
                      "on_wall_slam": {
                        "enabled": true,
                        "min_horizontal_speed": 0.45,
                        "damage": 6.0,
                        "track_ticks": 16,
                        "statuses": [
                          { "id": "test:slam_stun", "kind": "STUN", "duration_ticks": 20, "tags": ["cc"] }
                        ]
                      }
                    },
                    {
                      "id": "vortex_pull",
                      "trigger": "ON_CAST",
                      "target_role": "TARGET",
                      "mode": "VORTEX",
                      "strength": 0.8,
                      "radius": 6.0
                    }
                  ],
                  "vfx": { "asset": "test:ram" }
                }
                """);

        assertEquals(2, pushSkill.displacements().size());
        DisplacementSpec push = pushSkill.displacements().get(0);
        assertEquals(DisplacementSpec.Mode.PUSH, push.mode());
        assertTrue(push.onWallSlam().enabled());
        assertEquals(6.0, push.onWallSlam().damage(), 1e-9);
        assertEquals(1, push.onWallSlam().statuses().size());

        // Vanilla knockback resistance 0.8 * scale 0.5 => factor 0.6
        double factor = DisplacementMath.resistanceFactor(0.8, push.respectKnockbackResistance(), push.resistanceScale());
        assertEquals(0.6, factor, 1e-9);
        assertEquals(1.0, DisplacementMath.resistanceFactor(0.8, false, 1.0), 1e-9);

        double[] vec = new double[3];
        DisplacementMath.computeImpulse(
                push, factor, true,
                0, 64, 0, 0, 64, 0, 0, 64, 3, 0, 0, 1, 0, vec);
        assertEquals(0.0, vec[0], 1e-9);
        assertEquals(0.12, vec[1], 1e-9);
        assertEquals(0.96, vec[2], 1e-9);
        assertTrue(DisplacementMath.shouldTriggerWallSlam(Math.hypot(vec[0], vec[2]), true, push.onWallSlam()));
        assertFalse(DisplacementMath.shouldTriggerWallSlam(0.25, true, push.onWallSlam()));
        assertFalse(DisplacementMath.shouldTriggerWallSlam(0.96, false, push.onWallSlam()));

        DisplacementSpec vortex = pushSkill.displacements().get(1);
        DisplacementMath.computeImpulse(
                vortex, 1.0, false,
                0, 64, 0, 0, 64, 0, 4, 64, 0, 0, 0, 1, 0, vec);
        assertTrue(vec[0] < -0.1, "Expected VORTEX to pull toward center (-X), got " + vec[0]);
    }

    @Test
    void statusTagsCoexistAndStatusReactionResolverEnforcesPriorityConsumeAndAntiLoop() {
        StatusReactionSpec highPriority = SkillJsonReader.parseReaction("""
                {
                  "schema_version": 1,
                  "id": "test:melt",
                  "priority": 20,
                  "ordered": false,
                  "icd_ticks": 15,
                  "existing": { "tags": ["frost"], "min_stacks": 2 },
                  "incoming": { "tags": ["burn"] },
                  "consume": "BOTH",
                  "consume_existing_stacks": 0,
                  "effects": {
                    "damage": 7.0,
                    "aoe_radius": 3.0,
                    "aoe_damage": 2.5,
                    "apply_statuses": [
                      { "id": "test:soaked", "kind": "SLOW", "duration_ticks": 30, "potency": 0.3, "tags": ["wet"] }
                    ]
                  }
                }
                """, "test:melt");

        StatusReactionSpec lowPriority = SkillJsonReader.parseReaction("""
                {
                  "schema_version": 1,
                  "id": "test:singe",
                  "priority": 5,
                  "ordered": true,
                  "existing": { "tags": ["frost"], "min_stacks": 1 },
                  "incoming": { "tags": ["burn"] },
                  "consume": "INCOMING",
                  "effects": { "damage": 2.0 }
                }
                """, "test:singe");

        StatusReactionSpec tieAlpha = SkillJsonReader.parseReaction("""
                {
                  "schema_version": 1,
                  "id": "a:reaction",
                  "priority": 20,
                  "ordered": true,
                  "existing": { "tags": ["wet"] },
                  "incoming": { "tags": ["lightning"] },
                  "consume": "EXISTING",
                  "consume_existing_stacks": 1
                }
                """, "a:reaction");

        StatusReactionSpec tieBeta = SkillJsonReader.parseReaction("""
                {
                  "schema_version": 1,
                  "id": "b:reaction",
                  "priority": 20,
                  "ordered": true,
                  "existing": { "tags": ["wet"] },
                  "incoming": { "tags": ["lightning"] },
                  "consume": "NONE"
                }
                """, "b:reaction");

        UUID target = UUID.randomUUID();
        UUID caster = UUID.randomUUID();
        StatusTracker tracker = new StatusTracker();

        StatusSpec.Entry frost = new StatusSpec.Entry(
                "test:chill", StatusSpec.EffectKind.SLOW, 60, 20, 0.2, 3,
                StatusSpec.StackRule.STACK_INTENSITY, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("frost"));
        StatusSpec.Entry acid = new StatusSpec.Entry(
                "test:acid", StatusSpec.EffectKind.DOT, 60, 20, 1.0, 1,
                StatusSpec.StackRule.REFRESH, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("poison"));
        StatusSpec.Entry burn = new StatusSpec.Entry(
                "test:burn", StatusSpec.EffectKind.DOT, 60, 20, 1.5, 1,
                StatusSpec.StackRule.REFRESH, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("burn"));

        // Distinct DOT/SLOW status IDs coexist cleanly
        assertTrue(tracker.apply(target, caster, frost, 100L).applied());
        assertTrue(tracker.apply(target, caster, acid, 100L).applied());
        List<StatusTracker.StatusSnapshot> active = new ArrayList<>();
        tracker.collectActive(target, 100L, active);
        assertEquals(2, active.size());

        List<StatusReactionSpec> catalog = List.of(lowPriority, highPriority, tieBeta, tieAlpha);
        CombatTriggerGate gate = new CombatTriggerGate();
        HitOutcome touch = HitOutcome.of(true, 1.0, false);

        // At 1 stack of frost, highPriority requires min_stacks=2 so lowPriority matches
        var match1 = StatusReactionResolver.selectBestMatch(catalog, active, burn,
                (id, icd) -> gate.canTrigger(target, "reaction:" + id, HitOutcome.Condition.ON_TOUCH, icd, touch, 101L));
        assertNotNull(match1);
        assertEquals("test:singe", match1.reaction().id());
        assertTrue(match1.consumesIncoming());
        assertFalse(match1.consumesExisting());

        // Add 2nd stack of frost -> highPriority (prio 20) beats lowPriority (prio 5)
        assertEquals(2, tracker.apply(target, caster, frost, 102L).stacks());
        tracker.collectActive(target, 102L, active);
        var match2 = StatusReactionResolver.selectBestMatch(catalog, active, burn,
                (id, icd) -> gate.canTrigger(target, "reaction:" + id, HitOutcome.Condition.ON_TOUCH, icd, touch, 102L));
        assertNotNull(match2);
        assertEquals("test:melt", match2.reaction().id());
        assertTrue(match2.consumesExisting());
        assertTrue(match2.consumesIncoming());

        // ICD / re-entry protection via CombatTriggerGate blocks immediate re-fire of test:melt
        assertTrue(gate.tryBegin(target, "reaction:test:melt", HitOutcome.Condition.ON_TOUCH, 15, touch, 102L));
        gate.end(target, "reaction:test:melt");
        var blockedMatch = StatusReactionResolver.selectBestMatch(catalog, active, burn,
                (id, icd) -> gate.canTrigger(target, "reaction:" + id, HitOutcome.Condition.ON_TOUCH, icd, touch, 105L));
        assertEquals("test:singe", blockedMatch.reaction().id());

        // Equal priority tie-break picks lexicographically smaller id ("a:reaction" < "b:reaction")
        // and consumeById decrements 1 stack before removing
        StatusSpec.Entry wet = new StatusSpec.Entry(
                "test:soaked", StatusSpec.EffectKind.SLOW, 60, 20, 0.2, 3,
                StatusSpec.StackRule.STACK_INTENSITY, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("wet"));
        StatusSpec.Entry spark = new StatusSpec.Entry(
                "test:shock", StatusSpec.EffectKind.DOT, 40, 20, 1.0, 1,
                StatusSpec.StackRule.REFRESH, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("lightning"));
        tracker.apply(target, caster, wet, 110L);
        tracker.apply(target, caster, wet, 110L);
        tracker.collectActive(target, 110L, active);
        var tieMatch = StatusReactionResolver.selectBestMatch(catalog, active, spark, null);
        assertNotNull(tieMatch);
        assertEquals("a:reaction", tieMatch.reaction().id());
        tracker.consumeById(target, "test:soaked", tieMatch.reaction().consumeExistingStacks());
        assertEquals(1, tracker.markStacks(target, "test:soaked", 110L));
    }

    @Test
    void unorderedReactionMatchesReverseOrderWhenExistingRequiresMultipleStacks() {
        StatusReactionSpec shatter = new StatusReactionSpec(
                "test:shatter", true, 10, false, 0,
                new StatusReactionSpec.Matcher(Set.of("frost"), "", 3),
                new StatusReactionSpec.Matcher(Set.of("burn"), "", 1),
                StatusReactionSpec.ConsumeMode.BOTH, 3,
                StatusReactionSpec.ReactionEffects.NONE);

        UUID target = UUID.randomUUID();
        UUID caster = UUID.randomUUID();
        StatusTracker tracker = new StatusTracker();

        StatusSpec.Entry burn = new StatusSpec.Entry(
                "test:burn", StatusSpec.EffectKind.DOT, 60, 20, 1.0, 5,
                StatusSpec.StackRule.STACK_INTENSITY, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("burn"));
        StatusSpec.Entry frost = new StatusSpec.Entry(
                "test:frost", StatusSpec.EffectKind.SLOW, 60, 20, 0.2, 5,
                StatusSpec.StackRule.STACK_INTENSITY, "", HitOutcome.Condition.ON_TOUCH, 0, Set.of("frost"));

        // Reverse order: "burn" is already active on target, "frost" is incoming.
        // At 2 stacks of burn, existing.minStacks = 3 is not met yet.
        tracker.apply(target, caster, burn, 10L);
        tracker.apply(target, caster, burn, 10L);
        List<StatusTracker.StatusSnapshot> active = new ArrayList<>();
        tracker.collectActive(target, 10L, active);
        assertNull(StatusReactionResolver.selectBestMatch(List.of(shatter), active, frost, null));

        // At 3 stacks of burn, unordered reverse reaction must match incoming frost.
        tracker.apply(target, caster, burn, 11L);
        tracker.collectActive(target, 11L, active);
        var match = StatusReactionResolver.selectBestMatch(List.of(shatter), active, frost, null);
        assertNotNull(match);
        assertEquals("test:shatter", match.reaction().id());
        assertEquals("test:burn", match.existingStatusId());
    }
}
