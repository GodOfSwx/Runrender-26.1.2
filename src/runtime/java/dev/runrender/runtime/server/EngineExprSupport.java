package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.expr.ExprEngine;
import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StatusSpec;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;

import java.util.UUID;

/**
 * Zero-allocation server runtime bridge populating {@link ExprContext} slots/status stacks
 * and enforcing post-evaluation safety bounds with once-per-reload fault logging.
 */
final class EngineExprSupport {
    private static final Logger LOGGER = LogUtils.getLogger();

    private EngineExprSupport() {}

    static int evalCooldownTicks(
            EngineServerState st, SkillSpec spec, Entity caster, int comboStep, long now
    ) {
        if (spec == null) return 0;
        int baseTicks;
        if (spec.cooldownExpr().isConstant()) {
            baseTicks = spec.cooldownTicks();
        } else {
            populateContext(st, 0.0, 1.0, 1.0, 1.0, comboStep, caster, null, 0.0, now);
            double raw = evalWithStacks(st, spec.id(), "$.cooldown_ticks", spec.cooldownExpr(), caster, null, now);
            baseTicks = (int) Math.clamp(Math.round(raw), 0L, 20L * 300L);
        }
        return caster != null ? st.status.effectiveCooldownTicks(caster.getUUID(), baseTicks, now) : baseTicks;
    }

    static double evalEnergyCost(
            EngineServerState st, SkillSpec spec, Entity caster, int comboStep, long now
    ) {
        if (spec == null) return 0.0;
        if (spec.energyCostExpr().isConstant()) {
            return spec.energyCost();
        }
        populateContext(st, 0.0, 1.0, 1.0, 1.0, comboStep, caster, null, 0.0, now);
        return Math.max(0.0, evalWithStacks(st, spec.id(), "$.energy_cost", spec.energyCostExpr(), caster, null, now));
    }

    static double evalComboStepEnergyCost(
            EngineServerState st, SkillSpec spec, ComboChainSpec.Step step, int stepIndex, Entity caster, long now
    ) {
        if (step == null) return 0.0;
        if (step.energyCostExpr().isConstant()) {
            return step.energyCost();
        }
        populateContext(st, 0.0, 1.0, 1.0, 1.0, stepIndex, caster, null, 0.0, now);
        return Math.max(0.0, evalWithStacks(
                st, spec.id(), stepIndex == 0 ? "$.combo_chain.steps[0].energy_cost"
                        : "$.combo_chain.steps[" + stepIndex + "].energy_cost",
                step.energyCostExpr(), caster, null, now));
    }

    static double evalRecastEnergyCost(
            EngineServerState st, SkillSpec spec, RecastSpec rSpec, Entity caster, long now
    ) {
        if (rSpec == null) return 0.0;
        if (rSpec.energyCostExpr().isConstant()) {
            return rSpec.energyCost();
        }
        populateContext(st, 0.0, 1.0, 1.0, 1.0, 0, caster, null, 0.0, now);
        return Math.max(0.0, evalWithStacks(st, spec.id(), "$.recast.energy_cost", rSpec.energyCostExpr(), caster, null, now));
    }

    static double evalDetectorRadius(
            EngineServerState st, SkillSpec spec, SkillStageSpec stage,
            Entity caster, int comboStep, StageContext ctx, long now
    ) {
        double charge = ctx != null ? ctx.chargeRatio() : 0.0;
        double dMult = ctx != null ? ctx.damageMultiplier() : 1.0;
        double sMult = ctx != null ? ctx.speedMultiplier() : 1.0;
        double rMult = ctx != null ? ctx.radiusMultiplier() : 1.0;
        return evalDetectorRadius(st, spec, stage, caster, comboStep, charge, dMult, sMult, rMult, now);
    }

    static double evalDetectorRadius(
            EngineServerState st, SkillSpec spec, SkillStageSpec stage, Entity caster, int comboStep,
            double charge, double dMult, double sMult, double rMult, long now
    ) {
        if (stage == null) return 0.0;
        ExprValue radExpr = stage.detector().radiusExpr();
        if (radExpr.isConstant()) {
            return stage.detector().radius();
        }
        populateContext(st, charge, dMult, sMult, rMult, comboStep, caster, null, 0.0, now);
        double v = evalWithStacks(st, spec != null ? spec.id() : "<unknown>",
                ".detector.radius", radExpr, caster, null, now, stage);
        return Math.clamp(v, 0.1, 48.0);
    }

    static double evalStageDamage(
            EngineServerState st, SkillSpec spec, SkillStageSpec stage, StageInstance inst,
            double chargeRatio, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        StageEffectSpec fx = stage.effects();
        if (fx.minDamageExpr().isConstant() && fx.maxDamageExpr().isConstant()) {
            double dmgMult = inst != null ? inst.context.damageMultiplier() : 1.0;
            return Math.max(0.0, fx.scaledDamage(chargeRatio) * dmgMult);
        }
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, chargeRatio, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        String skillId = spec != null ? spec.id() : "<unknown>";
        double lo = Math.max(0.0, evalWithStacks(
                st, skillId, "stage[" + stage.id() + "].effects.min_damage", fx.minDamageExpr(), caster, target, now));
        double base;
        if (fx.minDamageExpr().equals(fx.maxDamageExpr())) {
            base = lo;
        } else {
            double hi = Math.max(0.0, evalWithStacks(
                    st, skillId, "stage[" + stage.id() + "].effects.max_damage", fx.maxDamageExpr(), caster, target, now));
            double t = Math.clamp(chargeRatio, 0.0, 1.0);
            base = Math.max(0.0, lo + (hi - lo) * t);
        }
        return Math.max(0.0, base * dMult);
    }

    static double evalStageDirectBonus(
            EngineServerState st, SkillSpec spec, SkillStageSpec stage, StageInstance inst,
            double chargeRatio, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        StageEffectSpec fx = stage.effects();
        if (fx.directHitBonusExpr().isConstant()) {
            double dmgMult = inst != null ? inst.context.damageMultiplier() : 1.0;
            return Math.max(0.0, fx.directHitBonus() * dmgMult);
        }
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, chargeRatio, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        double bonus = Math.max(0.0, evalWithStacks(
                st, spec != null ? spec.id() : "<unknown>",
                "stage[" + stage.id() + "].effects.direct_hit_bonus",
                fx.directHitBonusExpr(), caster, target, now));
        return Math.max(0.0, bonus * dMult);
    }

    static double evalStageHeal(
            EngineServerState st, SkillSpec spec, SkillStageSpec stage, StageInstance inst,
            double chargeRatio, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        if (stage == null) return 0.0;
        StageEffectSpec fx = stage.effects();
        if (!fx.hasAnyHeal()) return 0.0;
        if (fx.healExpr().isConstant()) {
            return Math.max(0.0, fx.healExpr().constantValue());
        }
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, chargeRatio, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        return Math.max(0.0, evalWithStacks(
                st, spec != null ? spec.id() : "<unknown>",
                "stage[" + stage.id() + "].effects.heal",
                fx.healExpr(), caster, target, now));
    }

    static double evalExprField(
            EngineServerState st, String skillId, String jsonPath, ExprValue expr,
            StageInstance inst, double chargeRatio, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        if (expr == null) return 0.0;
        if (expr.isConstant()) return Math.max(0.0, expr.constantValue());
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, chargeRatio, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        return Math.max(0.0, evalWithStacks(st, skillId, jsonPath, expr, caster, target, now));
    }

    static double evalStatusPotency(
            EngineServerState st, String skillId, StatusSpec.Entry entry,
            StageInstance inst, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        if (entry == null) return 0.0;
        if (entry.potencyExpr().isConstant()) {
            return entry.potency();
        }
        double charge = inst != null ? inst.chargeRatio : 0.0;
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, charge, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        double raw = evalWithStacks(st, skillId, "status[" + entry.id() + "].potency", entry.potencyExpr(), caster, target, now);
        return StatusSpec.clampPotency(entry.kind(), raw);
    }

    static double evalHitTriggerAmount(
            EngineServerState st, SkillSpec spec, HitTriggerSpec trig, HitOutcome outcome,
            StageInstance inst, Entity caster, LivingEntity target, double targetDistance, long now
    ) {
        if (trig == null) return 0.0;
        if (trig.valueExpr().isConstant()) {
            return trig.resolvedAmount(outcome);
        }
        double charge = inst != null ? inst.chargeRatio : 0.0;
        double dMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        double sMult = inst != null ? inst.context.speedMultiplier() : 1.0;
        double rMult = inst != null ? inst.context.radiusMultiplier() : 1.0;
        int comboStep = inst != null ? inst.comboStepIndex : 0;
        populateContext(st, charge, dMult, sMult, rMult, comboStep, caster, target, targetDistance, now);
        double base = Math.max(0.0, evalWithStacks(
                st, spec != null ? spec.id() : "<unknown>",
                "hit_triggers[" + trig.id() + "].value", trig.valueExpr(), caster, target, now));
        double dmg = outcome != null ? Math.max(0.0, outcome.actualDamageDealt()) : 0.0;
        return Math.max(0.0, base + dmg * trig.scaleByDamage());
    }

    static void populateConditionAndExpr(
            EngineServerState st,
            double chargeRatio,
            double dmgMult,
            double speedMult,
            double radMult,
            int comboStep,
            double overkillAmount,
            Entity self,
            LivingEntity target,
            double targetDist,
            long now
    ) {
        populateContext(st, chargeRatio, dmgMult, speedMult, radMult, comboStep, self, target, targetDist, now);
        st.exprScratch.setOverkillAmount(overkillAmount);
        ConditionSpec.EnvironmentFacts env = st.envScratch;
        env.reset();
        if (self != null) {
            env.selfAirborne = !self.onGround();
            env.selfInWaterOrRain = self.isInWaterOrRain();
            env.selfSneaking = self.isShiftKeyDown();
            env.selfSprinting = self.isSprinting();
        }
        if (target != null) {
            env.targetAirborne = !target.onGround();
            env.targetInWaterOrRain = target.isInWaterOrRain();
            env.targetSneaking = target.isShiftKeyDown();
            env.targetSprinting = target.isSprinting();
            if (self != null && !self.getUUID().equals(target.getUUID())) {
                var look = target.getLookAngle();
                env.backstab = ConditionSpec.EnvironmentFacts.isBackstab(
                        self.getX(), self.getZ(), target.getX(), target.getZ(), look.x, look.z);
            }
        }
    }

    static double evalExprValue(
            EngineServerState st,
            String ownerId,
            String jsonPath,
            ExprValue expr,
            Entity self,
            LivingEntity target,
            long now
    ) {
        return evalWithStacks(st, ownerId, jsonPath, expr, self, target, now);
    }

    static void populateContext(
            EngineServerState st,
            double chargeRatio,
            double dmgMult,
            double speedMult,
            double radMult,
            int comboStep,
            Entity caster,
            LivingEntity target,
            double targetDist,
            long now
    ) {
        ExprContext ctx = st.exprScratch;
        ctx.setStageParams(chargeRatio, dmgMult, speedMult, radMult, comboStep);
        ctx.setOverkillAmount(0.0);
        if (caster instanceof LivingEntity livingCaster) {
            ctx.setCaster(livingCaster.getHealth(), livingCaster.getMaxHealth(),
                    st.energy.current(caster.getUUID(), now));
        } else if (caster != null) {
            ctx.setCaster(0.0, 0.0, st.energy.current(caster.getUUID(), now));
        } else {
            ctx.setCaster(0.0, 0.0, 0.0);
        }
        if (target != null) {
            ctx.setTarget(target.getHealth(), target.getMaxHealth(), targetDist);
        } else {
            ctx.clearTarget();
        }
    }

    private static double evalWithStacks(
            EngineServerState st,
            String skillId,
            String jsonPath,
            ExprValue expr,
            Entity caster,
            LivingEntity target,
            long now
    ) {
        return evalWithStacks(st, skillId, jsonPath, expr, caster, target, now, null);
    }

    private static double evalWithStacks(
            EngineServerState st, String skillId, String jsonPath, ExprValue expr,
            Entity caster, LivingEntity target, long now, SkillStageSpec stage
    ) {
        ExprEngine.Compiled compiled = expr.compiled();
        if (compiled == null) {
            return expr.constantValue();
        }
        ExprContext ctx = st.exprScratch;
        int count = compiled.stackQueryCount();
        UUID casterUuid = caster != null ? caster.getUUID() : null;
        UUID targetUuid = target != null ? target.getUUID() : null;
        for (int i = 0; i < count; i++) {
            UUID actorUuid = compiled.stackIsCaster(i) ? casterUuid : targetUuid;
            int stacks = actorUuid != null
                    ? st.status.statusStacks(actorUuid, compiled.stackPrimaryId(i), compiled.stackAltId(i), now)
                    : 0;
            ctx.setStackValue(i, stacks);
        }
        double value = compiled.eval(ctx);
        int fault = ctx.lastFaultMask();
        if (fault != ExprContext.FAULT_NONE) {
            // Periodic previews must not allocate diagnostic paths on successful evaluations.
            if (stage != null) jsonPath = "stage[" + stage.id() + "]" + jsonPath;
            String warnKey = skillId + "@" + jsonPath;
            if (st.exprWarnedKeys.add(warnKey)) {
                LOGGER.warn("RunRender expression safety clamp in {} ({}): {} -> 0.0",
                        skillId, jsonPath, ExprContext.describeFault(fault));
            }
        }
        return value;
    }
}
