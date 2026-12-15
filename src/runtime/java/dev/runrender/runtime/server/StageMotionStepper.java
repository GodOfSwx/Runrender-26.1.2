package dev.runrender.runtime.server;

import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.HomingSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-tick motion simulation, homing steering, projectile hit probing, and terminal handling
 * for active {@link StageInstance} instances.
 */
final class StageMotionStepper {
    private StageMotionStepper() {}

    /** Returns {@code true} if the stage instance remains active after this tick. */
    static boolean stepSingle(
            MinecraftServer server, EngineServerState st, StageInstance inst, int listIndex, long now
    ) {
        inst.resetStepOutcome();
        SkillStageSpec stage = inst.stage();
        SkillMotionSpec motion = stage.motion();
        Entity caster = CombatResolver.resolveCasterEntity(inst.level, inst.casterUuid, inst.casterRef);
        boolean beamContact = motion instanceof SkillMotionSpec.CasterAttached && inst.cadence == null
                && stage.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE;
        // Repeated contact beams retire separately. Their authored delay + tail already covers
        // the one shot; a session keepalive would outlive the stage that can stop it.
        if (inst.sustainSessionId > 0L && inst.vfxInstanceId > 0L && (now - inst.stageStartTick) % 40L == 0L
                && (!beamContact || inst.spec.sustain().repeatIntervalTicks() == 0)) {
            VfxServerRuntime.extendMinimumSeconds(inst.vfxInstanceId, 8.0);
        }

        switch (motion) {
            case SkillMotionSpec.Straight straight -> {
                if (straight.maxBounces() > 0 && inst.level.getGameTime() == inst.launchTick) return true;
                applyHomingIfEnabled(st, inst, caster, straight.homing(), now);
                if (straight.homing().active()) {
                    inst.straightKinematics.steerDirection(inst.dirX, inst.dirY, inst.dirZ);
                }
                ProjectileKinematics.Event term = inst.straightKinematics.step(
                        stageProbe(st, inst, straight), inst.probeHit, inst.context.speedMultiplier());
                inst.posX = inst.straightKinematics.x();
                inst.posY = inst.straightKinematics.y();
                inst.posZ = inst.straightKinematics.z();
                inst.dirX = inst.straightKinematics.dirX();
                inst.dirY = inst.straightKinematics.dirY();
                inst.dirZ = inst.straightKinematics.dirZ();
                if ((straight.homing().active() || inst.vfxServerWorldDriven) && inst.vfxInstanceId > 0L) {
                    VfxServerRuntime.moveWorld(inst.vfxInstanceId, new Vec3(inst.posX, inst.posY, inst.posZ));
                }
                if (term != null) {
                    if (StageInteractionRunner.checkIncomingTerminalInteraction(st, inst, now)) {
                        if (inst.pendingCancel) {
                            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        return true;
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now,
                            switch (term.kind()) {
                                case BLOCK -> BallisticMotionMath.Outcome.BLOCK_HIT;
                                case ENTITY -> BallisticMotionMath.Outcome.ENTITY_HIT;
                                case UNLOADED -> BallisticMotionMath.Outcome.UNLOADED;
                                default -> BallisticMotionMath.Outcome.EXPIRED;
                            }, term.targetEntityId());
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                return true;
            }
            case SkillMotionSpec.GravityBallistic grav -> {
                applyHomingIfEnabled(st, inst, caster, grav.homing(), now);
                if (grav.homing().active()) {
                    double curSpeed = Math.hypot(Math.hypot(inst.velX, inst.velY), inst.velZ);
                    inst.velX = inst.dirX * curSpeed;
                    inst.velY = inst.dirY * curSpeed;
                    inst.velZ = inst.dirZ * curSpeed;
                }
                BallisticMotionMath.GroundProbe gp = (wx, refY, wz, su, md) ->
                        SkillAimQueries.sampleTerrainSurfaceY(inst.level, wx, refY, wz, su, md, st.terrainPosScratch);
                BallisticMotionMath.SegmentSweepProbe sp = SkillAimQueries.segmentProbe(
                        inst.level, caster, inst.casterUuid, inst.context::shouldExclude,
                        grav.maxBounces() > 0, inst.spec.targetFilter());
                BallisticMotionMath.stepGravity(inst.posX, inst.posY, inst.posZ,
                        inst.velX, inst.velY, inst.velZ, grav.gravityPerTick(), grav.hitRadius(),
                        grav.maxRange() - inst.travelled, grav.ground(), gp, sp, inst.probeHit, st.motionStepScratch);
                var step = st.motionStepScratch;
                inst.posX = step.x; inst.posY = step.y; inst.posZ = step.z;
                inst.velX = step.vx; inst.velY = step.vy; inst.velZ = step.vz;
                inst.travelled += step.segmentTravelled;
                double vLen = Math.hypot(Math.hypot(inst.velX, inst.velY), inst.velZ);
                if (vLen > 1.0e-6) {
                    inst.dirX = inst.velX / vLen; inst.dirY = inst.velY / vLen; inst.dirZ = inst.velZ / vLen;
                }
                VfxServerRuntime.moveWorld(inst.vfxInstanceId, new Vec3(inst.posX, inst.posY, inst.posZ));
                BallisticMotionMath.Outcome outcome = step.outcome;
                if (outcome != BallisticMotionMath.Outcome.CONTINUE) {
                    if (StageInteractionRunner.checkIncomingTerminalInteraction(st, inst, now)) {
                        if (inst.pendingCancel) {
                            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        return true;
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, outcome, step.targetEntityId);
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                return true;
            }
            case SkillMotionSpec.ArcBezier arc -> {
                double ds = (arc.speedPerTick() * inst.context.speedMultiplier()) / Math.max(1.0e-4, inst.arcLength);
                double nextS = Math.min(1.0, inst.arcProgress + ds);
                BallisticMotionMath.GroundProbe gp = (wx, refY, wz, su, md) ->
                        SkillAimQueries.sampleTerrainSurfaceY(inst.level, wx, refY, wz, su, md, st.terrainPosScratch);
                BallisticMotionMath.SegmentSweepProbe sp = SkillAimQueries.segmentProbe(
                        inst.level, caster, inst.casterUuid, inst.context::shouldExclude,
                        false, inst.spec.targetFilter());
                BallisticMotionMath.stepArcSegment(
                        inst.posX, inst.posY, inst.posZ,
                        inst.arcOriginX, inst.arcOriginY, inst.arcOriginZ,
                        inst.arcTargetX, inst.arcTargetY, inst.arcTargetZ,
                        arc.arcHeight(), inst.arcProgress, nextS, arc.hitRadius(),
                        arc.ground(), gp, sp, inst.probeHit, st.motionPosScratch, st.motionStepScratch);
                var step = st.motionStepScratch;
                inst.arcProgress = nextS;
                inst.posX = step.x; inst.posY = step.y; inst.posZ = step.z;
                inst.travelled += step.segmentTravelled;
                VfxServerRuntime.moveWorld(inst.vfxInstanceId, new Vec3(inst.posX, inst.posY, inst.posZ));
                if (step.outcome != BallisticMotionMath.Outcome.CONTINUE) {
                    if (StageInteractionRunner.checkIncomingTerminalInteraction(st, inst, now)) {
                        if (inst.pendingCancel) {
                            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        return true;
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, step.outcome, step.targetEntityId);
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                return true;
            }
            case SkillMotionSpec.TerrainFollow tf -> {
                applyHomingIfEnabled(st, inst, caster, tf.homing(), now);
                Vec3 hAim = SkillAimQueries.horizontalAim(new Vec3(inst.dirX, 0.0, inst.dirZ), 0.0);
                inst.dirX = hAim.x; inst.dirY = 0.0; inst.dirZ = hAim.z;
                double remaining = Math.max(0.0, tf.maxRange() - inst.travelled);
                double advance = Math.min(tf.speedPerTick() * inst.context.speedMultiplier(), remaining);
                double checkX = inst.posX + inst.dirX * advance;
                double checkZ = inst.posZ + inst.dirZ * advance;
                if (!inst.level.isLoaded(st.terrainPosScratch.set((int) Math.floor(checkX), (int) Math.floor(inst.posY), (int) Math.floor(checkZ)))) {
                    StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                double moved = 0.0;
                boolean clear = true;
                while (moved < advance - 1.0e-9 && clear) {
                    double chunk = Math.min(SkillAimQueries.TERRAIN_STEP_SIZE, advance - moved);
                    clear = SkillAimQueries.advanceTerrainFollowStep(
                            inst.level, inst.posX, inst.posY, inst.posZ, hAim, chunk,
                            tf.hitRadius(), tf.ground(), st.terrainSweepScratch);
                    inst.posX = st.terrainSweepScratch.x;
                    inst.posY = st.terrainSweepScratch.y;
                    inst.posZ = st.terrainSweepScratch.z;
                    moved += chunk;
                }
                Vec3 curPos = new Vec3(inst.posX, inst.posY, inst.posZ);
                VfxServerRuntime.moveWorld(inst.vfxInstanceId, curPos);
                if (!clear) {
                    if (inst.cadence != null && inst.cadence.tryPulse(now)) {
                        StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, true, StageRunner.LOGGER);
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, BallisticMotionMath.Outcome.BLOCK_HIT, -1);
                }
                inst.travelled += advance;
                if ((now & 3L) == 0L) {
                    WorldVfxCues.sendTerrainImpact(inst.level, inst.posX, inst.posY, inst.posZ,
                            (float) Math.max(0.8, tf.hitRadius()), 4,
                            dev.runrender.runtime.network.EnginePayloads.DECAL_NONE,
                            0xFFFFFFFF, 0.9f, (float) (-inst.dirX * 0.25), 1.0f, (float) (-inst.dirZ * 0.25));
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                if (now >= inst.endTick || inst.travelled >= tf.maxRange() - 1.0e-9) {
                    return finishMovingTerminal(st, inst, caster, listIndex, now, BallisticMotionMath.Outcome.EXPIRED, -1);
                }
                return true;
            }
            case SkillMotionSpec.Stationary ignored -> {
                if (now >= inst.endTick) {
                    boolean hasEndPop = !stage.effects().endPopDamageExpr().isConstant()
                            || stage.effects().endPopDamage() > 0.0
                            || stage.effects().endPopKnockback() > 0.0;
                    if (hasEndPop) {
                        StageRunner.signal(st, inst, now, inst.spec.vfx().hitSignal(),
                                new Vec3(inst.posX, inst.posY + 0.6, inst.posZ), new Vec3(0, 0, 1));
                        StageDetectorRunner.resolveEndOrRecastBurst(st, inst, caster,
                                stage.effects().endPopDamageExpr(), stage.effects().endPopKnockback(),
                                "", SoundEvents.WIND_CHARGE_BURST.value(), StageRunner.LOGGER);
                        if (stage.transitions().onKill().isPresent() && inst.consumeKillAnchor()) {
                            return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().onKill(), true);
                        }
                    }
                    return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                boolean active = inst.envelope == null
                        || (inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0)
                        || inst.envelope.isGameplayActive(now - inst.stageStartTick);
                if (active) {
                    boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, StageRunner.LOGGER);
                    if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.WallFrame ignored -> {
                if (now >= inst.endTick) {
                    return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                boolean active = inst.envelope == null
                        || (inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0)
                        || inst.envelope.isGameplayActive(now - inst.stageStartTick);
                if (active) {
                    boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, StageRunner.LOGGER);
                    if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.CasterAttached ca -> {
                if (stage.detector().shape() == DetectorSpec.Shape.CONE_SWEEP) {
                    if (now < inst.endTick) return true;
                    if (caster instanceof ServerPlayer sp && sp.level() == inst.level && EngineHudSync.canCast(sp)) {
                        StageDetectorRunner.stepConeSweep(st, inst.level, sp, inst.casterUuid, inst.spec, stage,
                                inst.chargeRatio, new Vec3(inst.dirX, inst.dirY, inst.dirZ), now, inst);
                        if (StageRunner.trySwitchOnKill(st, inst, sp, now)) return true;
                    }
                    StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                    return false;
                }
                ServerPlayer sp = server.getPlayerList().getPlayer(inst.casterUuid);
                if (sp == null && inst.casterRef != null && inst.casterRef.get() instanceof ServerPlayer cached) sp = cached;
                if (sp == null || sp.level() != inst.level || !EngineHudSync.canCast(sp)) {
                    StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                if (inst.cadence != null && inst.cadence.isExpired(now)) {
                    return StageRunner.handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), true);
                }
                boolean beamDue = beamContact && now >= inst.endTick;
                if (beamDue && inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0) {
                    return StageRunner.handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), true);
                }
                Vec3 eyes = sp.getEyePosition();
                LivingEntity target = TargetLockService.resolveLockedTargetForCast(st, sp, inst.spec, eyes);
                Vec3 aim = SkillAimQueries.resolveAim(eyes, sp.getLookAngle(), target, st.vecScratch);
                CastOriginSpec originSpec = inst.spec.resolvedCastOrigin();
                Vec3 muzzle;
                Vec3 beamDir;
                double len;
                boolean sendPose;
                if (originSpec.isPlainEyeForward()) {
                    muzzle = eyes.add(aim.scale(ca.launchForwardOffset()));
                    beamDir = aim;
                    len = SkillAimQueries.beamLength(eyes,
                            SkillAimQueries.traceBeam(inst.level, eyes, aim, ca.launchForwardOffset(), ca.range()),
                            ca.launchForwardOffset(), ca.range());
                    sendPose = target != null;
                } else {
                    muzzle = CastOriginResolver.resolveSafeWorldOrigin(inst.level, sp, originSpec, aim);
                    Vec3 aimPoint = CastOriginResolver.resolveAimTargetPoint(inst.level, sp, eyes, aim,
                            ca.range() + Math.max(0.0, originSpec.forwardOffset()), inst.spec.targetFilter(), target);
                    beamDir = CastOriginResolver.convergeDirection(muzzle, aimPoint, aim);
                    var hit = SkillAimQueries.clipBlocks(inst.level, muzzle, muzzle.add(beamDir.scale(ca.range())));
                    len = hit.getType() == HitResult.Type.MISS ? ca.range() : muzzle.distanceTo(hit.getLocation());
                    sendPose = true;
                }
                inst.posX = muzzle.x; inst.posY = muzzle.y; inst.posZ = muzzle.z;
                inst.dirX = beamDir.x; inst.dirY = beamDir.y; inst.dirZ = beamDir.z;
                inst.travelled = len;
                String lp = stage.effects().lengthParam().isBlank() ? "beamLength" : stage.effects().lengthParam();
                VfxServerRuntime.updateBeamAnchor(inst.vfxInstanceId, muzzle, sendPose ? beamDir : null, lp, len);
                boolean pulse = beamDue || (inst.cadence != null && inst.cadence.tryPulse(now));
                if (pulse) {
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, sp, now, true, StageRunner.LOGGER);
                    if (StageRunner.trySwitchOnKill(st, inst, sp, now)) return true;
                }
                if (beamDue) {
                    if (!st.activeStages.contains(inst)) return false; // Terminal on-kill route already retired it.
                    return StageRunner.handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), true);
                }
                return true;
            }
            case SkillMotionSpec.LinkedTether lt -> {
                ServerPlayer sp = server.getPlayerList().getPlayer(inst.casterUuid);
                if (sp == null && inst.casterRef != null && inst.casterRef.get() instanceof ServerPlayer cached) sp = cached;
                Entity te = inst.tetheredTargetUuid == null ? null : inst.level.getEntity(inst.tetheredTargetUuid);
                if (sp == null || sp.level() != inst.level || !EngineHudSync.canCast(sp)
                        || !(te instanceof LivingEntity target) || !target.isAlive() || target.isRemoved()) {
                    StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    WorldVfxCues.stopDynamicTether(inst.level, inst.activeId, inst.posX, inst.posY, inst.posZ);
                    return false;
                }
                Vec3 eyes = sp.getEyePosition();
                Vec3 tc = target.getBoundingBox().getCenter();
                double dist = eyes.distanceTo(tc);
                if (dist > lt.breakRange()) {
                    WorldVfxCues.stopDynamicTether(inst.level, inst.activeId, tc.x, tc.y, tc.z);
                    if (stage.effects().breakDamage() > 0.0) {
                        var src = CombatResolver.bypassCooldownMagicSource(inst.level, sp);
                        dev.runrender.engine.model.HitOutcome outcome;
                        st.suppressDamageOnHitDepth++;
                        try {
                            outcome = CombatResolver.applyHitDamage(inst.level, src, target, stage.effects().breakDamage());
                        } finally {
                            st.suppressDamageOnHitDepth--;
                        }
                        CombatResolver.applySkillHitEffects(st, inst.level, sp, inst.casterUuid, target, inst.spec, tc, outcome, inst);
                        CombatResolver.recordKillIfDead(inst, outcome, target);
                    }
                    if (StageRunner.trySwitchOnKill(st, inst, sp, now)) return true;
                    Identifier breakId = EngineHudSync.resolveAssetId(st, StageRunner.LOGGER, stage.effects().secondaryVfxAsset());
                    if (breakId != null) {
                        VfxServerRuntime.start(breakId, VfxAnchor.world(inst.level, tc.x, tc.y, tc.z, 0, 0),
                                null, false, Map.of(), 0.8);
                    }
                    StageDetectorRunner.playCue(inst.level, tc.x, tc.y, tc.z,
                            stage.effects().sounds().endSound(), SoundEvents.CHAIN_BREAK, 0.95f, 1.1f);
                    StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                if (now >= inst.endTick) {
                    WorldVfxCues.stopDynamicTether(inst.level, inst.activeId, tc.x, tc.y, tc.z);
                    return StageRunner.handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                Vec3 aimToCenter = dist > 1.0e-5 ? tc.subtract(eyes).scale(1.0 / dist) : sp.getLookAngle();
                CastOriginSpec originSpec = inst.spec.resolvedCastOrigin();
                Vec3 origin = originSpec.isPlainEyeForward()
                        ? eyes.add(aimToCenter.scale(originSpec.forwardOffset()))
                        : CastOriginResolver.resolveSafeWorldOrigin(inst.level, sp, originSpec, aimToCenter);
                Vec3 surface = EntityVfxFit.frontSurfaceContact(origin, target);
                Vec3 beamDir = CastOriginResolver.convergeDirection(origin, surface, aimToCenter);
                String lp = stage.effects().lengthParam().isBlank() ? "reach" : stage.effects().lengthParam();
                VfxServerRuntime.updateBeamAnchor(inst.vfxInstanceId, origin, beamDir, lp, Math.max(0.25, origin.distanceTo(surface)));
                boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                if (pulse) {
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, sp, now, true, StageRunner.LOGGER);
                    if (StageRunner.trySwitchOnKill(st, inst, sp, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.Orbit orbit -> {
                if (now >= inst.endTick) {
                    if (!stage.effects().endPopDamageExpr().isConstant()
                            || stage.effects().endPopDamage() > 0.0
                            || stage.effects().endPopKnockback() > 0.0) {
                        StageRunner.signal(st, inst, now, inst.spec.vfx().hitSignal(),
                                new Vec3(inst.posX, inst.posY, inst.posZ), new Vec3(inst.dirX, 0, inst.dirZ));
                        StageDetectorRunner.resolveEndOrRecastBurst(st, inst, caster,
                                stage.effects().endPopDamageExpr(), stage.effects().endPopKnockback(),
                                "", SoundEvents.WIND_CHARGE_BURST.value(), StageRunner.LOGGER);
                        if (stage.transitions().onKill().isPresent() && inst.consumeKillAnchor()) {
                            return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().onKill(), true);
                        }
                    }
                    return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                if (!inst.orbitAnchorLost && orbit.anchor() != SkillMotionSpec.Orbit.AnchorMode.FIXED_POINT) {
                    Entity anchor = orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.CASTER
                            ? caster
                            : (inst.orbitAnchorUuid == null ? null : inst.level.getEntity(inst.orbitAnchorUuid));
                    if (anchor == null || !anchor.isAlive() || anchor.isRemoved() || anchor.level() != inst.level) {
                        if (orbit.onAnchorLost() == SkillMotionSpec.Orbit.OnAnchorLost.EXPIRE) {
                            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        inst.orbitAnchorLost = true;
                        if (inst.vfxInstanceId > 0L) {
                            VfxServerRuntime.freezeWorldPosition(inst.vfxInstanceId,
                                    new Vec3(inst.orbitCenterX, inst.orbitCenterY, inst.orbitCenterZ));
                        }
                    } else {
                        inst.orbitCenterX = anchor.getX();
                        inst.orbitCenterY = anchor.getY();
                        inst.orbitCenterZ = anchor.getZ();
                    }
                }
                double elapsedSec = (now - inst.stageStartTick) / ThreeBeatEnvelope.TICKS_PER_SECOND;
                double durSec = orbit.flightDurationSeconds(stage.cadence().totalTicks());
                OrbitMotionMath.computePose(
                        inst.orbitCenterX, inst.orbitCenterY, inst.orbitCenterZ,
                        inst.orbitBaseAngleDeg, orbit.startRadius(), orbit.endRadius(),
                        orbit.angularSpeedDegPerSec() * inst.context.speedMultiplier(), orbit.heightOffset(),
                        elapsedSec, durSec, st.orbitPoseScratch);
                inst.posX = st.orbitPoseScratch[0];
                inst.posY = st.orbitPoseScratch[1];
                inst.posZ = st.orbitPoseScratch[2];
                inst.dirX = st.orbitPoseScratch[3];
                inst.dirY = st.orbitPoseScratch[4];
                inst.dirZ = st.orbitPoseScratch[5];

                boolean active = inst.envelope == null
                        || (inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0)
                        || inst.envelope.isGameplayActive(now - inst.stageStartTick);
                if (active) {
                    boolean pulse = inst.cadence != null
                            ? inst.cadence.tryPulse(now)
                            : stage.detector().shape() == DetectorSpec.Shape.POINT_SPHERE;
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, StageRunner.LOGGER);
                    if (StageRunner.trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
        }
    }

    private static void tickPeriodicDetectorIfArmed(EngineServerState st, StageInstance inst, Entity caster, long now) {
        if (inst.cadence == null) return;
        CadenceSpec.Mode m = inst.stage().cadence().mode();
        if ((m == CadenceSpec.Mode.PERIODIC || m == CadenceSpec.Mode.THREE_BEAT) && inst.cadence.tryPulse(now)) {
            StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, true, StageRunner.LOGGER);
        }
    }

    private static boolean finishMovingTerminal(
            EngineServerState st, StageInstance inst, Entity caster, int listIndex, long now,
            BallisticMotionMath.Outcome outcome, int targetEntityId
    ) {
        SkillStageSpec stage = inst.stage();
        StageTransitions tr = stage.transitions();
        Vec3 pos = new Vec3(inst.posX, inst.posY, inst.posZ);
        Vec3 aim = new Vec3(inst.dirX, inst.dirY, inst.dirZ);

        if (outcome == BallisticMotionMath.Outcome.UNLOADED) {
            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
            VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }

        if (outcome == BallisticMotionMath.Outcome.HOVER_LANDED) {
            if (tr.onGroundHover().isPresent()) {
                return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onGroundHover(), false);
            }
            if (stage.effects().explodeOnExpire()) {
                StageRunner.signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
                StageDetectorRunner.resolveImpact(st, inst.level, inst.casterUuid, caster, inst.spec, stage,
                        inst.chargeRatio, pos, aim, -1, inst, StageRunner.LOGGER);
                if (tr.onKill().isPresent() && inst.consumeKillAnchor()) {
                    return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onKill(), true);
                }
            } else {
                VfxServerRuntime.stop(inst.vfxInstanceId);
            }
            StageRunner.removeSameElement(st.activeStages, listIndex, inst);
            return false;
        }

        LivingEntity hit = outcome == BallisticMotionMath.Outcome.ENTITY_HIT
                && inst.level.getEntity(targetEntityId) instanceof LivingEntity living ? living : null;
        StageTransitions.Routes routes = switch (outcome) {
            case BLOCK_HIT -> tr.blockHitRoutes();
            case ENTITY_HIT -> tr.entityHitRoutes();
            case EXPIRED -> tr.expireRoutes();
            default -> StageTransitions.Routes.NONE;
        };
        StageTransitions.Target next = StageRunner.selectTransition(st, inst, caster, routes, hit, now, outcome.name());

        boolean shouldExplode = outcome == BallisticMotionMath.Outcome.BLOCK_HIT
                || outcome == BallisticMotionMath.Outcome.ENTITY_HIT
                || (outcome == BallisticMotionMath.Outcome.EXPIRED && stage.effects().explodeOnExpire());
        if (shouldExplode && !(stage.motion() instanceof SkillMotionSpec.TerrainFollow)) {
            StageRunner.signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
            if (outcome == BallisticMotionMath.Outcome.BLOCK_HIT) {
                float impactR = (float) Math.clamp(stage.detector().radius() > 0.3 ? stage.detector().radius() : 1.8, 0.9, 5.5);
                WorldVfxCues.sendTerrainImpact(inst.level, pos.x, pos.y, pos.z,
                        impactR, 12, WorldVfxCues.decalStyleForSkill(inst.spec.id(), false),
                        WorldVfxCues.accentColorForSkill(inst.spec.id()), 2.2f, 0.0f, 1.0f, 0.0f);
            }
            StageDetectorRunner.resolveImpact(st, inst.level, inst.casterUuid, caster, inst.spec, stage,
                    inst.chargeRatio, pos, aim, targetEntityId, inst, StageRunner.LOGGER);
        } else if (stage.motion() instanceof SkillMotionSpec.TerrainFollow) {
            StageRunner.signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
            WorldVfxCues.sendTerrainImpact(inst.level, pos.x, pos.y, pos.z,
                    2.2f, 14, dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER,
                    WorldVfxCues.accentColorForSkill(inst.spec.id()), 2.4f, 0.0f, 1.0f, 0.0f);
            StageDetectorRunner.playCue(inst.level, pos.x, pos.y, pos.z,
                    stage.effects().sounds().endSound(), SoundEvents.WIND_CHARGE_BURST.value(), 0.85f, 1.3f);
        }

        if (tr.onKill().isPresent() && inst.consumeKillAnchor()) {
            return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onKill(), true);
        }
        if (next.isPresent()) {
            if (hit != null) inst.stepTriggerTargetUuid = hit.getUUID(); // Not an adjacent splash victim.
            return StageRunner.handleTransitionOrStop(st, inst, caster, listIndex, now, next, true);
        }
        if (!shouldExplode && !(stage.motion() instanceof SkillMotionSpec.TerrainFollow)) {
            VfxServerRuntime.stop(inst.vfxInstanceId);
        }
        StageRunner.removeSameElement(st.activeStages, listIndex, inst);
        return false;
    }

    private static void applyHomingIfEnabled(
            EngineServerState st, StageInstance inst, Entity caster, HomingSpec homing, long now
    ) {
        if (homing == null || !homing.active()) return;
        double r = homing.seekRadius();
        AABB box = new AABB(inst.posX - r, inst.posY - r, inst.posZ - r,
                inst.posX + r, inst.posY + r, inst.posZ + r);
        List<Entity> nearby = inst.level.getEntities(caster, box,
                e -> SkillAimQueries.canTarget(caster, inst.casterUuid, e, inst.spec.targetFilter()));
        if (nearby.isEmpty()) return;

        UUID locked = homing.preferLockedTarget() ? StageDetectorRunner.lockedUuid(st, inst.casterUuid) : null;
        var scratch = st.acquireDetectorScratch();
        try {
            StageDetectorRunner.collectCandidates(st, inst.level, inst.casterUuid, caster,
                    inst.spec, homing.selector(), nearby, now, locked, scratch.candidates);
            double minCos = homing.maxConeDeg() >= 179.9 ? -1.0 : Math.cos(Math.toRadians(homing.maxConeDeg()));
            TargetSelector.LosProbe los = (x0, y0, z0, x1, y1, z1) ->
                    SkillAimQueries.hasLineOfSight(inst.level, new Vec3(x0, y0, z0), new Vec3(x1, y1, z1));

            int idx = TargetSelector.pickBestIndex(inst.posX, inst.posY, inst.posZ,
                    inst.dirX, inst.dirY, inst.dirZ, minCos, r, homing.selector(),
                    scratch.candidates, los);
            if (idx < 0) return;

            var chosen = scratch.candidates.get(idx);
            if (st.tracing(inst)) st.trace.event(now, "homing " + homing.selector().priority() + " entity=" + chosen.id());
            BallisticMotionMath.steerDirection(inst.dirX, inst.dirY, inst.dirZ,
                    chosen.centerX() - inst.posX, chosen.centerY() - inst.posY, chosen.centerZ() - inst.posZ,
                    homing.turnRateDegPerTick(), st.vecScratch);
            inst.dirX = st.vecScratch[0];
            inst.dirY = st.vecScratch[1];
            inst.dirZ = st.vecScratch[2];
        } finally {
            st.releaseDetectorScratch();
        }
    }

    static ProjectileKinematics.HitProbe stageProbe(
            EngineServerState st, StageInstance inst, SkillMotionSpec.Straight straight
    ) {
        return new ProjectileKinematics.HitProbe() {
            @Override
            public boolean isLoaded(double x, double y, double z) {
                return inst.level.isLoaded(st.terrainPosScratch.set((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)));
            }

            @Override
            public void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                                     double radius, ProjectileKinematics.ProbeHit out) {
                SkillAimQueries.sweepProjectile(inst.level, inst.level.getEntity(inst.casterUuid),
                        inst.casterUuid, inst.context::shouldExclude,
                        new Vec3(x0, y0, z0), new Vec3(x1, y1, z1), radius, out, false,
                        straight.maxBounces() > 0, inst.spec.targetFilter());
            }

            @Override
            public void onPierce(int entityId, double x, double y, double z) {
                CombatResolver.handleStageProjectileContact(
                        st, inst.level, inst.casterUuid, inst.spec, inst.stage(), inst.chargeRatio,
                        inst.straightKinematics, entityId, x, z, false, inst);
            }

            @Override
            public void onBounce(ProjectileKinematics flight) {
                Vec3 direction = new Vec3(flight.dirX(), flight.dirY(), flight.dirZ());
                Vec3 origin = new Vec3(flight.x(), flight.y(), flight.z()).subtract(direction.scale(flight.travelled()));
                double fraction = Math.clamp(flight.travelled() / straight.speedPerTick() - (flight.steps() - 1), 0, 1);
                VfxServerRuntime.redirectFlight(inst.vfxInstanceId, inst.level.getGameTime() - 1, fraction, origin, direction);
            }

            @Override
            public void onReentry(int entityId, double x, double y, double z) {
                CombatResolver.handleStageProjectileContact(
                        st, inst.level, inst.casterUuid, inst.spec, inst.stage(), inst.chargeRatio,
                        inst.straightKinematics, entityId, x, z, true, inst);
            }
        };
    }
}
