package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.TargetFilter;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SkillBehaviorAndTriggersTest {
    @Test
    void parsesStageCompositionsForZoneBarrierTetherAndMultiStageDrop() {
        SkillSpec zone = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:zone",
                  "cooldown_ticks": 60,
                  "max_charges": 2,
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 10.0 },
                    "detector": { "shape": "CYLINDER", "radius": 4.0 },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 4, "hold_ticks": 40, "fall_ticks": 10, "interval_ticks": 10 },
                    "effects": { "damage": 3.0, "pull_strength": 0.2, "recast_damage": 8.0, "recast_force_strength": 0.9 }
                  },
                  "recast": { "enabled": true, "min_delay_ticks": 5, "end_on_recast": true },
                  "hit_triggers": [
                    { "id": "leech", "action": "HEAL_SELF", "condition": "ON_DAMAGE", "icd_ticks": 10, "value": 1.0, "scale_by_damage": 0.5 },
                    { "id": "refund", "action": "REDUCE_COOLDOWN", "condition": "ON_KILL", "value": 20 }
                  ],
                  "vfx": { "asset": "test:zone_vfx" }
                }
                """);
        assertInstanceOf(SkillMotionSpec.Stationary.class, zone.entryStage().motion());
        assertEquals(2, zone.maxCharges());
        assertTrue(zone.recast().enabled());
        assertEquals(2, zone.hitTriggers().size());
        HitTriggerSpec leech = zone.hitTriggers().getFirst();
        assertEquals(5.0, leech.resolvedAmount(HitOutcome.of(true, 8.0, false)), 1e-9);
        assertEquals(1.0, leech.resolvedAmount(HitOutcome.of(true, 0.0, false)), 1e-9);
        assertEquals(4.0, zone.toAimPreviewSpec().areaRadius(), 1e-9);

        SkillSpec barrier = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:barrier",
                  "stage": {
                    "motion": { "mode": "WALL_FRAME", "cast_distance": 3.5, "wall_width": 6.0, "wall_height": 3.0, "half_thickness": 0.65 },
                    "detector": { "shape": "ORIENTED_WALL" },
                    "cadence": { "mode": "THREE_BEAT", "rise_ticks": 6, "hold_ticks": 60, "fall_ticks": 12, "interval_ticks": 10 },
                    "effects": { "recast_damage": 5.0, "block_projectiles": true, "repel_enemies": true }
                  },
                  "damage_immunity": {
                    "on_cast": {
                      "duration_ticks": 20,
                      "heal_amount": 2.5,
                      "cooldown_reduction_ticks": 15,
                      "reflect_damage": 3.0
                    }
                  },
                  "vfx": { "asset": "test:barrier_vfx" }
                }
                """);
        assertInstanceOf(SkillMotionSpec.WallFrame.class, barrier.entryStage().motion());
        assertEquals(6.0, barrier.toAimPreviewSpec().wallWidth(), 1e-9);
        assertEquals(2.5, barrier.damageImmunity().onCast().reaction().healAmount(), 1e-9);
        assertEquals(15, barrier.damageImmunity().onCast().reaction().cooldownReductionTicks());
        assertEquals(3.0, barrier.damageImmunity().onCast().reaction().reflectDamage(), 1e-9);

        SkillSpec tether = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:tether",
                  "stage": {
                    "motion": { "mode": "LINKED_TETHER", "cast_range": 12.0, "break_range": 16.0 },
                    "detector": { "shape": "LINKED_TARGET" },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 60, "interval_ticks": 10 },
                    "effects": { "damage": 2.0 }
                  },
                  "vfx": { "asset": "test:tether_vfx" }
                }
                """);
        assertInstanceOf(SkillMotionSpec.LinkedTether.class, tether.entryStage().motion());
        assertEquals(12.0, tether.toAimPreviewSpec().range(), 1e-9);

        // Multi-stage skill: GRAVITY arc throw stopping at hover_height = 1.0 -> STATIONARY pull
        SkillSpec drop = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:void_orb_drop",
                  "stages": [
                    {
                      "id": "throw_arc",
                      "motion": {
                        "mode": "GRAVITY",
                        "speed_per_tick": 0.75,
                        "gravity_per_tick": 0.04,
                        "max_range": 24.0,
                        "ground": { "hover_height": 1.0, "stop_at_hover": true }
                      },
                      "transitions": {
                        "on_ground_hover": { "to": "black_hole_pull", "signal": "activate" },
                        "on_block_hit": { "to": "black_hole_pull", "signal": "activate" }
                      }
                    },
                    {
                      "id": "black_hole_pull",
                      "on_enter_vfx_signal": "activate",
                      "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 100, "interval_ticks": 20 },
                      "effects": { "damage": 3.0, "pull_strength": 0.35 }
                    }
                  ],
                  "vfx": { "asset": "runrender:void_orb_drop" }
                }
                """);
        assertEquals(2, drop.stages().size());
        assertEquals(AimPreviewSpec.PreviewTrajectory.GRAVITY, drop.toAimPreviewSpec().trajectory());
        assertTrue(drop.toAimPreviewSpec().stopAtHover());
        assertEquals(1.0, drop.toAimPreviewSpec().hoverHeight(), 1e-9);
    }

    @Test
    void rejectsZeroTickStageCyclesAndInvalidModuleCombinationsAtParse() {
        // Zero-tick cycle: on_expire -> a -> on_expire -> b -> a
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:cycle",
                  "stages": [
                    {
                      "id": "a",
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.0, "max_range": 5.0 },
                      "transitions": { "on_expire": "b" }
                    },
                    {
                      "id": "b",
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.0, "max_range": 5.0 },
                      "transitions": { "on_expire": "a" }
                    }
                  ],
                  "vfx": { "asset": "test:fx" }
                }
                """));

        // Unknown transition target
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:missing_target",
                  "stage": {
                    "motion": { "mode": "STRAIGHT" },
                    "transitions": { "on_expire": "nonexistent" }
                  },
                  "vfx": { "asset": "test:fx" }
                }
                """));

        // STATIONARY cannot use stop_at_hover
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_stationary_hover",
                  "stage": {
                    "motion": { "mode": "STATIONARY", "ground": { "stop_at_hover": true } }
                  },
                  "vfx": { "asset": "test:fx" }
                }
                """));

        // Legacy v1 rejected loudly
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                { "schema_version": 1, "id": "test:legacy", "vfx": { "asset": "test:fx" } }
                """));

        // Unknown on_kill target rejected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:bad_on_kill",
                  "stage": {
                    "motion": { "mode": "STRAIGHT" },
                    "transitions": { "on_kill": "missing_stage" }
                  },
                  "vfx": { "asset": "test:fx" }
                }
                """));

        // Zero-tick cycle via on_kill rejected
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:kill_cycle",
                  "stages": [
                    {
                      "id": "a",
                      "motion": { "mode": "STRAIGHT" },
                      "transitions": { "on_kill": "b" }
                    },
                    {
                      "id": "b",
                      "motion": { "mode": "STRAIGHT" },
                      "transitions": { "on_kill": "a" }
                    }
                  ],
                  "vfx": { "asset": "test:fx" }
                }
                """));

        // Valid multi-stage with on_kill parsed cleanly
        SkillSpec chain = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:kill_chain",
                  "stages": [
                    {
                      "id": "slash",
                      "motion": { "mode": "CASTER_ATTACHED", "range": 5.0 },
                      "detector": { "shape": "CONE_SWEEP", "half_angle_deg": 60.0 },
                      "transitions": { "on_kill": { "to": "blood_burst", "signal": "burst" } }
                    },
                    {
                      "id": "blood_burst",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 4.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 10 },
                      "effects": { "damage": 6.0 }
                    }
                  ],
                  "vfx": { "asset": "test:fx" }
                }
                """);
        assertEquals("blood_burst", chain.entryStage().transitions().onKill().nextStageId());
        assertEquals("burst", chain.entryStage().transitions().onKill().vfxSignal());
    }

    @Test
    void targetFilterSupportsSelfAndAlliesUnderPvpOffWithoutChangingLegacyModes() {
        var selfFacts = new TargetFilter.TargetFacts(true, true, false, false, false, true, false, false, true, false);
        var allyPlayerPvpOff = new TargetFilter.TargetFacts(false, true, false, false, false, true, false, false, true, false);
        var hostilePlayerPvpOff = new TargetFilter.TargetFacts(false, true, false, false, false, false, false, true, true, false);
        var hostileMob = new TargetFilter.TargetFacts(false, true, false, false, false, false, false, true, false, true);

        var selfOnly = TargetFilter.defaultsFor(TargetFilter.Mode.SELF_ONLY);
        var allyOnly = TargetFilter.defaultsFor(TargetFilter.Mode.ALLY_ONLY);
        var allyAndSelf = TargetFilter.defaultsFor(TargetFilter.Mode.ALLY_AND_SELF);
        var legacyNonAlly = TargetFilter.DEFAULT;

        assertTrue(selfOnly.allowsSelf());
        assertTrue(selfOnly.allows(selfFacts));
        assertFalse(selfOnly.allows(allyPlayerPvpOff));
        assertFalse(selfOnly.allows(hostileMob));

        assertFalse(allyOnly.allowsSelf());
        assertFalse(allyOnly.allows(selfFacts));
        assertTrue(allyOnly.allows(allyPlayerPvpOff));
        assertFalse(allyOnly.allows(hostilePlayerPvpOff));

        assertTrue(allyAndSelf.allowsSelf());
        assertTrue(allyAndSelf.allows(selfFacts));
        assertTrue(allyAndSelf.allows(allyPlayerPvpOff));
        assertFalse(allyAndSelf.allows(hostilePlayerPvpOff));

        assertFalse(legacyNonAlly.allowsSelf());
        assertFalse(legacyNonAlly.allows(selfFacts));
        assertFalse(legacyNonAlly.allows(allyPlayerPvpOff));
        assertFalse(legacyNonAlly.allows(hostilePlayerPvpOff));
        assertTrue(legacyNonAlly.allows(hostileMob));
    }

    @Test
    void stageContextPropagatesAcrossTransitionsAndRespectsMaxSpawnDepthAndExclusion() {
        UUID castId = UUID.randomUUID();
        UUID hitTarget1 = UUID.randomUUID();
        UUID killTarget2 = UUID.randomUUID();

        StageContext ctx0 = StageContext.root(castId, 0.75, 100L);
        assertEquals(0, ctx0.spawnDepth());
        assertEquals(0.75, ctx0.chargeRatio(), 1e-9);
        assertFalse(ctx0.shouldExclude(hitTarget1));

        StageContext ctx1 = ctx0.advance(hitTarget1, true);
        assertEquals(castId, ctx1.castId());
        assertEquals(0.75, ctx1.chargeRatio(), 1e-9);
        assertEquals(1, ctx1.spawnDepth());
        assertEquals(100L, ctx1.originTick());
        assertTrue(ctx1.shouldExclude(hitTarget1));
        assertFalse(ctx1.shouldExclude(killTarget2));

        StageContext ctx2 = ctx1.advance(killTarget2, false);
        assertEquals(castId, ctx2.castId());
        assertEquals(2, ctx2.spawnDepth());
        assertFalse(ctx2.shouldExclude(hitTarget1));
        assertFalse(ctx2.shouldExclude(killTarget2));

        StageContext cursor = ctx0;
        for (int i = 0; i < StageContext.DEFAULT_MAX_SPAWN_DEPTH; i++) {
            cursor = cursor.advance(null, false);
        }
        assertFalse(cursor.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH));
        cursor = cursor.advance(null, false);
        assertTrue(cursor.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH));

        SkillSpec excludedSpec = SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "test:exclude_trigger",
                  "target_filter": { "mode": "ALLY_AND_SELF" },
                  "stages": [
                    {
                      "id": "bolt",
                      "motion": { "mode": "STRAIGHT" },
                      "transitions": {
                        "on_entity_hit": { "to": "burst", "signal": "pop", "exclude_trigger_target": true }
                      }
                    },
                    {
                      "id": "burst",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 10, "interval_ticks": 5 }
                    }
                  ],
                  "vfx": { "asset": "test:fx" }
                }
                """);
        assertEquals(TargetFilter.Mode.ALLY_AND_SELF, excludedSpec.targetFilter().mode());
        assertTrue(excludedSpec.entryStage().transitions().onEntityHit().excludeTriggerTarget());
    }
}
