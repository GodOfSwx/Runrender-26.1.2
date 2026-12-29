package dev.runrender.runtime.server;

import dev.runrender.engine.expr.ExprValue;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SoundCueSpec;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Executes target detection, condition filtering, chain-lightning expansion, forces,
 * block destruction, and sound cues for a {@link StageInstance}.
 */
final class StageDetectorRunner {
    private StageDetectorRunner() {}

    static void collectCandidates(
            EngineServerState st, ServerLevel level, UUID casterUuid, Entity caster,
            SkillSpec spec, TargetConditionSpec cond, List<Entity> entities, long now, UUID lockedTargetUuid,
            List<TargetSelector.Candidate> out
    ) {
        out.clear();
        String reqStatus = cond.requireStatusId();
        String prioStatus = cond.prioritizeStatusId();
        for (int i = 0; i < entities.size(); i++) {
            Entity e = entities.get(i);
            if (!(e instanceof LivingEntity living)) continue;
            AABB b = living.getBoundingBox();
            double hpRatio = living.getMaxHealth() > 0.0f
                    ? Math.clamp(living.getHealth() / living.getMaxHealth(), 0.0, 1.0)
                    : 1.0;
            boolean hasReq = reqStatus.isEmpty() || st.status.markStacks(living.getUUID(), reqStatus, now) > 0;
            int prioStacks = prioStatus.isEmpty() ? 0 : st.status.markStacks(living.getUUID(), prioStatus, now);
            boolean isLocked = lockedTargetUuid != null && lockedTargetUuid.equals(living.getUUID());
            out.add(new TargetSelector.Candidate(
                    living.getId(), b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ,
                    hpRatio, hasReq, prioStacks, isLocked));
        }
    }

    static UUID lockedUuid(EngineServerState st, UUID casterUuid) {
        if (casterUuid == null) return null;
        var lt = st.lockedTargets.get(casterUuid);
        return lt != null ? lt.targetUuid : null;
    }

    static LivingEntity findEntityById(List<Entity> list, int entityId) {
        for (int i = 0; i < list.size(); i++) {
            Entity e = list.get(i);
            if (e.getId() == entityId && e instanceof LivingEntity living) return living;
        }
        return null;
    }

    /** Resolve a ranked index from a non-compacted radial candidate list without rescanning nearby. */
    static LivingEntity findOrderedTarget(List<Entity> nearby, int candidateIndex, int entityId) {
        // The world query keeps only living entities, so collectCandidates preserves their indices.
        // Verify identity before using that correspondence if candidate collection changes.
        if (candidateIndex >= 0 && candidateIndex < nearby.size()
                && nearby.get(candidateIndex) instanceof LivingEntity target && target.getId() == entityId) {
            return target;
        }
        return findEntityById(nearby, entityId);
    }

    static void resolveImpact(
            EngineServerState st, ServerLevel level, UUID casterUuid, Entity caster,
            SkillSpec spec, SkillStageSpec stage, double chargeRatio,
            Vec3 hitPos, Vec3 aim, int directEntityId, StageInstance inst, Logger logger
    ) {
        StageEffectSpec fx = stage.effects();
        DetectorSpec det = stage.detector();
        playCue(level, hitPos.x, hitPos.y, hitPos.z, fx.sounds().impactSound(), SoundEvents.WIND_CHARGE_BURST.value(), 1.15f, 0.82f);

        DamageSource source = CombatResolver.skillDamageSource(level, caster,
                fx.meleeDamageSource(), fx.bypassVanillaIframes());

        double radius = inst != null ? inst.scaledDetectorRadius() : det.radius();
        double dmgMult = inst != null ? inst.context.damageMultiplier() : 1.0;
        if (fx.breakBlocks() && radius > 0.0) {
            level.explode(caster, source, null, hitPos.x, hitPos.y, hitPos.z,
                    (float) Math.max(1.0, radius * 0.45), false, Level.ExplosionInteraction.TNT);
        }

        double reach = radius + (det.chain().active() ? det.chain().maxHops() * det.chain().range() + 1.5 : 0.0);
        List<Entity> nearby;
        Vec3 searchOrigin = hitPos;
        if (radius <= 0.0) {
            // A sweep hits the inflated box. The real victim may be several blocks from hitPos;
            // revalidate its identity, not a second, arbitrarily smaller contact radius.
            if (directEntityId < 0) return;
            Entity direct = caster != null && caster.getId() == directEntityId ? caster : level.getEntity(directEntityId);
            if (!(direct instanceof LivingEntity) || direct.level() != level
                    || (inst != null && inst.context.shouldExclude(direct.getUUID()))
                    || !SkillAimQueries.canTarget(caster, casterUuid, direct, spec.targetFilter())) return;
            if (det.chain().active()) {
                // Chain distances start at the seed's real bounds, not the projectile's center.
                AABB seed = direct.getBoundingBox();
                searchOrigin = seed.getCenter();
                nearby = collectNearby(level, seed.inflate(reach), caster, casterUuid, spec, inst, false);
            } else {
                nearby = List.of(direct);
            }
        } else {
            double extent = Math.max(1.0, reach);
            AABB box = new AABB(hitPos.x - extent, hitPos.y - extent, hitPos.z - extent,
                    hitPos.x + extent, hitPos.y + extent, hitPos.z + extent);
            nearby = collectNearby(level, box, caster, casterUuid, spec, inst, false);
        }
        collectChainStageRelays(st, level, inst, caster, det.chain(),
                searchOrigin.x, searchOrigin.y, searchOrigin.z, Math.max(1.0, reach));
        if (nearby.isEmpty() && st.chainStageRelaysScratch.isEmpty()) return;

        long now = level.getGameTime();
        var scratch = st.acquireDetectorScratch();
        try {
            collectCandidates(st, level, casterUuid, caster, spec, det.selector(), nearby, now, lockedUuid(st, casterUuid), scratch.candidates);
            TargetSelector.LosProbe los = losProbe(level);

            int primarySeedIdx = -1;
            LivingEntity primarySeedTarget = null;
            double primarySeedDmg = 0.0;
            if (radius <= 0.0) {
                if (directEntityId >= 0) {
                    LivingEntity direct = findEntityById(nearby, directEntityId);
                    if (direct != null) {
                        double targetDist = caster != null ? caster.position().distanceTo(direct.getBoundingBox().getCenter()) : 0.0;
                        double baseDmg = EngineExprSupport.evalStageDamage(st, spec, stage, inst, chargeRatio, caster, direct, targetDist, now);
                        double directBonus = EngineExprSupport.evalStageDirectBonus(st, spec, stage, inst, chargeRatio, caster, direct, targetDist, now);
                        double heal = EngineExprSupport.evalStageHeal(st, spec, stage, inst, chargeRatio, caster, direct, targetDist, now);
                        primarySeedDmg = baseDmg + directBonus;
                        HitOutcome directOutcome = CombatResolver.resolveSkillHit(st, level, caster, casterUuid, direct, spec, source,
                                primarySeedDmg, heal,
                                hitPos.x, hitPos.z, aim.x, aim.z, fx.knockbackStrength(), fx.knockbackLift(), 0.0, 1.0, hitPos, inst);
                        CombatResolver.recordKillIfDead(inst, directOutcome, direct);
                        for (int i = 0; i < scratch.candidates.size(); i++) {
                            if (scratch.candidates.get(i).id() == directEntityId) {
                                primarySeedIdx = i;
                                primarySeedTarget = direct;
                                break;
                            }
                        }
                    }
                }
            } else {
                int count = TargetSelector.collectOrdered(hitPos.x, hitPos.y, hitPos.z, radius, det.selector(),
                        scratch.candidates, los, det.maxTargets(), scratch.indices);
                for (int k = 0; k < count; k++) {
                    int candIdx = scratch.indices[k];
                    var cand = scratch.candidates.get(candIdx);
                    LivingEntity target = det.chain().active()
                            ? findEntityById(nearby, cand.id())
                            : findOrderedTarget(nearby, candIdx, cand.id());
                    if (target == null) continue;
                    double dist = Math.sqrt(target.getBoundingBox().distanceToSqr(hitPos));
                    double casterDist = caster != null ? caster.position().distanceTo(target.getBoundingBox().getCenter()) : dist;
                    double baseDmg = EngineExprSupport.evalStageDamage(st, spec, stage, inst, chargeRatio, caster, target, casterDist, now);
                    double dmg = det.radialFalloff()
                            ? ProjectileKinematics.aoeDamageAtDistance(baseDmg, dist, radius) : baseDmg;
                    double heal = EngineExprSupport.evalStageHeal(st, spec, stage, inst, chargeRatio, caster, target, casterDist, now);
                    if (target.getId() == directEntityId) {
                        double dBonus = EngineExprSupport.evalStageDirectBonus(st, spec, stage, inst, chargeRatio, caster, target, casterDist, now);
                        dmg += dBonus;
                        primarySeedIdx = candIdx;
                        primarySeedTarget = target;
                        primarySeedDmg = baseDmg + dBonus;
                    } else if (primarySeedIdx < 0) {
                        primarySeedIdx = candIdx;
                        primarySeedTarget = target;
                        primarySeedDmg = baseDmg;
                    }
                    HitOutcome out = CombatResolver.resolveSkillHit(st, level, caster, casterUuid, target, spec, source,
                            dmg, heal,
                            hitPos.x, hitPos.z, aim.x, aim.z, fx.knockbackStrength(), fx.knockbackLift(), dist, radius, hitPos, inst);
                    CombatResolver.recordKillIfDead(inst, out, target);
                }
            }

            if (det.chain().active() && primarySeedIdx >= 0) {
                double chainBase = primarySeedTarget != null ? primarySeedDmg : fx.scaledDamage(chargeRatio) * dmgMult;
                ChainResolver.resolveChainFromSeed(primarySeedIdx, chainBase, det.chain(), det.selector(),
                        scratch.candidates, st.chainStageRelaysScratch, los, scratch.chainStrikes);
                applyChainStrikes(st, level, caster, casterUuid, spec, det.chain(), source, hitPos, nearby, scratch.chainStrikes, inst);
            }
        } finally {
            st.releaseDetectorScratch();
        }
    }

    static void stepPeriodicOrWallPulse(
            EngineServerState st, StageInstance inst, Entity caster, long now, boolean doPulse, Logger logger
    ) {
        SkillStageSpec stage = inst.stage();
        DetectorSpec det = stage.detector();
        StageEffectSpec fx = stage.effects();

        switch (det.shape()) {
            case ORIENTED_WALL -> stepWallDetector(st, inst, caster, now, doPulse);
            case RAY_CAPSULE -> {
                if (doPulse) stepBeamDetector(st, inst, caster, now);
            }
            case LINKED_TARGET -> {
                if (doPulse) stepLinkedTarget(st, inst, caster, now, logger);
            }
            case CONE_SWEEP -> {
                if (doPulse) stepConeSweep(st, inst.level, caster, inst.casterUuid, inst.spec, stage, inst.chargeRatio,
                        new Vec3(inst.dirX, inst.dirY, inst.dirZ), now, inst);
            }
            case POINT_SPHERE, CYLINDER -> stepRadialDetector(st, inst, caster, now, doPulse);
            case NONE -> {}
        }
    }

    private static void stepRadialDetector(
            EngineServerState st, StageInstance inst, Entity caster, long now, boolean doPulse
    ) {
        SkillStageSpec stage = inst.stage();
        DetectorSpec det = stage.detector();
        StageEffectSpec fx = stage.effects();
        double r = inst.scaledDetectorRadius();
        if (r <= 0.0 && stage.motion() instanceof SkillMotionSpec.Orbit o) {
            r = o.hitRadius() * inst.context.radiusMultiplier();
        }
        if (r <= 0.0) return;

        boolean hasForce = Math.abs(fx.pullStrength()) > 1.0e-6;
        if (!doPulse && !hasForce) return;

        if (doPulse && !fx.pulseVfxAsset().isBlank()) {
            Identifier pulseId = EngineHudSync.resolveAssetId(st, LogUtils.getLogger(), fx.pulseVfxAsset());
            if (pulseId != null) {
                VfxServerRuntime.start(pulseId,
                        VfxAnchor.world(inst.level, inst.posX, inst.posY, inst.posZ, 0.0f, 0.0f),
                        null, false, Map.of("radius", r, "diameter", r * 2.0), 0.75);
            }
        }

        boolean cylinder = det.shape() == DetectorSpec.Shape.CYLINDER;
        boolean chainActive = det.chain().active();
        boolean chainPulse = doPulse && chainActive;
        double searchR = r;
        if (chainPulse) {
            searchR += det.chain().maxHops() * det.chain().range() + 1.5;
        } else if (!doPulse && chainActive && !cylinder) {
            // AABB queries are strict; keep the previous sphere-force tangency tolerance, not the hop reach.
            searchR += 1.0e-8;
        }
        AABB box = new AABB(inst.posX - searchR, inst.posY - searchR, inst.posZ - searchR,
                inst.posX + searchR, inst.posY + searchR, inst.posZ + searchR);
        List<Entity> nearby = collectNearby(inst.level, box, caster, inst.casterUuid, inst.spec, inst, true);
        if (chainPulse) {
            collectChainStageRelays(st, inst.level, inst, caster, det.chain(), inst.posX, inst.posY, inst.posZ, searchR);
        }
        if (nearby.isEmpty() && (!chainPulse || st.chainStageRelaysScratch.isEmpty())) return;

        long tickNow = inst.level.getGameTime();
        var scratch = st.acquireDetectorScratch();
        try {
            collectCandidates(st, inst.level, inst.casterUuid, caster, inst.spec, det.selector(),
                    nearby, tickNow, lockedUuid(st, inst.casterUuid), scratch.candidates);

            // Continuous forces use the direct shape, not the larger chain-hop search volume.
            if (hasForce) {
                for (int i = 0; i < nearby.size(); i++) {
                    LivingEntity target = (LivingEntity) nearby.get(i);
                    TargetSelector.Candidate cand = scratch.candidates.get(i);
                    if (!TargetSelector.matchesCondition(cand, det.selector())) continue;
                    boolean inside = cylinder
                            ? cand.overlapsCylinder(inst.posX, inst.posY, inst.posZ, r)
                            : cand.distanceToPoint(inst.posX, inst.posY, inst.posZ) <= r + 1.0e-9;
                    if (!inside) continue;
                    Vec3 tc = target.getBoundingBox().getCenter();
                    SkillArchetypeMath.pullVelocity(inst.posX, inst.posY, inst.posZ, tc.x, tc.y, tc.z,
                            r, fx.pullStrength(), fx.liftStrength(), st.vecScratch);
                    Vec3 cur = target.getDeltaMovement();
                    target.setDeltaMovement(cur.x * 0.6 + st.vecScratch[0], cur.y * 0.55 + st.vecScratch[1], cur.z * 0.6 + st.vecScratch[2]);
                    target.hurtMarked = true;
                    target.fallDistance = 0.0F;
                }
            }

            if (!doPulse) return;

            TargetSelector.LosProbe los = losProbe(inst.level);
            // An uncapped chain previously seeded every eligible direct target.
            int[] directIndices = chainActive && det.maxTargets() == 0
                    ? scratch.beamIndices(scratch.candidates.size()) : scratch.indices;
            int count = cylinder
                    ? TargetSelector.collectCylinderOrdered(inst.posX, inst.posY, inst.posZ, r,
                            det.selector(), scratch.candidates, los, det.maxTargets(), directIndices)
                    : TargetSelector.collectOrdered(inst.posX, inst.posY, inst.posZ, r,
                            det.selector(), scratch.candidates, los, det.maxTargets(), directIndices);
            DamageSource src = CombatResolver.bypassCooldownMagicSource(inst.level, caster);
            if (chainActive) {
                double dmg = EngineExprSupport.evalStageDamage(st, inst.spec, stage, inst, inst.chargeRatio, caster, null, 0.0, tickNow);
                ChainResolver.resolvePulseAndChainFromSeeds(inst.posX, inst.posY, inst.posZ, r, dmg, det.chain(),
                        det.selector(), scratch.candidates, st.chainStageRelaysScratch, los,
                        directIndices, count, scratch.chainStrikes);
                if (!scratch.chainStrikes.isEmpty()) {
                    playCue(inst.level, inst.posX, inst.posY, inst.posZ,
                            fx.sounds().pulseSound(), SoundEvents.LIGHTNING_BOLT_IMPACT, 0.45f, 1.65f);
                    applyChainStrikes(st, inst.level, caster, inst.casterUuid, inst.spec, det.chain(),
                            src, new Vec3(inst.posX, inst.posY, inst.posZ), nearby, scratch.chainStrikes, inst);
                    if (fx.knockbackStrength() > 0.0) {
                        for (var strike : scratch.chainStrikes) {
                            LivingEntity t = findEntityById(nearby, strike.targetId());
                            if (t != null) {
                                double dist = Math.sqrt(t.getBoundingBox().distanceToSqr(new Vec3(inst.posX, inst.posY, inst.posZ)));
                                CombatResolver.applyKnockbackTarget(st, t, inst.posX, inst.posZ, 0, 1,
                                        fx.knockbackStrength(), fx.knockbackLift(), dist, r);
                            }
                        }
                    }
                }
                return;
            }

            if (count > 0 && !fx.sounds().pulseSound().isBlank()) {
                playCue(inst.level, inst.posX, inst.posY, inst.posZ, fx.sounds().pulseSound(), SoundEvents.BREEZE_WHIRL, 0.5f, 1.1f);
            }
            for (int k = 0; k < count; k++) {
                int candIdx = scratch.indices[k];
                LivingEntity target = findOrderedTarget(nearby, candIdx, scratch.candidates.get(candIdx).id());
                if (target == null) continue;
                Vec3 tc = target.getBoundingBox().getCenter();
                double dist = det.shape() == DetectorSpec.Shape.CYLINDER
                        ? Math.hypot(tc.x - inst.posX, tc.z - inst.posZ)
                        : Math.sqrt(target.getBoundingBox().distanceToSqr(new Vec3(inst.posX, inst.posY, inst.posZ)));
                if (dist > r + 1.0e-9) continue;
                if (!CombatResolver.tryClaimHitIcd(st, target, inst, tickNow)) continue;
                double dmg = EngineExprSupport.evalStageDamage(st, inst.spec, stage, inst, inst.chargeRatio, caster, target, dist, tickNow);
                double heal = EngineExprSupport.evalStageHeal(st, inst.spec, stage, inst, inst.chargeRatio, caster, target, dist, tickNow);
                if (dmg > 0.0 || heal > 0.0) {
                    HitOutcome outcome;
                    st.suppressDamageOnHitDepth++;
                    try {
                        outcome = CombatResolver.applyDamageAndOrHeal(inst.level, src, target, dmg, heal);
                    } finally {
                        st.suppressDamageOnHitDepth--;
                    }
                    CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec, tc, outcome, inst);
                    CombatResolver.recordKillIfDead(inst, outcome, target);
                } else if (!inst.spec.statuses().onHit().isEmpty() || !inst.spec.displacements().isEmpty()) {
                    HitOutcome touch = HitOutcome.of(true, 0.0, false);
                    CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec, tc, touch, inst);
                    inst.recordTouchTarget(target.getUUID());
                }
                if (fx.knockbackStrength() > 0.0) {
                    CombatResolver.applyKnockbackTarget(st, target, inst.posX, inst.posZ, 0, 1,
                            fx.knockbackStrength(), fx.knockbackLift(), dist, r);
                }
            }
        } finally {
            st.releaseDetectorScratch();
        }
    }

    private static void applyChainStrikes(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid,
            SkillSpec spec, DetectorSpec.ChainSpec chain, DamageSource src,
            Vec3 originPos, List<Entity> nearby, List<ChainResolver.StrikeEvent> strikes,
            StageInstance inst
    ) {
        for (int i = 0; i < strikes.size(); i++) {
            ChainResolver.StrikeEvent shock = strikes.get(i);
            Vec3 arcStart;
            if (shock.isChain()) {
                if (shock.sourceStageInstanceId() > 0L) {
                    StageInstance srcStage = findActiveStage(st, shock.sourceStageInstanceId());
                    arcStart = srcStage != null ? new Vec3(srcStage.posX, srcStage.posY, srcStage.posZ) : originPos;
                } else {
                    LivingEntity from = findEntityById(nearby, shock.sourceTargetId());
                    arcStart = from != null ? from.getBoundingBox().getCenter() : originPos;
                }
            } else {
                arcStart = originPos;
            }
            String arcVfx = shock.isChain() ? chain.chainArcVfxAsset() : chain.arcVfxAsset();
            if (shock.isStageRelay()) {
                StageInstance dstStage = findActiveStage(st, shock.stageInstanceId());
                if (dstStage == null) continue;
                CombatResolver.spawnElectricArcVfx(st, level, arcVfx, arcStart, new Vec3(dstStage.posX, dstStage.posY, dstStage.posZ));
                continue;
            }
            LivingEntity target = findEntityById(nearby, shock.targetId());
            if (target == null) continue;
            if (!CombatResolver.tryClaimHitIcd(st, target, inst, level.getGameTime())) continue;
            Vec3 arcEnd = target.getBoundingBox().getCenter();
            CombatResolver.spawnElectricArcVfx(st, level, arcVfx, arcStart, arcEnd);
            int srcEntityId = shock.isChain() && shock.sourceStageInstanceId() <= 0L
                    ? shock.sourceTargetId()
                    : (caster != null ? caster.getId() : -1);
            WorldVfxCues.sendDynamicTether(level, 0L, srcEntityId, target.getId(),
                    arcStart, arcEnd,
                    WorldVfxCues.accentColorForSkill(spec.id()), 0xFFF2FDFF,
                    0.065f, 0.12f, 0.42f, dev.runrender.runtime.network.EnginePayloads.TETHER_LIGHTNING);
            HitOutcome outcome;
            st.suppressDamageOnHitDepth++;
            try {
                outcome = CombatResolver.applyHitDamage(level, src, target, shock.damage());
            } finally {
                st.suppressDamageOnHitDepth--;
            }
            CombatResolver.applySkillHitEffects(st, level, caster, casterUuid, target, spec, arcEnd, outcome, inst);
            CombatResolver.recordKillIfDead(inst, outcome, target);
        }
    }

    private static StageInstance findActiveStage(EngineServerState st, long activeId) {
        for (int i = 0; i < st.activeStages.size(); i++) {
            StageInstance s = st.activeStages.get(i);
            if (s.activeId == activeId) return s;
        }
        return null;
    }

    private static void collectChainStageRelays(
            EngineServerState st, ServerLevel level, StageInstance sourceInst, Entity caster,
            DetectorSpec.ChainSpec chain, double ox, double oy, double oz, double searchR
    ) {
        st.chainStageRelaysScratch.clear();
        if (chain == null || !chain.allowsStageRelays()) return;
        double maxR2 = (searchR + 2.0) * (searchR + 2.0);
        for (int i = 0; i < st.activeStages.size(); i++) {
            StageInstance candidate = st.activeStages.get(i);
            if (candidate == sourceInst || candidate.level != level || candidate.pendingCancel) continue;
            if (!candidate.stage().effectiveTags().containsAll(chain.chainStageTags())) continue;
            boolean sameCaster = sourceInst != null && sourceInst.casterUuid != null
                    && sourceInst.casterUuid.equals(candidate.casterUuid);
            boolean allied = sameCaster || (sourceInst != null && StageInteractionRunner.areCastersAllied(sourceInst, candidate));
            if (!chain.chainStageRelation().matches(sameCaster, allied)) continue;
            double dx = candidate.posX - ox;
            double dy = candidate.posY - oy;
            double dz = candidate.posZ - oz;
            if (dx * dx + dy * dy + dz * dz > maxR2) continue;
            st.chainStageRelaysScratch.add(new ChainResolver.StageRelayNode(
                    candidate.activeId, candidate.posX, candidate.posY, candidate.posZ,
                    StageInteractionRunner.stageRadius(candidate)));
        }
    }

    private static boolean beamContact(Entity target, Vec3 muzzle, Vec3 end, double hitRadius) {
        AABB hitbox = target.getBoundingBox().inflate(hitRadius);
        return hitbox.contains(muzzle) || hitbox.clip(muzzle, end).isPresent();
    }

    private static void stepBeamDetector(EngineServerState st, StageInstance inst, Entity caster, long now) {
        if (!(inst.stage().motion() instanceof SkillMotionSpec.CasterAttached ca)) return;
        Vec3 muzzle = new Vec3(inst.posX, inst.posY, inst.posZ);
        Vec3 aim = new Vec3(inst.dirX, inst.dirY, inst.dirZ);
        double len = inst.travelled;
        if (len <= 0.0) return;

        Vec3 end = muzzle.add(aim.scale(len));
        double hitRadius = ca.hitRadius() * inst.context.radiusMultiplier();
        // Keep the original candidate padding, but never query a narrower box than the amplified beam.
        AABB sweepBox = new AABB(muzzle, end).inflate(Math.max(ca.hitRadius(), hitRadius) + 0.35);
        List<Entity> candidates = collectNearby(inst.level, sweepBox, caster, inst.casterUuid, inst.spec, inst, false);
        if (candidates.isEmpty()) return;

        StageEffectSpec fx = inst.stage().effects();
        DetectorSpec det = inst.stage().detector();
        DetectorSpec.ChainSpec chain = det.chain();
        var scratch = st.acquireDetectorScratch();
        EngineServerState.DetectorScratchFrame hopScratch = null;
        List<Entity> hopTargets = List.of();
        List<ChainResolver.StageRelayNode> hopRelays = List.of();
        // Hops run between centers and do not need the radial ground-origin lift.
        TargetSelector.LosProbe hopLos = chain.active() && det.selector().requireLos()
                ? (x0, y0, z0, x1, y1, z1) -> SkillAimQueries.hasLineOfSight(
                        inst.level, new Vec3(x0, y0, z0), new Vec3(x1, y1, z1))
                : null;
        try {
            collectCandidates(st, inst.level, inst.casterUuid, caster, inst.spec, det.selector(),
                    candidates, now, lockedUuid(st, inst.casterUuid), scratch.candidates);
            DamageSource src = CombatResolver.skillDamageSource(inst.level, caster,
                    fx.meleeDamageSource(), fx.bypassVanillaIframes());

            // Keep uncapped default beams in encounter order. For ranked beams, use the
            // block-clipped segment itself, not a second LOS probe to each target's center.
            boolean ranked = det.maxTargets() > 0 || det.selector().priority() != TargetConditionSpec.Priority.NEAREST
                    || !det.selector().prioritizeStatusId().isEmpty();
            int count = candidates.size();
            int[] order = ranked ? scratch.beamIndices(count) : null;
            if (ranked) {
                int matches = 0;
                for (int i = 0; i < count; i++) {
                    if (beamContact(candidates.get(i), muzzle, end, hitRadius)) order[matches++] = i;
                }
                count = TargetSelector.collectMatchedOrdered(muzzle.x, muzzle.y, muzzle.z, det.selector(),
                        scratch.candidates, det.maxTargets(), order, matches);
            }
            for (int k = 0; k < count; k++) {
                int i = ranked ? order[k] : k;
                LivingEntity target = (LivingEntity) candidates.get(i);
                if (!ranked && (!TargetSelector.matchesCondition(scratch.candidates.get(i), det.selector())
                        || !beamContact(target, muzzle, end, hitRadius))) continue;
                // As for cylinder pulses, claim ICD only for selected targets; do not backfill.
                if (!CombatResolver.tryClaimHitIcd(st, target, inst, now)) continue;

                if (chain.active() && hopScratch == null) {
                    // Build the larger graph once, only when a real beam contact can seed it.
                    // Keep direct contacts and their block-clipped ordering in the original list.
                    // Use the whole seed hitbox and the radial path's cumulative hop padding.
                    double hopReach = chain.maxHops() * chain.range() + 1.5;
                    AABB hopBox = sweepBox;
                    for (int j = 0; j < count; j++) {
                        Entity seed = candidates.get(ranked ? order[j] : j);
                        if (ranked || beamContact(seed, muzzle, end, hitRadius)) {
                            hopBox = hopBox.minmax(seed.getBoundingBox());
                        }
                    }
                    hopTargets = collectNearby(inst.level, hopBox.inflate(hopReach), caster, inst.casterUuid,
                            inst.spec, inst, false);
                    hopScratch = st.acquireDetectorScratch();
                    collectCandidates(st, inst.level, inst.casterUuid, caster, inst.spec, det.selector(),
                            hopTargets, now, lockedUuid(st, inst.casterUuid), hopScratch.candidates);
                    collectChainStageRelays(st, inst.level, inst, caster, chain,
                            muzzle.x, muzzle.y, muzzle.z, len + hopReach + 0.5);
                    // Hit callbacks can synchronously run another detector and reuse the relay scratch.
                    hopRelays = List.copyOf(st.chainStageRelaysScratch);
                }
                double targetDist = muzzle.distanceTo(target.getBoundingBox().getCenter());
                double dmg = EngineExprSupport.evalStageDamage(
                        st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, targetDist, now);
                double heal = EngineExprSupport.evalStageHeal(
                        st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, targetDist, now);
                HitOutcome outcome;
                st.suppressDamageOnHitDepth++;
                try {
                    outcome = CombatResolver.applyDamageAndOrHeal(inst.level, src, target, dmg, heal);
                } finally {
                    st.suppressDamageOnHitDepth--;
                }
                CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec,
                        target.getBoundingBox().getCenter(), outcome, inst);
                CombatResolver.recordKillIfDead(inst, outcome, target);
                if (fx.knockbackStrength() > 0.0 && target.isAlive() && !target.isRemoved()) {
                    Vec3 push = aim.scale(fx.knockbackStrength());
                    target.setDeltaMovement(target.getDeltaMovement().add(push.x, Math.max(0.05, push.y * 0.4), push.z));
                    target.hurtMarked = true;
                }
                if (hopScratch != null) {
                    int seedIndex = chainCandidateIndex(hopScratch.candidates, target.getId());
                    ChainResolver.resolveChainFromSeed(seedIndex, dmg, chain, det.selector(),
                            hopScratch.candidates, hopRelays, hopLos, hopScratch.chainStrikes);
                    applyChainStrikes(st, inst.level, caster, inst.casterUuid, inst.spec, chain,
                            src, target.getBoundingBox().getCenter(), hopTargets, hopScratch.chainStrikes, inst);
                }
            }
        } finally {
            if (hopScratch != null) st.releaseDetectorScratch();
            st.releaseDetectorScratch();
        }
    }

    private static int chainCandidateIndex(List<TargetSelector.Candidate> candidates, int entityId) {
        for (int i = 0; i < candidates.size(); i++) {
            if (candidates.get(i).id() == entityId) return i;
        }
        return -1;
    }

    static void stepConeSweep(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid,
            SkillSpec spec, SkillStageSpec stage, double chargeRatio, Vec3 look, long now,
            StageInstance inst
    ) {
        if (caster == null) return;
        if (!(stage.motion() instanceof SkillMotionSpec.CasterAttached ca)) return;
        DetectorSpec det = stage.detector();
        StageEffectSpec fx = stage.effects();

        Vec3 eyes = caster.getEyePosition();
        Vec3 centerPos = caster.position();
        double range = ca.range();
        double vertTol = Math.max(0.5, det.verticalTolerance());
        AABB box = caster.getBoundingBox().inflate(range + 1.0, vertTol, range + 1.0);
        List<Entity> nearby = collectNearby(level, box, caster, casterUuid, spec, inst, false);
        if (nearby.isEmpty()) {
            return;
        }

        var scratch = st.acquireDetectorScratch();
        try {
            collectCandidates(st, level, casterUuid, caster, spec, det.selector(), nearby, now, lockedUuid(st, casterUuid), scratch.candidates);
            double halfAngle = Math.max(1.0, det.halfAngleDeg());

            // Filter candidates strictly inside the cone first, then sort by condition/angle.
            scratch.candidates.removeIf(c -> {
                if (!TargetSelector.matchesCondition(c, det.selector())) return true;
                double halfR = Math.max(c.maxX() - c.minX(), c.maxZ() - c.minZ()) * 0.5;
                double score = SkillArchetypeMath.sweepScoreSq(
                        centerPos.x, centerPos.y, centerPos.z, look.x, look.z,
                        range, halfAngle, vertTol, c.centerX(), c.minY(), c.centerZ(), halfR);
                return score < 0.0;
            });
            if (scratch.candidates.isEmpty()) {
                return;
            }

            // LOS must start at eye height, not the caster's feet: a feet-level probe lands inside
            // a ground-level target's own AABB, so clipBlocks stops on that target and every
            // candidate is rejected. Using eyes also matches what the cone/scoring math assumes.
            TargetSelector.LosProbe los = (x0, y0, z0, x1, y1, z1) ->
                    SkillAimQueries.hasLineOfSight(level, eyes, new Vec3(x1, y1, z1));
            int limit = TargetSelector.collectOrdered(centerPos.x, centerPos.y, centerPos.z, range + 2.0,
                    det.selector(), scratch.candidates, los, det.maxTargets(), scratch.indices);

            DamageSource src = CombatResolver.skillDamageSource(level, caster,
                    fx.meleeDamageSource(), fx.bypassVanillaIframes());
            for (int i = 0; i < limit; i++) {
                var cand = scratch.candidates.get(scratch.indices[i]);
                LivingEntity target = findEntityById(nearby, cand.id());
                if (target == null) continue;
                double dist = Math.hypot(cand.centerX() - centerPos.x, cand.centerZ() - centerPos.z);
                double dmg = EngineExprSupport.evalStageDamage(st, spec, stage, inst, chargeRatio, caster, target, dist, now);
                double heal = EngineExprSupport.evalStageHeal(st, spec, stage, inst, chargeRatio, caster, target, dist, now);
                HitOutcome out = CombatResolver.resolveSkillHit(st, level, caster, casterUuid, target, spec, src, dmg, heal,
                        centerPos.x, centerPos.z, look.x, look.z,
                        fx.knockbackStrength(), fx.knockbackLift(), dist, range, target.getBoundingBox().getCenter(), inst);
                CombatResolver.recordKillIfDead(inst, out, target);
            }
        } finally {
            st.releaseDetectorScratch();
        }
    }

    private static void stepWallDetector(
            EngineServerState st, StageInstance inst, Entity caster, long now, boolean doDamagePulse
    ) {
        if (!(inst.stage().motion() instanceof SkillMotionSpec.WallFrame wf)) return;
        NormalWallFrame frame = inst.wallFrame;
        if (frame == null) return;
        StageEffectSpec fx = inst.stage().effects();
        double halfThick = wf.halfThickness();
        double pad = Math.max(frame.wallWidth() * 0.5, halfThick) + 1.5;
        AABB search = new AABB(
                frame.centerX() - pad, frame.baseY() - 0.5, frame.centerZ() - pad,
                frame.centerX() + pad, frame.baseY() + frame.wallHeight() + 1.0, frame.centerZ() + pad);

        if (fx.blockProjectiles()) {
            List<Projectile> incoming = inst.level.getEntitiesOfClass(Projectile.class, search,
                    p -> p.isAlive() && !p.isRemoved()
                            && (p.getOwner() == null || SkillAimQueries.canTarget(caster, inst.casterUuid, p.getOwner(), inst.spec.targetFilter())));
            for (int i = 0; i < incoming.size(); i++) {
                Projectile p = incoming.get(i);
                if (frame.contains(p.getX(), p.getY(), p.getZ(), halfThick + 0.5)
                        || frame.intersectsSegment(p.xo, p.yo, p.zo, p.getX(), p.getY(), p.getZ(), halfThick, 0.35)) {
                    playWallBlockCue(st, inst, p.getX(), p.getY(), p.getZ());
                    p.discard();
                }
            }
        }

        boolean mightAffect = !fx.minDamageExpr().isConstant()
                || !fx.maxDamageExpr().isConstant()
                || fx.minDamage() > 0.0
                || fx.maxDamage() > 0.0
                || fx.hasAnyHeal();
        if (!fx.repelEnemies() && !mightAffect) return;
        List<Entity> foes = collectNearby(inst.level, search, caster, inst.casterUuid, inst.spec, inst, false);
        if (foes.isEmpty()) return;

        DamageSource src = CombatResolver.skillDamageSource(inst.level, caster,
                fx.meleeDamageSource(), fx.bypassVanillaIframes());
        for (int i = 0; i < foes.size(); i++) {
            LivingEntity target = (LivingEntity) foes.get(i);
            Vec3 tc = target.getBoundingBox().getCenter();
            if (!frame.contains(tc.x, tc.y, tc.z, halfThick + 0.45)) continue;
            if (fx.repelEnemies() && fx.knockbackStrength() > 0.0) {
                double sign = frame.signedNormalOffset(tc.x, tc.z) >= 0.0 ? 1.0 : -1.0;
                Vec3 cur = target.getDeltaMovement();
                target.setDeltaMovement(
                        cur.x * 0.4 + frame.normalX() * sign * fx.knockbackStrength(),
                        Math.max(cur.y, 0.14),
                        cur.z * 0.4 + frame.normalZ() * sign * fx.knockbackStrength());
                target.hurtMarked = true;
            }
            if (doDamagePulse) {
                double dist = caster != null ? caster.position().distanceTo(tc) : 0.0;
                double contactDmg = EngineExprSupport.evalStageDamage(
                        st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, dist, now);
                double contactHeal = EngineExprSupport.evalStageHeal(
                        st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, dist, now);
                if ((contactDmg > 0.0 || contactHeal > 0.0) && CombatResolver.tryClaimHitIcd(st, target, inst, now)) {
                    HitOutcome outcome;
                    st.suppressDamageOnHitDepth++;
                    try {
                        outcome = CombatResolver.applyDamageAndOrHeal(inst.level, src, target, contactDmg, contactHeal);
                    } finally {
                        st.suppressDamageOnHitDepth--;
                    }
                    CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec, tc, outcome, inst);
                    CombatResolver.recordKillIfDead(inst, outcome, target);
                }
            }
        }
    }

    static void playWallBlockCue(EngineServerState st, StageInstance wallInst, double x, double y, double z) {
        StageEffectSpec fx = wallInst.stage().effects();
        playCue(wallInst.level, x, y, z, fx.sounds().pulseSound(), SoundEvents.SHIELD_BLOCK.value(), 0.85f, 1.25f);
        Identifier blockId = EngineHudSync.resolveAssetId(st, LogUtils.getLogger(), fx.secondaryVfxAsset());
        if (blockId != null && wallInst.wallFrame != null) {
            VfxServerRuntime.start(blockId,
                    VfxAnchor.world(wallInst.level, x, y, z,
                            CombatResolver.yawDegFromAim(new Vec3(wallInst.wallFrame.normalX(), 0, wallInst.wallFrame.normalZ())), 0.0f),
                    null, false, Map.of(), 0.75);
        }
    }

    private static void stepLinkedTarget(
            EngineServerState st, StageInstance inst, Entity caster, long now, Logger logger
    ) {
        if (inst.tetheredTargetUuid == null || caster == null) return;
        Entity te = inst.level.getEntity(inst.tetheredTargetUuid);
        if (!(te instanceof LivingEntity target) || !target.isAlive() || target.isRemoved()) return;
        StageEffectSpec fx = inst.stage().effects();
        double breakRange = inst.stage().motion() instanceof SkillMotionSpec.LinkedTether lt ? lt.breakRange() : 18.0;
        Vec3 eyes = caster.getEyePosition();
        Vec3 tc = target.getBoundingBox().getCenter();

        if (!fx.pulseVfxAsset().isBlank()) {
            Identifier pulseId = EngineHudSync.resolveAssetId(st, logger, fx.pulseVfxAsset());
            if (pulseId != null) {
                VfxServerRuntime.start(pulseId, VfxAnchor.entity(target), null, false,
                        Map.of("diameter", Math.max(1.2, target.getBbWidth() * 1.8),
                                "heightOffset", target.getBbHeight() * 0.5),
                        0.45);
            }
        }
        if (Math.abs(fx.pullStrength()) > 1.0e-6) {
            SkillArchetypeMath.pullVelocity(eyes.x, eyes.y, eyes.z, tc.x, tc.y, tc.z,
                    breakRange, fx.pullStrength(), 0.03, st.vecScratch);
            Vec3 cur = target.getDeltaMovement();
            target.setDeltaMovement(cur.x * 0.65 + st.vecScratch[0], cur.y * 0.65 + st.vecScratch[1], cur.z * 0.65 + st.vecScratch[2]);
            target.hurtMarked = true;
        }
        double dist = eyes.distanceTo(tc);
        double linkedDmg = EngineExprSupport.evalStageDamage(st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, dist, now);
        double linkedHeal = EngineExprSupport.evalStageHeal(st, inst.spec, inst.stage(), inst, inst.chargeRatio, caster, target, dist, now);
        if ((linkedDmg > 0.0 || linkedHeal > 0.0) && CombatResolver.tryClaimHitIcd(st, target, inst, now)) {
            DamageSource src = CombatResolver.bypassCooldownMagicSource(inst.level, caster);
            HitOutcome outcome;
            st.suppressDamageOnHitDepth++;
            try {
                outcome = CombatResolver.applyDamageAndOrHeal(inst.level, src, target, linkedDmg, linkedHeal);
            } finally {
                st.suppressDamageOnHitDepth--;
            }
            CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec, tc, outcome, inst);
            CombatResolver.recordKillIfDead(inst, outcome, target);
        }
    }

    static Vec3 playBurstVisual(EngineServerState st, StageInstance inst, String vfxOverride, Logger logger) {
        Vec3 center = inst.wallFrame != null
                ? new Vec3(inst.wallFrame.centerX(), inst.wallFrame.baseY() + inst.wallFrame.wallHeight() * 0.4, inst.wallFrame.centerZ())
                : new Vec3(inst.posX, inst.posY + 0.5, inst.posZ);

        Identifier vfxId = EngineHudSync.resolveAssetId(st, logger, vfxOverride);
        if (vfxId != null) {
            float yaw = inst.wallFrame != null
                    ? CombatResolver.yawDegFromAim(new Vec3(inst.wallFrame.normalX(), 0, inst.wallFrame.normalZ())) : 0.0f;
            double r = inst.resolvedDetectorRadius;
            Map<String, Double> params = inst.wallFrame != null
                    ? Map.of("width", inst.wallFrame.wallWidth())
                    : (r > 0.0 ? Map.of("radius", r, "diameter", r * 2.0) : Map.of());
            VfxServerRuntime.start(vfxId, VfxAnchor.world(inst.level, center.x, center.y, center.z, yaw, 0.0f),
                    null, false, params, 1.0);
        }
        return center;
    }

    static void resolveEndOrRecastBurst(
            EngineServerState st, StageInstance inst, Entity caster,
            double damage, double forceStrength, String vfxOverride, SoundEvent fallbackSound, Logger logger
    ) {
        resolveEndOrRecastBurst(st, inst, caster, ExprValue.constant(damage), forceStrength, vfxOverride, fallbackSound, logger);
    }

    static void resolveEndOrRecastBurst(
            EngineServerState st, StageInstance inst, Entity caster,
            ExprValue damageExpr, double forceStrength, String vfxOverride, SoundEvent fallbackSound, Logger logger
    ) {
        SkillStageSpec stage = inst.stage();
        StageEffectSpec fx = stage.effects();
        long now = inst.level.getGameTime();
        Vec3 center = playBurstVisual(st, inst, vfxOverride, logger);

        if (inst.tetheredTargetUuid != null && caster != null) {
            if (inst.level.getEntity(inst.tetheredTargetUuid) instanceof LivingEntity target && target.isAlive() && !target.isRemoved()) {
                Vec3 eyes = caster.getEyePosition();
                Vec3 tc = target.getBoundingBox().getCenter();
                double dist = Math.max(1.0, eyes.distanceTo(tc));
                Vec3 pullDir = eyes.subtract(tc).scale(1.0 / dist);
                if (forceStrength > 0.0) {
                    target.setDeltaMovement(pullDir.x * forceStrength,
                            Math.max(0.2, pullDir.y * forceStrength + 0.15),
                            pullDir.z * forceStrength);
                    target.hurtMarked = true;
                }
                playCue(inst.level, tc.x, tc.y, tc.z, fx.sounds().endSound(), SoundEvents.CHAIN_BREAK, 1.0f, 0.9f);
                double dmg = EngineExprSupport.evalExprField(st, inst.spec.id(), "stage[" + stage.id() + "].burst_damage",
                        damageExpr, inst, inst.chargeRatio, caster, target, eyes.distanceTo(tc), now)
                        * inst.context.damageMultiplier();
                if (dmg > 0.0) {
                    DamageSource src = CombatResolver.bypassCooldownMagicSource(inst.level, caster);
                    HitOutcome outcome;
                    st.suppressDamageOnHitDepth++;
                    try {
                        outcome = CombatResolver.applyHitDamage(inst.level, src, target, dmg);
                    } finally {
                        st.suppressDamageOnHitDepth--;
                    }
                    CombatResolver.applySkillHitEffects(st, inst.level, caster, inst.casterUuid, target, inst.spec, tc, outcome, inst);
                    CombatResolver.recordKillIfDead(inst, outcome, target);
                }
            }
            return;
        }

        playCue(inst.level, center.x, center.y, center.z, fx.sounds().endSound(), fallbackSound, 1.1f, 0.9f);
        double reach = inst.wallFrame != null
                ? Math.max(inst.wallFrame.wallWidth() * 0.65, 2.5)
                : inst.scaledDetectorRadius();
        if (reach <= 0.0) return;

        AABB box = inst.wallFrame != null
                ? new AABB(center.x - reach, inst.wallFrame.baseY() - 0.5, center.z - reach,
                center.x + reach, inst.wallFrame.baseY() + inst.wallFrame.wallHeight() + 1.0, center.z + reach)
                // Query around the same raised center as the exact test. AABB overlap
                // is strict, so include tangencies by rounding the bounds outward.
                : new AABB(Math.nextDown(center.x - reach), Math.nextDown(center.y - reach), Math.nextDown(center.z - reach),
                Math.nextUp(center.x + reach), Math.nextUp(center.y + reach), Math.nextUp(center.z + reach));
        List<Entity> nearby = collectNearby(inst.level, box, caster, inst.casterUuid, inst.spec, inst, inst.wallFrame == null);
        DamageSource src = CombatResolver.bypassCooldownMagicSource(inst.level, caster);
        for (int i = 0; i < nearby.size(); i++) {
            LivingEntity target = (LivingEntity) nearby.get(i);
            double dist = Math.sqrt(target.getBoundingBox().distanceToSqr(center));
            if (dist > reach) continue;
            double casterDist = caster != null ? caster.position().distanceTo(target.getBoundingBox().getCenter()) : dist;
            double baseBurstDmg = EngineExprSupport.evalExprField(st, inst.spec.id(), "stage[" + stage.id() + "].burst_damage",
                    damageExpr, inst, inst.chargeRatio, caster, target, casterDist, now) * inst.context.damageMultiplier();
            double dmg = stage.detector().radialFalloff()
                    ? ProjectileKinematics.aoeDamageAtDistance(baseBurstDmg, dist, reach) : baseBurstDmg;
            double fbX = inst.wallFrame != null ? inst.wallFrame.normalX() : 0.0;
            double fbZ = inst.wallFrame != null ? inst.wallFrame.normalZ() : 1.0;
            HitOutcome out = CombatResolver.resolveSkillHit(st, inst.level, caster, inst.casterUuid, target, inst.spec, src, dmg,
                    center.x, center.z, fbX, fbZ, forceStrength, 0.35, dist, reach, center, inst);
            CombatResolver.recordKillIfDead(inst, out, target);
        }
    }

    private static List<Entity> collectNearby(
            ServerLevel level, AABB box, Entity caster, UUID casterUuid,
            SkillSpec spec, StageInstance inst, boolean defaultIncludeCasterBox
    ) {
        TargetFilter filter = spec.targetFilter();
        if (filter.mode() == TargetFilter.Mode.SELF_ONLY) {
            if (caster instanceof LivingEntity
                    && box.intersects(caster.getBoundingBox())
                    && (inst == null || !inst.context.shouldExclude(caster.getUUID()))
                    && SkillAimQueries.canTarget(caster, casterUuid, caster, filter)) {
                return List.of(caster);
            }
            return List.of();
        }
        Entity exclude = (defaultIncludeCasterBox || filter.allowsSelf()) ? null : caster;
        return level.getEntities(exclude, box, e ->
                (inst == null || !inst.context.shouldExclude(e.getUUID()))
                        && SkillAimQueries.canTarget(caster, casterUuid, e, filter));
    }

    private static TargetSelector.LosProbe losProbe(ServerLevel level) {
        return (x0, y0, z0, x1, y1, z1) ->
                SkillAimQueries.hasLineOfSight(level, new Vec3(x0, y0 + 0.05, z0), new Vec3(x1, y1, z1));
    }

    static void playCue(
            ServerLevel level, double x, double y, double z,
            String customSoundId, SoundEvent fallback, float volume, float pitch
    ) {
        SoundEvent chosen = fallback;
        if (customSoundId != null && !customSoundId.isBlank()) {
            Identifier id = Identifier.tryParse(customSoundId);
            if (id != null) {
                chosen = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(fallback);
            }
        }
        if (chosen != null) {
            level.playSound(null, x, y, z, chosen, SoundSource.PLAYERS, volume, pitch);
        }
    }

    private static final class LogUtils {
        static Logger getLogger() {
            return com.mojang.logging.LogUtils.getLogger();
        }
    }
}
