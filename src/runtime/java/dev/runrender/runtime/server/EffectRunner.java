package dev.runrender.runtime.server;

import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * Executes shared declarative {@link EffectSpec} actions for {@code PassiveSpec} rules,
 * {@code SkillStageSpec.extra_effects}, and {@code StatusReactionSpec.extra_effects}.
 */
final class EffectRunner {
    private EffectRunner() {}

    static void runEffects(
            EngineServerState st,
            ServerLevel level,
            Entity selfEntity,
            UUID selfUuid,
            LivingEntity target,
            String ownerId,
            String jsonPathPrefix,
            StageContext stageCtx,
            int comboStepIndex,
            Vec3 spawnOrigin,
            Vec3 spawnAim,
            double overkillAmount,
            List<EffectSpec> effects,
            long now
    ) {
        if (st == null || level == null || effects == null || effects.isEmpty()) return;
        double charge = stageCtx != null ? stageCtx.chargeRatio() : 0.0;
        double dMult = stageCtx != null ? stageCtx.damageMultiplier() : 1.0;
        double sMult = stageCtx != null ? stageCtx.speedMultiplier() : 1.0;
        double rMult = stageCtx != null ? stageCtx.radiusMultiplier() : 1.0;
        UUID targetUuid = target != null ? target.getUUID() : null;

        for (int i = 0; i < effects.size(); i++) {
            EffectSpec fx = effects.get(i);
            LivingEntity subject = fx.target() == EffectSpec.TargetRole.TARGET
                    ? target
                    : (selfEntity instanceof LivingEntity le ? le : null);
            UUID subjectUuid = fx.target() == EffectSpec.TargetRole.TARGET ? targetUuid : selfUuid;
            double dist = (selfEntity != null && target != null)
                    ? selfEntity.position().distanceTo(target.getBoundingBox().getCenter())
                    : 0.0;

            EngineExprSupport.populateConditionAndExpr(
                    st, charge, dMult, sMult, rMult, comboStepIndex, overkillAmount,
                    selfEntity, target, dist, now);
            if (!fx.when().evaluate(st.exprScratch, st.status, selfUuid, targetUuid, st.envScratch, now)) {
                continue;
            }
            if (subject != null && (!subject.isAlive() || subject.isRemoved())
                    && (fx.kind() == EffectSpec.Kind.DAMAGE
                    || fx.kind() == EffectSpec.Kind.HEAL
                    || fx.kind() == EffectSpec.Kind.APPLY_STATUS
                    || fx.kind() == EffectSpec.Kind.DISPLACE)) {
                continue;
            }

            String path = jsonPathPrefix + "[" + i + "]";
            switch (fx.kind()) {
                case DAMAGE -> {
                    if (subject == null) break;
                    double amt = EngineExprSupport.evalExprValue(
                            st, ownerId, path + ".amount", fx.amount(), selfEntity, target, now);
                    if (amt <= 0.0) break;
                    DamageSource src = fx.bypassVanillaIframes()
                            ? CombatResolver.bypassCooldownMagicSource(level, selfEntity)
                            : (selfEntity != null
                                    ? level.damageSources().indirectMagic(selfEntity, selfEntity)
                                    : level.damageSources().magic());
                    st.suppressDamageOnHitDepth++;
                    try {
                        CombatResolver.applyHitDamage(level, src, subject, amt);
                    } finally {
                        st.suppressDamageOnHitDepth--;
                    }
                }
                case HEAL -> {
                    if (subject == null) break;
                    double amt = EngineExprSupport.evalExprValue(
                            st, ownerId, path + ".amount", fx.amount(), selfEntity, target, now);
                    if (amt > 0.0) {
                        subject.heal((float) amt);
                    }
                }
                case APPLY_STATUS -> {
                    if (subject == null || fx.status() == null) break;
                    CombatResolver.applyStatusEntry(
                            st, level, selfEntity, selfUuid, subject, fx.status(),
                            ownerId, null, dist, now);
                }
                case CLEANSE_STATUS -> {
                    if (subjectUuid == null) break;
                    CombatResolver.cleanseStatuses(st, level, subject, subjectUuid, fx.cleanse(), now);
                }
                case MODIFY_ENERGY -> {
                    if (subjectUuid == null) break;
                    double delta = EngineExprSupport.evalExprValue(
                            st, ownerId, path + ".amount", fx.amount(), selfEntity, target, now);
                    st.energy.adjust(subjectUuid, delta, now);
                    if (subject instanceof ServerPlayer sp) {
                        EngineHudSync.syncHud(st, sp, "");
                    }
                }
                case MODIFY_COOLDOWN -> {
                    if (subjectUuid == null) break;
                    int deltaTicks = (int) Math.round(EngineExprSupport.evalExprValue(
                            st, ownerId, path + ".amount", fx.amount(), selfEntity, target, now));
                    if (deltaTicks == 0) break;
                    String skillId = fx.cooldownSkillId().isEmpty()
                            ? EngineHudSync.getSelectedSkillId(st, subjectUuid)
                            : SkillCatalog.normalizeId(fx.cooldownSkillId());
                    if (skillId == null || skillId.isBlank()) break;
                    SkillSpec cdSpec = SkillCatalog.get(skillId);
                    int maxCharges = cdSpec != null ? cdSpec.maxCharges() : 1;
                    int baseCd = cdSpec != null
                            ? EngineExprSupport.evalCooldownTicks(st, cdSpec, subject, 0, now)
                            : Math.max(1, Math.abs(deltaTicks));
                    st.skillCharges.adjustCooldown(subjectUuid, skillId, maxCharges, baseCd, deltaTicks, now);
                    if (subject instanceof ServerPlayer sp) {
                        EngineHudSync.syncHud(st, sp, "");
                    }
                }
                case DISPLACE -> {
                    if (subject == null || fx.displacement() == null) break;
                    DisplacementSpec disp = fx.displacement();
                    LivingEntity anchorTarget = target;
                    if (fx.target() == EffectSpec.TargetRole.SELF && target == null) {
                        anchorTarget = subject;
                    }
                    Vec3 center = spawnOrigin != null
                            ? spawnOrigin
                            : (anchorTarget != null ? anchorTarget.position() : subject.position());
                    Vec3 casterPos = selfEntity != null ? selfEntity.position() : center;
                    Vec3 aim = (spawnAim != null && spawnAim.lengthSqr() > 1.0e-8)
                            ? spawnAim.normalize()
                            : (selfEntity != null ? selfEntity.getLookAngle() : new Vec3(0.0, 0.0, 1.0));
                    DisplacementService.applySingle(
                            st, level, disp, selfEntity, selfUuid, anchorTarget, subject,
                            null, stageCtx != null ? stageCtx : StageContext.root(UUID.randomUUID(), 1.0, now),
                            center, casterPos, aim, 0.0, now);
                }
                case SPAWN_STAGE -> {
                    SkillSpec spawnSkill = SkillCatalog.get(SkillCatalog.normalizeId(fx.spawnSkillId()));
                    if (spawnSkill == null) break;
                    int idx = fx.spawnStageId().isEmpty() ? 0 : spawnSkill.indexOfStage(fx.spawnStageId());
                    if (idx < 0) break;
                    SkillStageSpec targetStage = spawnSkill.stages().get(idx);
                    StageContext baseCtx = stageCtx != null
                            ? stageCtx
                            : StageContext.root(UUID.randomUUID(), 1.0, now);
                    StageContext nextCtx = baseCtx.advance(targetUuid, false);
                    if (nextCtx.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH)) {
                        break;
                    }
                    Vec3 origin = spawnOrigin != null
                            ? spawnOrigin
                            : (subject != null ? subject.getBoundingBox().getCenter()
                            : (selfEntity != null ? selfEntity.getEyePosition() : Vec3.ZERO));
                    Vec3 aim = (spawnAim != null && spawnAim.lengthSqr() > 1.0e-8)
                            ? spawnAim.normalize()
                            : (selfEntity != null ? selfEntity.getLookAngle() : new Vec3(0.0, 0.0, 1.0));
                    StageRunner.spawnExternalStage(
                            st, level, selfEntity, selfUuid, spawnSkill, idx, nextCtx,
                            origin, aim, target, comboStepIndex, now);
                }
            }
        }
    }
}
