package dev.runrender.runtime.server;

import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.PassiveSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves active player passives from selected skill, {@code skill_engine.json} defaults,
 * and {@link GrantedPassivesSavedData}, executing matching {@link PassiveSpec.Hook} rules
 * under bounded hook recursion depth and per-rule internal cooldowns.
 */
final class PassiveService {
    private PassiveService() {}

    static void fireOnCast(
            EngineServerState st, ServerLevel level, ServerPlayer caster,
            SkillSpec castSkill, StageContext stageCtx, long now
    ) {
        fireOnCast(st, level, caster, castSkill, stageCtx, 0, now);
    }

    static void fireOnCast(
            EngineServerState st, ServerLevel level, ServerPlayer caster,
            SkillSpec castSkill, StageContext stageCtx, int comboStepIndex, long now
    ) {
        if (caster == null) return;
        fire(st, level, PassiveSpec.Hook.ON_CAST, caster, null,
                stageCtx, comboStepIndex, caster.getEyePosition(), caster.getLookAngle(), 0.0, now);
    }

    static void fireOnHit(
            EngineServerState st, ServerLevel level, ServerPlayer attacker, LivingEntity target,
            StageContext stageCtx, int comboStepIndex, Vec3 hitPos, double damageDealt, long now
    ) {
        if (attacker == null || target == null) return;
        fire(st, level, PassiveSpec.Hook.ON_HIT, attacker, target,
                stageCtx, comboStepIndex, hitPos, attacker.getLookAngle(), 0.0, now);
    }

    static void fireOnKill(
            EngineServerState st, ServerLevel level, ServerPlayer killer, LivingEntity victim, long now
    ) {
        if (killer == null || victim == null) return;
        fire(st, level, PassiveSpec.Hook.ON_KILL, killer, victim,
                null, 0, victim.getBoundingBox().getCenter(), killer.getLookAngle(), 0.0, now);
    }

    static void fireOnOverkill(
            EngineServerState st, ServerLevel level, ServerPlayer killer, LivingEntity victim,
            double overkillAmount, long now
    ) {
        if (killer == null || victim == null || overkillAmount <= 0.0) return;
        fire(st, level, PassiveSpec.Hook.ON_OVERKILL, killer, victim,
                null, 0, victim.getBoundingBox().getCenter(), killer.getLookAngle(), overkillAmount, now);
    }

    static void fireOnDamaged(
            EngineServerState st, ServerLevel level, ServerPlayer victim, LivingEntity attacker,
            double damageTaken, long now
    ) {
        if (victim == null || !victim.isAlive()) return;
        Vec3 aim = attacker != null
                ? attacker.getBoundingBox().getCenter().subtract(victim.position())
                : victim.getLookAngle();
        fire(st, level, PassiveSpec.Hook.ON_DAMAGED, victim, attacker,
                null, 0, victim.getBoundingBox().getCenter(), aim, 0.0, now);
    }

    static void fireOnShieldBreak(
            EngineServerState st, ServerLevel level, ServerPlayer bearer, long now
    ) {
        if (bearer == null || !bearer.isAlive()) return;
        fire(st, level, PassiveSpec.Hook.ON_SHIELD_BREAK, bearer, null,
                null, 0, bearer.getBoundingBox().getCenter(), bearer.getLookAngle(), 0.0, now);
    }

    static void fireOnReaction(
            EngineServerState st, ServerLevel level, ServerPlayer caster, LivingEntity target, long now
    ) {
        if (caster == null || target == null) return;
        fire(st, level, PassiveSpec.Hook.ON_REACTION, caster, target,
                null, 0, target.getBoundingBox().getCenter(), caster.getLookAngle(), 0.0, now);
    }

    static void fireOnParry(
            EngineServerState st, ServerLevel level, ServerPlayer defender, LivingEntity attacker, long now
    ) {
        if (defender == null || !defender.isAlive()) return;
        Vec3 aim = attacker != null
                ? attacker.getBoundingBox().getCenter().subtract(defender.position())
                : defender.getLookAngle();
        fire(st, level, PassiveSpec.Hook.ON_PARRY, defender, attacker,
                null, 0, defender.getBoundingBox().getCenter(), aim, 0.0, now);
    }

    private static void fire(
            EngineServerState st,
            ServerLevel level,
            PassiveSpec.Hook hook,
            ServerPlayer selfPlayer,
            LivingEntity target,
            StageContext stageCtx,
            int comboStepIndex,
            Vec3 spawnOrigin,
            Vec3 spawnAim,
            double overkillAmount,
            long now
    ) {
        if (st == null || level == null || selfPlayer == null || selfPlayer.isRemoved()) return;
        if (st.passiveHookDepth >= EngineServerState.MAX_PASSIVE_HOOK_DEPTH) {
            return;
        }
        GrantedPassivesSavedData.ensureLoaded(level.getServer(), st);
        UUID selfUuid = selfPlayer.getUUID();
        List<String> activeIds = st.passiveEvalScratchPool.get(st.passiveHookDepth);
        collectActivePassiveIds(st, selfUuid, activeIds);
        if (activeIds.isEmpty()) return;

        UUID targetUuid = target != null ? target.getUUID() : null;
        double charge = stageCtx != null ? stageCtx.chargeRatio() : 0.0;
        double dMult = stageCtx != null ? stageCtx.damageMultiplier() : 1.0;
        double sMult = stageCtx != null ? stageCtx.speedMultiplier() : 1.0;
        double rMult = stageCtx != null ? stageCtx.radiusMultiplier() : 1.0;
        double dist = target != null ? selfPlayer.position().distanceTo(target.getBoundingBox().getCenter()) : 0.0;
        HitOutcome touchOutcome = HitOutcome.of(
                true, 1.0, hook == PassiveSpec.Hook.ON_KILL || hook == PassiveSpec.Hook.ON_OVERKILL);

        st.passiveHookDepth++;
        try {
            int idCount = activeIds.size();
            for (int p = 0; p < idCount; p++) {
                PassiveSpec spec = SkillCatalog.getPassive(activeIds.get(p));
                if (spec == null || !spec.enabled()) continue;

                List<PassiveSpec.Rule> rules = spec.rules();
                for (int r = 0; r < rules.size(); r++) {
                    PassiveSpec.Rule rule = rules.get(r);
                    if (rule.hook() != hook) continue;
                    if (!selfPlayer.isAlive() || selfPlayer.isRemoved()) return;

                    String gateKey = "passive:" + spec.id() + ":" + r;
                    if (!st.triggers.canTrigger(
                            selfUuid, gateKey, HitOutcome.Condition.ON_TOUCH, rule.icdTicks(), touchOutcome, now)) {
                        continue;
                    }
                    EngineExprSupport.populateConditionAndExpr(
                            st, charge, dMult, sMult, rMult, comboStepIndex, overkillAmount,
                            selfPlayer, target, dist, now);
                    if (!rule.when().evaluate(st.exprScratch, st.status, selfUuid, targetUuid, st.envScratch, now)) {
                        continue;
                    }
                    if (!st.triggers.tryBegin(
                            selfUuid, gateKey, HitOutcome.Condition.ON_TOUCH, rule.icdTicks(), touchOutcome, now)) {
                        continue;
                    }
                    try {
                        EffectRunner.runEffects(
                                st, level, selfPlayer, selfUuid, target, spec.id(),
                                "$.rules[" + r + "].effects", stageCtx, comboStepIndex,
                                spawnOrigin, spawnAim, overkillAmount, rule.effects(), now);
                        EngineHudSync.sendCombatToast(selfPlayer,
                                dev.runrender.runtime.network.EnginePayloads.TOAST_PASSIVE, spec.id(), 0.0);
                        if (rule.icdTicks() > 0) {
                            EngineHudSync.syncHud(st, selfPlayer, "");
                        }
                    } finally {
                        st.triggers.end(selfUuid, gateKey);
                    }
                }
            }
        } finally {
            st.passiveHookDepth--;
            activeIds.clear();
        }
    }

    static void collectActivePassiveIds(EngineServerState st, UUID playerUuid, List<String> out) {
        out.clear();
        String selectedId = EngineHudSync.getSelectedSkillId(st, playerUuid);
        SkillSpec selected = SkillCatalog.get(selectedId);
        if (selected != null) {
            List<String> skillPassives = selected.passiveIds();
            for (int i = 0; i < skillPassives.size(); i++) {
                String pid = SkillCatalog.normalizeId(skillPassives.get(i));
                if (!out.contains(pid)) out.add(pid);
            }
        }
        List<String> defaults = SkillCatalog.config().defaultPassives();
        for (int i = 0; i < defaults.size(); i++) {
            String pid = SkillCatalog.normalizeId(defaults.get(i));
            if (!out.contains(pid)) out.add(pid);
        }
        Set<String> granted = st.grantedPassives.get(playerUuid);
        if (granted != null && !granted.isEmpty()) {
            for (String pid : granted) {
                String norm = SkillCatalog.normalizeId(pid);
                if (!out.contains(norm)) out.add(norm);
            }
        }
    }
}
