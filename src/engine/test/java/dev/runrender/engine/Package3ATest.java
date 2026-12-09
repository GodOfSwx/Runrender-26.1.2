package dev.runrender.engine;

import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprEngine;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.StatusTracker;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class Package3ATest {

    @Test
    void exprEngineEvaluatesOperatorsFunctionsStacksAndSafetyClampsZeroAlloc() {
        ExprContext ctx = new ExprContext();
        ctx.reset();
        ctx.setStageParams(0.5, 1.5, 1.0, 1.25, 2);
        ctx.setCaster(14.0, 20.0, 60.0);
        ctx.setTarget(12.0, 20.0, 4.0);

        ExprEngine.Compiled c = ExprEngine.compile(
                "lerp(8, 20, charge_ratio) + (target.missing_hp * 0.5) - clamp(target.distance, 1, 3) + 2^3 + abs(-2)");
        // lerp(8,20,0.5)=14; missing_hp=8 -> +4; clamp(4,1,3)=3 -> -3; +8; +2 = 25
        assertEquals(25.0, c.eval(ctx), 1.0e-9);
        assertEquals(ExprContext.FAULT_NONE, ctx.lastFaultMask());
        assertTrue(c.usesTarget());

        // Single-quoted & double-quoted stacks queries
        ExprEngine.Compiled stacksExpr = ExprEngine.compile(
                "10 + target.stacks('runrender:frost') * 2.5 + caster.stacks(\"focus\") * 1.5");
        assertEquals(2, stacksExpr.stackQueryCount());
        assertFalse(stacksExpr.stackIsCaster(0));
        assertEquals("runrender:frost", stacksExpr.stackPrimaryId(0));
        assertEquals("frost", stacksExpr.stackAltId(0));
        assertTrue(stacksExpr.stackIsCaster(1));
        assertEquals("focus", stacksExpr.stackPrimaryId(1));
        assertEquals("runrender:focus", stacksExpr.stackAltId(1));

        ctx.setStackValue(0, 3);
        ctx.setStackValue(1, 2);
        assertEquals(10.0 + 3 * 2.5 + 2 * 1.5, stacksExpr.eval(ctx), 1.0e-9);

        // Floor, ceil, round, min, max, sqrt, sin, cos, pow, unary negation + right-associative pow
        assertEquals(-4.0, ExprEngine.compile("-2^2").eval(ctx), 1.0e-9);
        assertEquals(256.0, ExprEngine.compile("2^2^3").eval(ctx), 1.0e-9);
        assertEquals(5.0, ExprEngine.compile("floor(3.9) + ceil(1.1) + min(4, max(0, round(0.4)))").eval(ctx), 1.0e-9);
        assertEquals(3.0, ExprEngine.compile("sqrt(9) + sin(0) * cos(0) + pow(2, 0) - 1").eval(ctx), 1.0e-9);

        // Safety guards: div zero, negative sqrt, invalid clamp range -> clamp to 0.0 + fault mask
        ExprEngine.Compiled divZero = ExprEngine.compile("10 / (2 - 2)");
        assertEquals(0.0, divZero.eval(ctx), 1.0e-9);
        assertTrue((ctx.lastFaultMask() & ExprContext.FAULT_DIV_ZERO) != 0);

        ExprEngine.Compiled negSqrt = ExprEngine.compile("sqrt(-4)");
        assertEquals(0.0, negSqrt.eval(ctx), 1.0e-9);
        assertTrue((ctx.lastFaultMask() & ExprContext.FAULT_SQRT_NEG) != 0);

        ExprEngine.Compiled badClamp = ExprEngine.compile("clamp(5, 10, 2)");
        assertEquals(0.0, badClamp.eval(ctx), 1.0e-9);
        assertTrue((ctx.lastFaultMask() & ExprContext.FAULT_CLAMP_RANGE) != 0);
    }

    @Test
    void statusTrackerReportsStacksForAnyStatusKindAndDynamicPotency() {
        StatusTracker tracker = new StatusTracker();
        UUID target = UUID.randomUUID();
        UUID caster = UUID.randomUUID();

        StatusSpec.Entry frostSlow = new StatusSpec.Entry(
                "runrender:frost_tag", StatusSpec.EffectKind.SLOW, 60, 20, 0.25, 5,
                StatusSpec.StackRule.STACK_INTENSITY, "");
        tracker.apply(target, caster, frostSlow, 0.40, 10L);
        tracker.apply(target, caster, frostSlow, 0.50, 12L);

        assertEquals(2, tracker.statusStacks(target, "runrender:frost_tag", 15L));
        assertEquals(2, tracker.statusStacks(target, "frost_tag", "runrender:frost_tag", 15L));
        assertEquals(0.50, 1.0 - tracker.effectiveMoveMultiplier(target, 15L), 1.0e-9);

        // Slow potency clamped <= 0.99 (move multiplier floor 0.05) and Haste potency clamped <= 3.0 even via dynamic override
        tracker.apply(target, caster, frostSlow, 2.5, 20L);
        assertEquals(0.05, tracker.effectiveMoveMultiplier(target, 20L), 1.0e-9);

        StatusSpec.Entry haste = new StatusSpec.Entry(
                "runrender:speed", StatusSpec.EffectKind.HASTE, 60, 20, 0.5, 1,
                StatusSpec.StackRule.HIGHEST, "");
        UUID hasteTarget = UUID.randomUUID();
        tracker.apply(hasteTarget, caster, haste, 8.0, 20L);
        assertEquals(4.0, tracker.effectiveMoveMultiplier(hasteTarget, 20L), 1.0e-9);
    }

    @Test
    void preprocessorHandlesAbstractExtendsStagesMergeByIdAndTypedVariables() {
        Map<String, String> pack = new LinkedHashMap<>();
        pack.put("test:base", """
                {
                  "schema_version": 2,
                  "id": "test:base",
                  "abstract": true,
                  "variables": {
                    "base_cd": 30,
                    "base_dmg": 6,
                    "orb_asset": "runrender:arcane_lance"
                  },
                  "cooldown_ticks": "${base_cd}",
                  "stages": [
                    {
                      "id": "bolt",
                      "motion": { "mode": "STRAIGHT", "speed_per_tick": 1.5, "max_range": 18.0, "hit_radius": 0.5 },
                      "detector": { "shape": "POINT_SPHERE", "radius": 0.0 },
                      "effects": { "damage": "${base_dmg} + target.missing_hp * 0.25" },
                      "transitions": { "on_block_hit": "aftermath" }
                    },
                    {
                      "id": "aftermath",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 10 },
                      "effects": { "damage": 2.0 }
                    }
                  ],
                  "vfx": { "asset": "${orb_asset}" }
                }
                """);
        pack.put("test:child", """
                {
                  "extends": "test:base",
                  "variables": {
                    "base_dmg": 10
                  },
                  "stages": [
                    {
                      "id": "bolt",
                      "effects": { "heal": "2 + caster.missing_hp * 0.1" }
                    },
                    {
                      "id": "finale",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": 2.0 },
                      "cadence": { "mode": "PERIODIC", "duration_ticks": 10, "interval_ticks": 5 },
                      "effects": { "damage": 5.0 }
                    }
                  ]
                }
                """);

        SkillPreprocessor.CompileResult res = SkillPreprocessor.compileCatalog(pack);
        assertFalse(res.hasErrors(), "Unexpected errors: " + res.diagnostics());
        assertFalse(res.compiledSkills().containsKey("test:base"), "abstract template must stay out of compiled catalog");
        assertTrue(res.compiledSkills().containsKey("test:child"));

        SkillSpec child = res.compiledSkills().get("test:child").spec();
        assertEquals(30, child.cooldownTicks());
        assertEquals(3, child.stages().size());
        assertEquals("bolt", child.stages().get(0).id());
        assertEquals("aftermath", child.stages().get(1).id());
        assertEquals("finale", child.stages().get(2).id());
        assertFalse(child.stages().get(0).effects().minDamageExpr().isConstant());
        assertTrue(child.stages().get(0).effects().hasAnyHeal());

        ExprContext ctx = new ExprContext();
        ctx.reset();
        ctx.setTarget(12.0, 20.0, 2.0); // missing = 8 -> 10 + 8*0.25 = 12.0
        assertEquals(12.0, child.stages().get(0).effects().evalDamage(ctx, 0.0), 1.0e-9);
        ctx.setCaster(10.0, 20.0, 50.0); // missing = 10 -> 2 + 1 = 3.0
        assertEquals(3.0, child.stages().get(0).effects().evalHeal(ctx), 1.0e-9);

        // Expect 1 WARNING for unreachable 'finale' stage
        assertTrue(res.diagnostics().stream().anyMatch(
                d -> d.severity() == Diagnostic.Severity.WARNING && d.jsonPath().contains("stages[2]")));
    }

    @Test
    void validatorCollectsMultipleErrorsAndWarningsAndDetectsCycles() {
        Map<String, String> brokenPack = new LinkedHashMap<>();
        brokenPack.put("test:cyc_a", """
                { "schema_version": 2, "extends": "test:cyc_b", "stage": { "motion": { "mode": "STATIONARY" } }, "vfx": { "asset": "test:vfx" } }
                """);
        brokenPack.put("test:cyc_b", """
                { "schema_version": 2, "extends": "test:cyc_a", "stage": { "motion": { "mode": "STATIONARY" } }, "vfx": { "asset": "test:vfx" } }
                """);
        brokenPack.put("test:missing_parent", """
                { "schema_version": 2, "extends": "test:no_such_parent", "stage": { "motion": { "mode": "STATIONARY" } }, "vfx": { "asset": "test:vfx" } }
                """);
        brokenPack.put("test:multi_error", """
                {
                  "schema_version": 2,
                  "variables": { "x": "${y}", "y": "${x}" },
                  "cooldown_ticks": "target.hp * 2",
                  "energy_cost": "unknown_symbol + 1",
                  "stages": [
                    {
                      "id": "s0",
                      "motion": { "mode": "STATIONARY" },
                      "detector": { "shape": "POINT_SPHERE", "radius": "3 * radius_mult" },
                      "effects": { "min_damage": 12, "max_damage": 5, "end_pop_damage": "4 * damage_mult" }
                    },
                    {
                      "id": "s1",
                      "motion": { "mode": "STATIONARY" },
                      "effects": { "damage": "${x}" }
                    }
                  ],
                  "vfx": { "asset": "runrender:arcane_lance" }
                }
                """);

        SkillPreprocessor.CompileResult res = SkillPreprocessor.compileCatalog(brokenPack);
        assertTrue(res.hasErrors());
        assertTrue(res.compiledSkills().isEmpty());

        List<Diagnostic> multi = res.diagnostics().stream()
                .filter(d -> "test:multi_error".equals(d.skillId())).toList();
        long multiErrors = multi.stream().filter(Diagnostic::isError).count();
        long multiWarnings = multi.stream().filter(d -> !d.isError()).count();
        assertTrue(multiErrors >= 4, "Expected at least 4 distinct errors collected, got " + multi);
        assertTrue(multiWarnings >= 3, "Expected radius_mult, damage_mult, unreachable stage warnings, got " + multi);
        assertTrue(res.diagnostics().stream().anyMatch(
                d -> (d.skillId().equals("test:cyc_a") || d.skillId().equals("test:cyc_b"))
                        && d.message().contains("Circular extends")));
        assertTrue(res.diagnostics().stream().anyMatch(
                d -> d.skillId().equals("test:cyc_a") && d.isError()));
        assertTrue(res.diagnostics().stream().anyMatch(
                d -> d.skillId().equals("test:missing_parent") && d.message().contains("not found")));
    }

    @Test
    void allNineBuiltinSkillsCompileWithZeroDiagnostics() throws Exception {
        Path skillsDir = Path.of("src/runtime/resources/data/runrender/skills");
        if (!Files.isDirectory(skillsDir)) {
            skillsDir = Path.of("../src/runtime/resources/data/runrender/skills");
        }
        assertTrue(Files.isDirectory(skillsDir), "Built-in skills directory not found: " + skillsDir.toAbsolutePath());
        Map<String, String> raw = new LinkedHashMap<>();
        try (var stream = Files.list(skillsDir)) {
            for (Path p : stream.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                String name = p.getFileName().toString().replace(".json", "");
                raw.put("runrender:" + name, Files.readString(p));
            }
        }
        assertEquals(9, raw.size());
        SkillPreprocessor.CompileResult res = SkillPreprocessor.compileCatalog(raw);
        assertTrue(res.diagnostics().isEmpty(), "Expected 0 diagnostics on 9 built-in skills, got: " + res.diagnostics());
        assertEquals(9, res.compiledSkills().size());
    }

    @Test
    void exprValueConstantFastPathAndEquals() {
        ExprValue a = ExprValue.constant(5.0);
        ExprValue b = ExprValue.constant(5.0);
        assertTrue(a.isConstant());
        assertEquals(a, b);
        assertEquals(5.0, a.eval(null), 1.0e-9);
        assertEquals(0.0, ExprValue.ZERO.constantValue(), 1.0e-9);
    }
}
