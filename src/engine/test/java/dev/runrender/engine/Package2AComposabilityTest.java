package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SpawnPatternSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.engine.rules.SpawnPatternCalculator;
import dev.runrender.engine.rules.StageInteractionResolver;
import dev.runrender.engine.rules.TargetSelector;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class Package2AComposabilityTest {
    @Test
    void spawnPatternGeneratesDeterministicGeometriesAndCombinesRingWithOrbit() {
        SkillSpec ringOrbit = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:ring_orbit_blades",
                  "stage": {
                    "spawn_pattern": { "mode": "RING", "count": 4, "radius": 2.0 },
                    "motion": {
                      "mode": "ORBIT",
                      "anchor": "CASTER",
                      "start_radius": 2.0,
                      "end_radius": 4.0,
                      "angular_speed_deg_per_sec": 180.0,
                      "initial_angle_deg": 30.0,
                      "height_offset": 1.2,
                      "hit_radius": 0.6,
                      "on_anchor_lost": "HOLD_LAST_POSITION"
                    },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.8 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 5 },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "test:orbit_blade" }
                }
                """);

        SkillStageSpec stage = ringOrbit.entryStage();
        assertEquals(SpawnPatternSpec.Mode.RING, stage.spawnPattern().mode());
        assertEquals(4, stage.spawnPattern().effectiveCount());
        SkillMotionSpec.Orbit orbit = assertInstanceOf(SkillMotionSpec.Orbit.class, stage.motion());
        assertEquals(SkillMotionSpec.Orbit.OnAnchorLost.HOLD_LAST_POSITION, orbit.onAnchorLost());

        List<SpawnPatternCalculator.SpawnSlot> slots =
                SpawnPatternCalculator.generate(stage.spawnPattern(), 0.0, 0.0, 1.0, 99L);
        assertEquals(4, slots.size());
        double[] poseA = new double[6];
        double[] poseB = new double[6];
        double baseYaw = OrbitMotionMath.baseYawDegFromDir(0.0, 1.0);
        OrbitMotionMath.computePose(10.0, 64.0, 10.0,
                baseYaw + orbit.initialAngleDeg() + slots.get(0).phaseAngleDeg(),
                orbit.startRadius(), orbit.endRadius(), orbit.angularSpeedDegPerSec(),
                orbit.heightOffset(), 0.0, 2.0, poseA);
        OrbitMotionMath.computePose(10.0, 64.0, 10.0,
                baseYaw + orbit.initialAngleDeg() + slots.get(1).phaseAngleDeg(),
                orbit.startRadius(), orbit.endRadius(), orbit.angularSpeedDegPerSec(),
                orbit.heightOffset(), 0.0, 2.0, poseB);

        // At t=0 radius is 2.0 and slots 0 & 1 are 90 degrees apart (chord^2 = 2^2 + 2^2 = 8.0)
        assertEquals(2.0, Math.hypot(poseA[0] - 10.0, poseA[2] - 10.0), 1e-6);
        assertEquals(65.2, poseA[1], 1e-6);
        double chordSq = (poseA[0] - poseB[0]) * (poseA[0] - poseB[0])
                + (poseA[2] - poseB[2]) * (poseA[2] - poseB[2]);
        assertEquals(8.0, chordSq, 1e-6);

        // At t=2.0 (end of 40-tick orbit), radius expands smoothly to 4.0 and rotated 360 deg
        OrbitMotionMath.computePose(10.0, 64.0, 10.0,
                baseYaw + orbit.initialAngleDeg() + slots.get(0).phaseAngleDeg(),
                orbit.startRadius(), orbit.endRadius(), orbit.angularSpeedDegPerSec(),
                orbit.heightOffset(), 2.0, 2.0, poseA);
        assertEquals(4.0, Math.hypot(poseA[0] - 10.0, poseA[2] - 10.0), 1e-6);
        // Tangent is orthogonal to radial vector and unit length
        double rx = poseA[0] - 10.0, rz = poseA[2] - 10.0;
        assertEquals(0.0, rx * poseA[3] + rz * poseA[5], 1e-6);
        assertEquals(1.0, Math.hypot(poseA[3], poseA[5]), 1e-6);

        // Verify FAN, LINE_OFFSET, STAGGERED_SALVO, and deterministic RANDOM_IN_RADIUS
        var fan = SpawnPatternCalculator.generate(
                new SpawnPatternSpec(SpawnPatternSpec.Mode.FAN, 3, 60.0, 0.0, 1.0, 0, 0L),
                0.0, 0.0, 1.0, 1L);
        assertEquals(-30.0, fan.get(0).phaseAngleDeg(), 1e-6);
        assertEquals(0.0, fan.get(1).phaseAngleDeg(), 1e-6);
        assertEquals(30.0, fan.get(2).phaseAngleDeg(), 1e-6);

        var line = SpawnPatternCalculator.generate(
                new SpawnPatternSpec(SpawnPatternSpec.Mode.LINE_OFFSET, 3, 0.0, 0.0, 2.0, 0, 0L),
                0.0, 0.0, 1.0, 1L);
        assertEquals(2.0, line.get(0).offsetX(), 1e-6);
        assertEquals(0.0, line.get(1).offsetX(), 1e-6);
        assertEquals(-2.0, line.get(2).offsetX(), 1e-6);

        var salvo = SpawnPatternCalculator.generate(
                new SpawnPatternSpec(SpawnPatternSpec.Mode.STAGGERED_SALVO, 4, 0.0, 0.0, 1.0, 5, 0L),
                0.0, 0.0, 1.0, 1L);
        assertEquals(0, salvo.get(0).delayTicks());
        assertEquals(15, salvo.get(3).delayTicks());

        var scatterSpec = new SpawnPatternSpec(SpawnPatternSpec.Mode.RANDOM_IN_RADIUS, 6, 0.0, 3.5, 1.0, 0, 12345L);
        var randA = SpawnPatternCalculator.generate(scatterSpec, 0.0, 0.0, 1.0, 1L);
        var randB = SpawnPatternCalculator.generate(scatterSpec, 0.0, 0.0, 1.0, 999L);
        assertEquals(randA, randB);
        for (var s : randA) {
            assertTrue(Math.hypot(s.offsetX(), s.offsetZ()) <= 3.5 + 1e-9);
        }
    }

    @Test
    void bastionWallRetainsSchemaV2CompatibilityAndMapsBlockProjectilesToCancelInteraction() {
        SkillSpec bastion = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:barrier_wall",
                  "cooldown_ticks": 60,
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 4.0 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 2.5 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 80, "interval_ticks": 10 },
                    "effects": { "block_projectiles": true }
                  },
                  "vfx": { "asset": "test:barrier" }
                }
                """);
        SkillStageSpec wallStage = bastion.entryStage();
        assertTrue(wallStage.effects().blockProjectiles());
        List<StageInteractionSpec> rules = wallStage.effectiveInteractions();
        assertFalse(rules.isEmpty());
        assertEquals(StageInteractionSpec.Action.CANCEL, rules.getFirst().action());
        assertEquals(StageInteractionSpec.Relation.HOSTILE, rules.getFirst().relation());
        assertTrue(rules.getFirst().targetTags().contains(SkillStageSpec.TAG_PROJECTILE));

        SkillSpec defaultProj = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:default_bolt",
                  "stage": {
                    "motion": { "mode": "STRAIGHT" },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "test:bolt" }
                }
                """);
        assertTrue(defaultProj.entryStage().effectiveTags().contains("projectile"));

        SkillSpec nonProj = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:pure_beam_orb",
                  "stage": {
                    "stage_tags": ["Arcane", "Orb"],
                    "include_default_tags": false,
                    "motion": { "mode": "STRAIGHT" },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "test:bolt" }
                }
                """);
        assertFalse(nonProj.entryStage().effectiveTags().contains("projectile"));
        assertEquals(Set.of("arcane", "orb"), nonProj.entryStage().effectiveTags());
    }

    @Test
    void interactionResolverEnforcesPriorityOrderTiesAndRetriggerCooldowns() {
        SkillSpec amplifyWall = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:fire_curtain",
                  "stage": {
                    "stage_tags": ["fire_wall"],
                    "motion": { "mode": "WALL_FRAME" },
                    "detector": { "shape": "ORIENTED_WALL" },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 2, "hold_ticks": 40, "fall_ticks": 4, "interval_ticks": 10 },
                    "interactions": [
                      {
                        "id": "boost_ally_proj",
                        "relation": "ALLY",
                        "target_tags": ["projectile"],
                        "action": "AMPLIFY",
                        "damage_multiplier": 1.5,
                        "speed_multiplier": 1.25,
                        "radius_multiplier": 1.4
                      },
                      {
                        "id": "stop_enemy_proj",
                        "relation": "HOSTILE",
                        "target_tags": ["projectile"],
                        "action": "CANCEL"
                      }
                    ]
                  },
                  "vfx": { "asset": "test:wall" }
                }
                """);

        SkillSpec triggerOrb = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:spark_orb",
                  "stages": [
                    {
                      "id": "flight",
                      "stage_tags": ["lightning"],
                      "motion": { "mode": "STRAIGHT" },
                      "interactions": [
                        {
                          "id": "shatter_on_wall",
                          "relation": "HOSTILE",
                          "target_tags": ["fire_wall"],
                          "action": "TRIGGER_TRANSITION",
                          "next_stage": "burst"
                        }
                      ]
                    },
                    {
                      "id": "burst",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 10, "interval_ticks": 10 },
                      "effects": { "damage": 5.0 }
                    }
                  ],
                  "vfx": { "asset": "test:orb" }
                }
                """);

        UUID casterA = UUID.randomUUID();
        UUID casterB = UUID.randomUUID();
        List<StageInteractionResolver.MatchedInteraction> winners = new ArrayList<>();

        // CANCEL (400) on fire curtain beats TRIGGER_TRANSITION (100) on spark orb
        int best = StageInteractionResolver.resolvePairWinners(
                10L, casterA, amplifyWall.entryStage().effectiveTags(), amplifyWall.entryStage().effectiveInteractions(),
                20L, casterB, triggerOrb.entryStage().effectiveTags(), triggerOrb.entryStage().effectiveInteractions(),
                false, winners);
        assertEquals(StageInteractionSpec.Action.CANCEL.defaultPriority(), best);
        assertEquals(1, winners.size());
        assertEquals(StageInteractionSpec.Action.CANCEL, winners.getFirst().rule().action());

        // Same caster / ally -> ALLY AMPLIFY matches cleanly
        StageInteractionResolver.resolvePairWinners(
                10L, casterA, amplifyWall.entryStage().effectiveTags(), amplifyWall.entryStage().effectiveInteractions(),
                21L, casterA, triggerOrb.entryStage().effectiveTags(), triggerOrb.entryStage().effectiveInteractions(),
                true, winners);
        assertEquals(1, winners.size());
        assertEquals(StageInteractionSpec.Action.AMPLIFY, winners.getFirst().rule().action());

        // Symmetric tie (REFLECT vs REFLECT at equal priority) returns both rules
        var reflectRule = new StageInteractionSpec(
                "r", StageInteractionSpec.Relation.HOSTILE, Set.of("projectile"),
                StageInteractionSpec.Action.REFLECT, 300, StageInteractionSpec.TargetSide.OTHER_STAGE,
                0, 4, true, 0.0, 1.0, 1.0, 1.0, "", "");
        StageInteractionResolver.resolvePairWinners(
                1L, casterA, Set.of("projectile"), List.of(reflectRule),
                2L, casterB, Set.of("projectile"), List.of(reflectRule),
                false, winners);
        assertEquals(2, winners.size());

        // PairTracker blocks duplicate interaction when retriggerTicks == 0, re-arms when retriggerTicks > 0
        var tracker = new StageInteractionResolver.PairTracker();
        assertTrue(tracker.canInteract(10L, 21L, 100L));
        tracker.recordInteraction(10L, 21L, 0, 100L);
        assertFalse(tracker.canInteract(21L, 10L, 200L));
        tracker.clearStage(21L);
        assertTrue(tracker.canInteract(21L, 10L, 200L));

        tracker.recordInteraction(10L, 22L, 10, 100L);
        assertFalse(tracker.canInteract(10L, 22L, 109L));
        assertTrue(tracker.canInteract(10L, 22L, 110L));

        // Context amplification carries across stage transitions without mutating SkillStageSpec
        StageContext amplified = StageContext.root(UUID.randomUUID(), 1.0, 100L)
                .withMultiplied(1.5, 1.25, 1.4);
        assertEquals(1.5, amplified.damageMultiplier(), 1e-9);
        assertEquals(1.25, amplified.speedMultiplier(), 1e-9);
        assertEquals(1.4, amplified.radiusMultiplier(), 1e-9);
        StageContext child = amplified.advance(null, false);
        assertEquals(1.5, child.damageMultiplier(), 1e-9);
        assertEquals(1.4, child.radiusMultiplier(), 1e-9);
    }

    @Test
    void batchRetirementClearsEitherEndpointWithoutRearmingSurvivors() {
        var pairs = new StageInteractionResolver.PairTracker();
        long a = Long.MIN_VALUE, b = 0, c = 1L << 40, d = Long.MAX_VALUE;
        pairs.recordInteraction(a, b, 0, 100);
        pairs.recordInteraction(c, a, 10, 100);
        pairs.recordInteraction(b, c, 0, 100);
        pairs.recordInteraction(d, c, 10, 100);
        pairs.recordInteraction(42, a, 0, 100);
        pairs.clearStages(id -> id == a || id == 42);

        assertTrue(pairs.canInteract(b, a, 101));
        assertTrue(pairs.canInteract(a, c, 101));
        assertTrue(pairs.canInteract(42, a, 101));
        assertFalse(pairs.canInteract(c, d, 109));
        assertTrue(pairs.canInteract(d, c, 110));
        assertFalse(pairs.canInteract(c, b, 1000));
        pairs.clearStages(id -> id == c);
        assertTrue(pairs.isEmpty());
    }

    @Test
    void chainResolverHopsThroughTaggedStageRelayWithUnifiedVisitedGraph() {
        var chain = new DetectorSpec.ChainSpec(
                6.0, 0.5, 3, "", "", Set.of("pylon"), StageInteractionSpec.Relation.ALLY);
        assertTrue(chain.allowsStageRelays());

        List<TargetSelector.Candidate> entities = List.of(
                new TargetSelector.Candidate(101, 0, 0, 0, 1, 1, 1, 1.0, true, 0, false),
                new TargetSelector.Candidate(102, 8.5, 0, 0, 9.5, 1, 1, 1.0, true, 0, false)
        );
        List<ChainResolver.StageRelayNode> relays = List.of(
                new ChainResolver.StageRelayNode(5001L, 4.5, 0.5, 0.5, 0.5)
        );
        List<ChainResolver.StrikeEvent> strikes = new ArrayList<>();

        ChainResolver.resolveChainFromSeed(
                0, 10.0, chain, TargetConditionSpec.DEFAULT, entities, relays, null, strikes);

        // Hop 1: entity 101 -> relay stage 5001 (0 damage, isStageRelay=true)
        // Hop 2: relay stage 5001 -> entity 102 (damage = 10 * 0.5 * 0.5 = 2.5)
        // Hop 3: stops cleanly because both 101 and 5001 are already visited
        assertEquals(2, strikes.size());
        assertTrue(strikes.get(0).isStageRelay());
        assertEquals(5001L, strikes.get(0).stageInstanceId());
        assertEquals(0.0, strikes.get(0).damage(), 1e-9);
        assertEquals(1, strikes.get(0).hop());

        assertFalse(strikes.get(1).isStageRelay());
        assertEquals(102, strikes.get(1).targetId());
        assertEquals(5001L, strikes.get(1).sourceStageInstanceId());
        assertEquals(2.5, strikes.get(1).damage(), 1e-9);
        assertEquals(2, strikes.get(1).hop());
    }
}
