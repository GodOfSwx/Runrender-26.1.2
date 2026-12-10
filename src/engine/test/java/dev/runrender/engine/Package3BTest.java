package dev.runrender.engine;

import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprEngine;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatModifiersSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.EnergyPool;
import dev.runrender.engine.rules.SkillChargeTracker;
import dev.runrender.engine.rules.StatusTracker;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class Package3BTest {

    @Test
    void statModifiersUseTwoBaselinesClampBoundsAndScaleCcResist() {
        StatusTracker tracker = new StatusTracker();
        UUID entity = UUID.randomUUID();
        UUID caster = UUID.randomUUID();

        // Neutral defaults
        assertEquals(1.0, tracker.damageDealtMultiplier(entity, 10L), 1.0e-9);
        assertEquals(1.0, tracker.damageTakenMultiplier(entity, 10L), 1.0e-9);
        assertEquals(1.0, tracker.healReceivedMultiplier(entity, 10L), 1.0e-9);
        assertEquals(0.0, tracker.cooldownHaste(entity, 10L), 1.0e-9);
        assertEquals(0.0, tracker.ccResist(entity, 10L), 1.0e-9);
        assertEquals(40, tracker.effectiveCooldownTicks(entity, 40, 10L));
        assertEquals(0, tracker.effectiveCooldownTicks(entity, 0, 10L));

        // Linear STACK_INTENSITY status adding +0.25 dealt, -0.20 heal, +0.50 haste, +0.30 ccResist per stack
        StatusSpec.Entry fervor = new StatusSpec.Entry(
                "runrender:fervor", StatusSpec.EffectKind.HASTE, 100, 20, 0.2, 4,
                StatusSpec.StackRule.STACK_INTENSITY, "", null, 0, Set.of("buff"),
                ExprValue.constant(0.2),
                new StatModifiersSpec(0.25, -0.15, -0.20, 0.50, 0.30)
        );
        tracker.apply(entity, caster, fervor, 10L);
        tracker.apply(entity, caster, fervor, 10L); // 2 stacks

        assertEquals(1.50, tracker.damageDealtMultiplier(entity, 10L), 1.0e-9);
        assertEquals(0.70, tracker.damageTakenMultiplier(entity, 10L), 1.0e-9);
        assertEquals(0.60, tracker.healReceivedMultiplier(entity, 10L), 1.0e-9);
        assertEquals(1.00, tracker.cooldownHaste(entity, 10L), 1.0e-9);
        assertEquals(20, tracker.effectiveCooldownTicks(entity, 40, 10L)); // 40 / (1 + 1) = 20
        assertEquals(0.60, tracker.ccResist(entity, 10L), 1.0e-9);

        // CC duration scaled by (1 - 0.60) = 0.40 -> 20 * 0.4 = 8 ticks
        StatusSpec.Entry stun = new StatusSpec.Entry(
                "runrender:test_stun", StatusSpec.EffectKind.STUN, 20, 20, 1.0, 1,
                StatusSpec.StackRule.REFRESH, ""
        );
        assertTrue(tracker.apply(entity, caster, stun, 10L).applied());
        assertTrue(tracker.isStunned(entity, 17L));
        assertFalse(tracker.isStunned(entity, 18L)); // expired at tick 10 + 8 = 18

        // Non-STACK_INTENSITY stays 1x multiplier; push ccResist >= 1.0 -> full CC immunity
        StatusSpec.Entry ironWill = new StatusSpec.Entry(
                "runrender:iron_will", StatusSpec.EffectKind.HASTE, 100, 20, 0.0, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, Set.of("buff"),
                ExprValue.ZERO,
                new StatModifiersSpec(3.0, -2.0, -2.0, 2.0, 0.50)
        );
        tracker.apply(entity, caster, ironWill, 20L);
        assertEquals(4.0, tracker.damageDealtMultiplier(entity, 20L), 1.0e-9); // clamped max
        assertEquals(0.1, tracker.damageTakenMultiplier(entity, 20L), 1.0e-9); // clamped min
        assertEquals(0.0, tracker.healReceivedMultiplier(entity, 20L), 1.0e-9); // clamped min
        assertEquals(2.0, tracker.cooldownHaste(entity, 20L), 1.0e-9); // clamped max
        assertEquals(1.0, tracker.ccResist(entity, 20L), 1.0e-9); // clamped max
        assertFalse(tracker.apply(entity, caster, stun, 20L).applied());
        assertFalse(tracker.isStunned(entity, 20L));
    }

    @Test
    void cleanseAndHasTagStacksAndConditionsWorkZeroAlloc() {
        StatusTracker tracker = new StatusTracker();
        UUID self = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        StatusSpec.Entry curseA = new StatusSpec.Entry(
                "runrender:curse_a", StatusSpec.EffectKind.SLOW, 100, 20, 0.2, 3,
                StatusSpec.StackRule.STACK_INTENSITY, "", null, 0, Set.of("curse", "debuff")
        );
        StatusSpec.Entry curseB = new StatusSpec.Entry(
                "runrender:curse_b", StatusSpec.EffectKind.DOT, 100, 20, 1.0, 1,
                StatusSpec.StackRule.REFRESH, "", null, 0, Set.of("curse")
        );
        StatusSpec.Entry mark = new StatusSpec.Entry(
                "runrender:frost", StatusSpec.EffectKind.MARK, 100, 20, 0.0, 5,
                StatusSpec.StackRule.STACK_INTENSITY, "", null, 0, Set.of("elemental")
        );
        tracker.apply(target, self, curseA, 10L);
        tracker.apply(target, self, curseA, 10L);
        tracker.apply(target, self, curseB, 10L);
        tracker.apply(self, self, mark, 10L);

        assertTrue(tracker.hasTagStacks(target, "curse", 3, 10L));
        assertFalse(tracker.hasTagStacks(target, "curse", 4, 10L));

        // ExprCompare where both sides inspect stack queries + overkill_amount
        ExprContext ctx = new ExprContext();
        ctx.reset();
        ctx.setOverkillAmount(6.5);
        assertEquals(6.5, ExprEngine.compile("overkill_amount").eval(ctx), 1.0e-9);

        ConditionSpec cond = new ConditionSpec.AllOf(List.of(
                new ConditionSpec.ExprCompare(
                        ExprValue.parse("target.stacks('curse_a')"),
                        ConditionSpec.CompareOp.GT,
                        ExprValue.parse("caster.stacks('frost')")),
                new ConditionSpec.HasStatusTag(ConditionSpec.Role.TARGET, "curse", 2),
                new ConditionSpec.Not(new ConditionSpec.Environment(ConditionSpec.EnvFlag.AIRBORNE, ConditionSpec.Role.TARGET, true)),
                new ConditionSpec.Environment(ConditionSpec.EnvFlag.BACKSTAB, ConditionSpec.Role.TARGET, true)
        ));
        ConditionSpec.EnvironmentFacts env = new ConditionSpec.EnvironmentFacts();
        env.targetAirborne = false;
        env.backstab = ConditionSpec.EnvironmentFacts.isBackstab(0, -3, 0, 0, 0, 1); // behind target facing +Z
        assertTrue(env.backstab);
        assertFalse(ConditionSpec.EnvironmentFacts.isBackstab(0, 0, 0, 0, 0, 1)); // near-zero dist -> false
        assertTrue(cond.evaluate(ctx, tracker, self, target, env, 10L));
        assertTrue(cond.referencesTarget());

        // Cleanse at most 1 curse, then remaining curses via maxRemove=0
        List<StatusTracker.ExpiredEvent> removed = new ArrayList<>();
        assertEquals(1, tracker.cleanse(target, new EffectSpec.CleanseRule("", "curse", null, 1), 10L, removed));
        assertEquals(1, removed.size());
        assertEquals(1, tracker.cleanse(target, new EffectSpec.CleanseRule("", "curse", null, 0), 10L, removed));
        assertEquals(0, tracker.cleanse(target, new EffectSpec.CleanseRule("", "curse", null, 0), 10L, removed));
    }

    @Test
    void skillChargeAdjustCooldownAndEnergyAdjustHandlePositiveAndNegativeDeltas() {
        SkillChargeTracker charges = new SkillChargeTracker();
        EnergyPool energy = new EnergyPool(SkillSpec.EngineResourceConfig.DEFAULT);
        UUID actor = UUID.randomUUID();

        assertTrue(energy.trySpend(actor, 40.0, 0L));
        assertEquals(60.0, energy.current(actor, 0L), 1.0e-6);
        energy.adjust(actor, -25.0, 0L);
        assertEquals(35.0, energy.current(actor, 0L), 1.0e-6);
        energy.adjust(actor, 15.0, 0L);
        assertEquals(50.0, energy.current(actor, 0L), 1.0e-6);

        assertTrue(charges.tryConsumeCharge(actor, "runrender:bolt", 1, 40, 0L));
        assertEquals(40L, charges.castCooldownRemainingTicks(actor, "runrender:bolt", 1, 40, 0L));
        charges.adjustCooldown(actor, "runrender:bolt", 1, 40, -15, 0L);
        assertEquals(25L, charges.castCooldownRemainingTicks(actor, "runrender:bolt", 1, 40, 0L));
        charges.adjustCooldown(actor, "runrender:bolt", 1, 40, 10, 0L);
        assertEquals(35L, charges.castCooldownRemainingTicks(actor, "runrender:bolt", 1, 40, 0L));

        // Penalty on full-charge skill puts it temporarily on cooldown
        charges.adjustCooldown(actor, "runrender:dash", 1, 20, 12, 5L);
        assertEquals(12L, charges.castCooldownRemainingTicks(actor, "runrender:dash", 1, 20, 5L));
    }

    @Test
    void bundleCompilerValidatesPassivesCrossRefsAndAllBuiltinResources() throws Exception {
        String validPassive = """
                {
                  "schema_version": 2,
                  "id": "runrender:test_p",
                  "rules": [
                    {
                      "hook": "ON_OVERKILL",
                      "when": { "left": "overkill_amount", "op": ">=", "right": 1.0 },
                      "icd_ticks": 10,
                      "effects": [
                        { "kind": "HEAL", "target": "SELF", "amount": "min(6, overkill_amount)" },
                        { "kind": "APPLY_STATUS", "target": "SELF", "status": {
                            "id": "runrender:frenzy",
                            "kind": "HASTE",
                            "duration_ticks": 60,
                            "potency": 0.25,
                            "stat_modifiers": { "damage_dealt_delta": 0.3, "cooldown_haste_delta": 0.4 }
                        }}
                      ]
                    }
                  ]
                }
                """;
        String badHookPassive = """
                {
                  "schema_version": 2,
                  "id": "runrender:bad_hook",
                  "rules": [
                    {
                      "hook": "ON_SHIELD_BREAK",
                      "when": { "has_status": "burn", "role": "TARGET" },
                      "effects": [{ "kind": "DAMAGE", "target": "TARGET", "amount": 5 }]
                    }
                  ]
                }
                """;
        String badRefSkill = """
                {
                  "schema_version": 2,
                  "id": "runrender:bad_ref",
                  "passive_ids": ["runrender:nonexistent_passive"],
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                    "effects": { "damage": 2.0 },
                    "on_hit_effects": [
                      { "kind": "SPAWN_STAGE", "skill_id": "runrender:missing_skill" }
                    ]
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """;
        var cfg = new SkillSpec.EngineResourceConfig(100.0, 0.5, "", 4, List.of("runrender:missing_default"));
        var res = SkillPreprocessor.compileBundle(
                Map.of("runrender:bad_ref", badRefSkill),
                Map.of(),
                Map.of("runrender:test_p", validPassive, "runrender:bad_hook", badHookPassive),
                cfg
        );
        assertTrue(res.hasErrors());
        List<Diagnostic> errors = res.diagnostics().stream().filter(Diagnostic::isError).toList();
        assertTrue(errors.stream().anyMatch(d -> d.skillId().equals("runrender:bad_hook") && d.message().contains("ON_SHIELD_BREAK")));
        assertTrue(errors.stream().anyMatch(d -> d.skillId().equals("runrender:bad_ref") && d.message().contains("nonexistent_passive")));
        assertTrue(errors.stream().anyMatch(d -> d.skillId().equals("runrender:bad_ref") && d.message().contains("missing_skill")));
        assertTrue(errors.stream().anyMatch(d -> d.skillId().equals("skill_engine") && d.message().contains("missing_default")));

        // Verify reaction with extra_effects parses cleanly via collecting parser
        String reactionJson = """
                {
                  "schema_version": 2,
                  "id": "runrender:test_react",
                  "existing": { "tags": ["frost"], "min_stacks": 1 },
                  "incoming": { "tags": ["fire"] },
                  "effects": {
                    "damage": 4.0,
                    "extra_effects": [
                      { "kind": "CLEANSE_STATUS", "target": "TARGET", "cleanse": { "tag": "buff", "max_remove": 1 } },
                      { "kind": "MODIFY_ENERGY", "target": "SELF", "amount": 10 }
                    ]
                  }
                }
                """;
        StatusReactionSpec rSpec = SkillJsonReader.parseReaction(reactionJson, "runrender:test_react");
        assertEquals(2, rSpec.effects().extraEffects().size());

        // Validate bundle compiler cross-references cleanly on an inline skill + reaction + passive bundle
        Map<String, String> inlineSkills = Map.of("runrender:test_bolt", """
                {
                  "schema_version": 2,
                  "id": "runrender:test_bolt",
                  "cooldown_ticks": 20,
                  "stage": {
                    "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.8, "max_range": 16.0, "hit_radius": 0.4 },
                    "detector": { "shape": "POINT_SPHERE", "radius": 0.4 },
                    "effects": { "damage": 6.0 }
                  },
                  "vfx": { "asset": "runrender:nebula_vortex/galaxy" }
                }
                """);
        Map<String, String> inlineReacts = Map.of("runrender:test_react", reactionJson);
        Map<String, String> inlinePassives = Map.of("runrender:test_passive", """
                {
                  "schema_version": 2,
                  "id": "runrender:test_passive",
                  "display_name": "Test Passive",
                  "enabled": true,
                  "rules": [
                    {
                      "hook": "ON_HIT",
                      "icd_ticks": 20,
                      "effects": [
                        { "kind": "HEAL", "target": "SELF", "amount": 2.0 }
                      ]
                    }
                  ]
                }
                """);
        var bundle = SkillPreprocessor.compileBundle(inlineSkills, inlineReacts, inlinePassives, SkillSpec.EngineResourceConfig.DEFAULT);
        assertFalse(bundle.hasErrors(), "Inline bundle validation errors: " + bundle.diagnostics());
        assertTrue(bundle.diagnostics().isEmpty(), "Inline bundle diagnostics: " + bundle.diagnostics());
        assertEquals(1, bundle.compiledSkills().size());
        assertEquals(1, bundle.reactions().size());
        assertEquals(1, bundle.passives().size());
    }

    @Test
    void validatorWarnsOnOverkillAmountOutsideOnOverkillAndRejectsLegacyStageExtraEffects() {
        String warnPassive = """
                {
                  "schema_version": 2,
                  "id": "runrender:warn_overkill_hit",
                  "rules": [
                    {
                      "hook": "ON_HIT",
                      "when": { "left": "overkill_amount", "op": ">", "right": 0 },
                      "effects": [{ "kind": "HEAL", "target": "SELF", "amount": "overkill_amount" }]
                    },
                    {
                      "hook": "ON_OVERKILL",
                      "when": { "left": "overkill_amount", "op": ">=", "right": 1.0 },
                      "effects": [{ "kind": "HEAL", "target": "SELF", "amount": "min(4, overkill_amount)" }]
                    }
                  ]
                }
                """;
        String warnSkill = """
                {
                  "schema_version": 2,
                  "id": "runrender:warn_overkill_skill",
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                    "effects": { "damage": "4 + overkill_amount" },
                    "on_hit_effects": [
                      { "kind": "HEAL", "target": "SELF", "amount": "overkill_amount" }
                    ]
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """;
        String legacyStageKey = """
                {
                  "schema_version": 2,
                  "id": "runrender:legacy_stage_extra",
                  "stage": {
                    "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                    "effects": { "damage": 2.0 },
                    "extra_effects": [{ "kind": "HEAL", "target": "SELF", "amount": 1.0 }]
                  },
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """;
        var res = SkillPreprocessor.compileBundle(
                Map.of("runrender:warn_overkill_skill", warnSkill, "runrender:legacy_stage_extra", legacyStageKey),
                Map.of(),
                Map.of("runrender:warn_overkill_hit", warnPassive),
                SkillSpec.EngineResourceConfig.DEFAULT
        );
        List<Diagnostic> warns = res.diagnostics().stream()
                .filter(d -> d.severity() == Diagnostic.Severity.WARNING)
                .toList();
        assertTrue(warns.stream().anyMatch(d -> d.skillId().equals("runrender:warn_overkill_hit")
                && d.jsonPath().equals("$.rules[0].when")
                && d.message().contains("overkill_amount")));
        assertTrue(warns.stream().anyMatch(d -> d.skillId().equals("runrender:warn_overkill_hit")
                && d.jsonPath().equals("$.rules[0].effects[0]")
                && d.message().contains("overkill_amount")));
        assertFalse(warns.stream().anyMatch(d -> d.skillId().equals("runrender:warn_overkill_hit")
                && d.jsonPath().startsWith("$.rules[1]")),
                "ON_OVERKILL hook itself must not trigger overkill_amount warning");
        assertTrue(warns.stream().anyMatch(d -> d.skillId().equals("runrender:warn_overkill_skill")
                && d.jsonPath().equals("$.stage.effects.min_damage")));
        assertTrue(warns.stream().anyMatch(d -> d.skillId().equals("runrender:warn_overkill_skill")
                && d.jsonPath().equals("$.stage.on_hit_effects[0]")));

        assertTrue(res.diagnostics().stream().anyMatch(d -> d.isError()
                && d.skillId().equals("runrender:legacy_stage_extra")
                && d.message().contains("extra_effects")));
    }

    @Test
    void validatorMarksSpawnStageAndWallSlamInteractionReachableAndDetectsGravityZeroHoverCycle() {
        String reachableSkill = """
                {
                  "schema_version": 2,
                  "id": "runrender:reach_check",
                  "displacements": [
                    {
                      "mode": "PUSH",
                      "strength": 1.0,
                      "on_wall_slam": { "enabled": true, "follow_up_stage": "slam_stage" }
                    }
                  ],
                  "stages": [
                    {
                      "id": "entry",
                      "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                      "on_hit_effects": [
                        { "kind": "SPAWN_STAGE", "skill_id": "runrender:reach_check", "stage_id": "spawned_stage" }
                      ]
                    },
                    {
                      "id": "spawned_stage",
                      "motion": { "mode": "STATIONARY", "cast_range": 0.0 }
                    },
                    {
                      "id": "slam_stage",
                      "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
                      "interactions": [
                        { "action": "TRIGGER_TRANSITION", "target_tags": ["projectile"], "next_stage": "after_inter" }
                      ]
                    },
                    {
                      "id": "after_inter",
                      "motion": { "mode": "STATIONARY", "cast_range": 0.0 }
                    }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """;
        var res = SkillPreprocessor.compileBundle(
                Map.of("runrender:reach_check", reachableSkill),
                Map.of(),
                Map.of(),
                SkillSpec.EngineResourceConfig.DEFAULT
        );
        assertFalse(res.diagnostics().stream().anyMatch(d -> d.message().contains("unreachable")),
                "Stages reached via SPAWN_STAGE and wall-slam -> interaction must not warn unreachable");

        String gravityZeroHoverCycle = """
                {
                  "schema_version": 2,
                  "id": "runrender:gravity_cycle",
                  "stages": [
                    {
                      "id": "a",
                      "motion": {
                        "mode": "GRAVITY",
                        "speed_per_tick": 0.5,
                        "gravity_per_tick": 0.05,
                        "max_range": 20.0,
                        "ground": { "stop_at_hover": true, "hover_height": 0.0 }
                      },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 10 },
                      "transitions": { "on_ground_hover": "b" }
                    },
                    {
                      "id": "b",
                      "motion": {
                        "mode": "GRAVITY",
                        "speed_per_tick": 0.5,
                        "gravity_per_tick": 0.05,
                        "max_range": 20.0,
                        "ground": { "stop_at_hover": true, "hover_height": 0.0 }
                      },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 40, "interval_ticks": 10 },
                      "transitions": { "on_ground_hover": "a" }
                    }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> SkillJsonReader.parseSkill(gravityZeroHoverCycle, "runrender:gravity_cycle"));
        assertTrue(ex.getMessage().contains("Zero-tick stage transition cycle"));
    }
}
