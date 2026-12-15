package dev.runrender.runtime.server;

import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.TelegraphMath;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.VfxPayloads;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Map;

/**
 * Initializes newly launched or transitioned {@link StageInstance} motion kinematics, VFX anchors,
 * cadence timers, and recast windows.
 */
final class StageInitializer {
    private StageInitializer() {}

    /**
     * Initializes the current {@code inst.stage()}. Adds {@code inst} to {@code st.activeStages} on
     * {@code initialCast == true} unless the stage resolved instantaneously on cast (e.g., 0-delay sweep
     * or instant muzzle hit). On transitions ({@code initialCast == false}), {@code inst} stays at its
     * existing slot unless immediate resolution finishes it (removed if immediate).
     */
    static boolean initStage(
            EngineServerState st, StageInstance inst, ServerPlayer player, boolean initialCast,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget, long now
    ) {
        return initStage(st, inst, player, initialCast, initialCast, eyes, aim, sweepAim, lockedTarget, now);
    }

    static boolean initStage(
            EngineServerState st, StageInstance inst, ServerPlayer player, boolean initialCast, boolean projectFromOrigin,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget, long now
    ) {
        SkillSpec spec = inst.spec;
        SkillStageSpec stage = inst.stage();
        ServerLevel level = inst.level;
        SkillMotionSpec motion = stage.motion();
        CastOriginSpec originSpec = spec.resolvedCastOrigin();
        Identifier assetId = EngineHudSync.resolveAssetId(st, StageRunner.LOGGER, spec.vfx().asset());

        if (initialCast && lockedTarget != null) inst.castLockedTargetUuid = lockedTarget.getUUID();
        inst.stageStartTick = now;
        inst.resolvedDetectorRadius = EngineExprSupport.evalDetectorRadius(
                st, spec, stage, player != null ? player : CombatResolver.resolveCasterEntity(level, inst.casterUuid, inst.casterRef),
                inst.comboStepIndex, inst.context, now);
        inst.travelled = 0.0;
        inst.wallFrame = null;
        inst.straightKinematics = null;
        inst.resetStepOutcome();

        switch (motion) {
            case SkillMotionSpec.Straight straight -> {
                Vec3 desiredOrigin = new Vec3(inst.posX, inst.posY, inst.posZ);
                Vec3 launchAim = new Vec3(inst.dirX, inst.dirY, inst.dirZ);
                if (initialCast) {
                    if (originSpec.isPlainEyeForward() || player == null) {
                        desiredOrigin = eyes.add(aim.scale(straight.launchForwardOffset()));
                        launchAim = aim;
                    } else {
                        desiredOrigin = CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aim);
                        Vec3 aimPoint = CastOriginResolver.resolveAimTargetPoint(level, player, eyes, aim,
                                straight.maxRange() + Math.max(0.0, originSpec.forwardOffset()),
                                spec.targetFilter(), lockedTarget);
                        launchAim = CastOriginResolver.convergeDirection(desiredOrigin, aimPoint, aim);
                    }
                    double life = Math.max(0.5, straight.flightDurationSeconds(0) + spec.vfx().tailSeconds() + 2.0);
                    if (inst.vfxInstanceId > 0L && player != null
                            && !VfxServerRuntime.prepareChargeRelease(player, inst.vfxInstanceId, assetId, life)) {
                        inst.vfxInstanceId = -1L;
                    }
                    if (inst.vfxInstanceId < 0L && assetId != null) {
                        inst.vfxInstanceId = (straight.homing().active() || player == null)
                                ? VfxServerRuntime.startMoving(assetId,
                                VfxAnchor.world(level, desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                                        CombatResolver.yawDegFromAim(launchAim), CombatResolver.pitchDegFromAim(launchAim)),
                                Map.of(), life)
                                : VfxServerRuntime.start(assetId, CastOriginResolver.toVfxAnchor(player, originSpec),
                                null, false, Map.of(), life);
                    }
                    if (!spec.vfx().chargeParam().isBlank() && inst.vfxInstanceId > 0L) {
                        VfxServerRuntime.setParam(inst.vfxInstanceId, spec.vfx().chargeParam(),
                                spec.vfx().scaleForCharge(inst.chargeRatio));
                    }
                }
                inst.posX = desiredOrigin.x; inst.posY = desiredOrigin.y; inst.posZ = desiredOrigin.z;
                inst.dirX = launchAim.x; inst.dirY = launchAim.y; inst.dirZ = launchAim.z;
                inst.straightKinematics = ProjectileKinematics.launch(
                        desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                        launchAim.x, launchAim.y, launchAim.z, straight);

                if (initialCast) {
                    var hit = inst.probeHit;
                    inst.straightKinematics.sweep(StageMotionStepper.stageProbe(st, inst, straight), hit,
                            eyes.x, eyes.y, eyes.z, desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                            straight.hitRadius() * TelegraphMath.MUZZLE_CHECK_RADIUS_SCALE);
                    if (inst.straightKinematics.tryBounce(hit)) {
                        inst.posX = hit.x; inst.posY = hit.y; inst.posZ = hit.z;
                        inst.dirX = inst.straightKinematics.dirX();
                        inst.dirY = inst.straightKinematics.dirY();
                        inst.dirZ = inst.straightKinematics.dirZ();
                    } else if (hit.hit) {
                        Vec3 hitPos = new Vec3(hit.x, hit.y, hit.z);
                        double backoff = Math.max(0.15, eyes.distanceTo(hitPos) * 0.85);
                        Vec3 muzzle = eyes.add(launchAim.scale(backoff));
                        StageRunner.signal(st, inst, now, spec.vfx().releaseSignal(), muzzle, launchAim);
                        StageRunner.signal(st, inst, now, spec.vfx().hitSignal(), hitPos, launchAim);
                        StageDetectorRunner.resolveImpact(st, level, inst.casterUuid, player, spec, stage,
                                inst.chargeRatio, hitPos, launchAim, hit.isBlock ? -1 : hit.entityId, inst, StageRunner.LOGGER);
                        inst.posX = hit.x; inst.posY = hit.y; inst.posZ = hit.z;
                        var routes = hit.isBlock ? stage.transitions().blockHitRoutes() : stage.transitions().entityHitRoutes();
                        LivingEntity struck = !hit.isBlock && level.getEntity(hit.entityId) instanceof LivingEntity e ? e : null;
                        var next = StageRunner.selectTransition(st, inst, player, routes, struck, now,
                                hit.isBlock ? "on_block_hit" : "on_entity_hit");
                        StageRunner.finishLaunchContact(st, inst, player, next, struck, now);
                        return true;
                    }
                    StageRunner.signal(st, inst, now, spec.vfx().releaseSignal(), desiredOrigin, launchAim);
                    StageDetectorRunner.playCue(level, desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                            stage.effects().sounds().castSound(), SoundEvents.WIND_CHARGE_THROW, 0.9f, 1.15f);
                }
            }
            case SkillMotionSpec.GravityBallistic grav -> {
                Vec3 origin = initialCast
                        ? ((originSpec.isPlainEyeForward() || player == null) ? eyes.add(aim.scale(grav.launchForwardOffset()))
                        : CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aim))
                        : new Vec3(inst.posX, inst.posY, inst.posZ);
                Vec3 dir = initialCast ? aim : new Vec3(inst.dirX, inst.dirY, inst.dirZ);
                inst.posX = origin.x; inst.posY = origin.y; inst.posZ = origin.z;
                inst.dirX = dir.x; inst.dirY = dir.y; inst.dirZ = dir.z;
                inst.velX = dir.x * grav.speedPerTick();
                inst.velY = dir.y * grav.speedPerTick();
                inst.velZ = dir.z * grav.speedPerTick();
                if (initialCast && inst.vfxInstanceId < 0L && assetId != null) {
                    double life = grav.flightDurationSeconds(stage.cadence().totalTicks()) + spec.vfx().tailSeconds() + 2.0;
                    inst.vfxInstanceId = VfxServerRuntime.startMoving(assetId,
                            VfxAnchor.world(level, origin.x, origin.y, origin.z,
                                    CombatResolver.yawDegFromAim(dir), CombatResolver.pitchDegFromAim(dir)),
                            Map.of(), life);
                }
                if (initialCast) {
                    StageDetectorRunner.playCue(level, origin.x, origin.y, origin.z,
                            stage.effects().sounds().castSound(), SoundEvents.WIND_CHARGE_THROW, 0.9f, 1.0f);
                }
            }
            case SkillMotionSpec.ArcBezier arc -> {
                Vec3 origin = initialCast
                        ? ((originSpec.isPlainEyeForward() || player == null) ? eyes.add(aim.scale(arc.launchForwardOffset()))
                        : CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aim))
                        : new Vec3(inst.posX, inst.posY, inst.posZ);
                Vec3 aimTarget = initialCast
                        ? SkillAimQueries.pullCenter(level, eyes, aim, arc.maxRange(), arc.ground().snapDownRange(), lockedTarget)
                        : origin.add(inst.dirX * arc.maxRange(), 0.0, inst.dirZ * arc.maxRange());
                inst.posX = origin.x; inst.posY = origin.y; inst.posZ = origin.z;
                inst.arcOriginX = origin.x; inst.arcOriginY = origin.y; inst.arcOriginZ = origin.z;
                inst.arcTargetX = aimTarget.x; inst.arcTargetY = aimTarget.y + arc.ground().hoverHeight(); inst.arcTargetZ = aimTarget.z;
                inst.arcLength = BallisticMotionMath.approximateArcLength(
                        inst.arcOriginX, inst.arcOriginY, inst.arcOriginZ,
                        inst.arcTargetX, inst.arcTargetY, inst.arcTargetZ, arc.arcHeight());
                inst.arcProgress = 0.0;
                if (initialCast && inst.vfxInstanceId < 0L && assetId != null) {
                    double life = arc.flightDurationSeconds(stage.cadence().totalTicks()) + spec.vfx().tailSeconds() + 2.0;
                    inst.vfxInstanceId = VfxServerRuntime.startMoving(assetId,
                            VfxAnchor.world(level, origin.x, origin.y, origin.z, CombatResolver.yawDegFromAim(aim), 0.0f),
                            Map.of(), life);
                }
                if (initialCast) {
                    StageDetectorRunner.playCue(level, origin.x, origin.y, origin.z,
                            stage.effects().sounds().castSound(), SoundEvents.WIND_CHARGE_THROW, 0.9f, 1.05f);
                }
            }
            case SkillMotionSpec.TerrainFollow tf -> {
                Vec3 hAim = SkillAimQueries.horizontalAim(initialCast ? aim : new Vec3(inst.dirX, 0, inst.dirZ),
                        player != null ? Math.toRadians(player.getYRot()) : 0.0);
                float yaw = CombatResolver.yawDegFromAim(hAim);
                double curX = initialCast && player != null ? player.getX() : inst.posX;
                double curZ = initialCast && player != null ? player.getZ() : inst.posZ;
                double curY = initialCast && player != null
                        ? SkillAimQueries.terrainFollowLaunchY(level, curX, player.getY(), curZ, tf.ground(), st.terrainPosScratch)
                        : inst.posY;
                Map<String, Double> params = Map.of("diameter", tf.hitRadius() * 2.0);
                double life = stage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND + spec.vfx().tailSeconds();

                if (initialCast && tf.launchForwardOffset() > 0.0) {
                    double walked = 0.0;
                    while (walked < tf.launchForwardOffset() - 1.0e-9) {
                        double chunk = Math.min(SkillAimQueries.TERRAIN_STEP_SIZE, tf.launchForwardOffset() - walked);
                        if (!SkillAimQueries.advanceTerrainFollowStep(level, curX, curY, curZ, hAim, chunk,
                                tf.hitRadius(), tf.ground(), st.terrainSweepScratch)) {
                            Vec3 hitPos = new Vec3(st.terrainSweepScratch.x, st.terrainSweepScratch.y, st.terrainSweepScratch.z);
                            if (assetId != null) {
                                inst.vfxInstanceId = VfxServerRuntime.start(assetId,
                                        VfxAnchor.world(level, curX, curY, curZ, yaw, 0.0f),
                                        null, false, params, Math.max(0.8, life));
                            }
                            inst.posX = hitPos.x; inst.posY = hitPos.y; inst.posZ = hitPos.z;
                            StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, player, now, true, StageRunner.LOGGER);
                            if (inst.vfxInstanceId > 0L) StageRunner.signal(st, inst, now, spec.vfx().hitSignal(), hitPos, hAim);
                            var next = StageRunner.selectTransition(st, inst, player, stage.transitions().blockHitRoutes(), null, now, "on_block_hit");
                            StageRunner.finishLaunchContact(st, inst, player, next, null, now);
                            return true;
                        }
                        curX = st.terrainSweepScratch.x;
                        curY = st.terrainSweepScratch.y;
                        curZ = st.terrainSweepScratch.z;
                        walked += chunk;
                    }
                }
                inst.posX = curX; inst.posY = curY; inst.posZ = curZ;
                inst.dirX = hAim.x; inst.dirY = 0.0; inst.dirZ = hAim.z;
                if (initialCast && inst.vfxInstanceId < 0L && assetId != null) {
                    inst.vfxInstanceId = VfxServerRuntime.startMoving(assetId,
                            VfxAnchor.world(level, curX, curY, curZ, yaw, 0.0f), params, Math.max(0.8, life));
                }
                if (initialCast) {
                    StageDetectorRunner.playCue(level, curX, curY, curZ,
                            stage.effects().sounds().castSound(), SoundEvents.BREEZE_SHOOT, 0.9f, 1.35f);
                    WorldVfxCues.sendTerrainImpact(level, curX, curY, curZ,
                            (float) Math.max(1.2, tf.hitRadius() * 1.4), 8,
                            dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER,
                            WorldVfxCues.accentColorForSkill(spec.id()), 1.8f, 0.0f, 1.0f, 0.0f);
                }
            }
            case SkillMotionSpec.Stationary s -> {
                if (projectFromOrigin) {
                    Vec3 center = s.ground().anchorToSurface()
                            ? SkillAimQueries.pullCenter(level, eyes, aim, s.castRange(), s.ground().snapDownRange(), lockedTarget)
                            : eyes.add(aim.scale(s.castRange()));
                    inst.posX = center.x;
                    inst.posY = center.y + s.ground().hoverHeight();
                    inst.posZ = center.z;
                }
                initTimedField(st, inst, player, initialCast, assetId, now);
                if (s.ground().anchorToSurface()) {
                    float fieldRadius = (float) Math.clamp(stage.detector().radius() > 0.25 ? stage.detector().radius() : 2.6, 1.0, 7.5);
                    float decalDur = (float) Math.clamp(stage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND + 0.8, 1.2, 16.0);
                    boolean isZone = stage.cadence().totalTicks() >= 30;
                    byte decalStyle = WorldVfxCues.decalStyleForSkill(spec.id(), isZone);
                    int debris = decalStyle == dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER ? 14 : 0;
                    WorldVfxCues.sendTerrainImpact(level, inst.posX, inst.posY, inst.posZ,
                            fieldRadius, debris, decalStyle,
                            WorldVfxCues.accentColorForSkill(spec.id()), decalDur, 0.0f, 1.0f, 0.0f);
                }
            }
            case SkillMotionSpec.WallFrame wf -> {
                Vec3 forward = sweepAim != null ? sweepAim
                        : (player != null
                                ? SkillAimQueries.horizontalAim(player.getLookAngle(), Math.toRadians(player.getYRot()))
                                : SkillAimQueries.horizontalAim(aim, 0.0));
                Vec3 anchorPos = player != null ? player.position() : new Vec3(inst.posX, inst.posY, inst.posZ);
                Vec3 basePoint = SkillAimQueries.pullCenter(level, anchorPos.add(0, 1.0, 0),
                        forward, wf.castDistance(), wf.ground().snapDownRange(), null);
                inst.wallFrame = NormalWallFrame.fromAim(anchorPos.x, basePoint.y + wf.ground().hoverHeight(), anchorPos.z,
                        forward.x, forward.z, wf.castDistance(), wf.wallWidth(), wf.wallHeight());
                inst.posX = inst.wallFrame.centerX();
                inst.posY = inst.wallFrame.baseY();
                inst.posZ = inst.wallFrame.centerZ();
                initTimedField(st, inst, player, initialCast, assetId, now);
                WorldVfxCues.sendTerrainImpact(level, inst.posX, inst.posY, inst.posZ,
                        (float) Math.clamp(wf.wallWidth() * 0.5, 1.2, 5.0), 10,
                        dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER,
                        WorldVfxCues.accentColorForSkill(spec.id()), 2.4f, 0.0f, 1.0f, 0.0f);
            }
            case SkillMotionSpec.CasterAttached ca -> {
                if (player == null) return false;
                if (stage.detector().shape() == DetectorSpec.Shape.CONE_SWEEP) {
                    Vec3 dir = sweepAim != null ? sweepAim : SkillAimQueries.horizontalAim(aim, Math.toRadians(player.getYRot()));
                    inst.dirX = dir.x; inst.dirY = dir.y; inst.dirZ = dir.z;
                    double vfxDuration = Math.max(0.8,
                            (stage.cadence().delayTicks() + 12) / ThreeBeatEnvelope.TICKS_PER_SECOND + spec.vfx().tailSeconds());
                    if (initialCast && assetId != null) {
                        inst.vfxInstanceId = VfxServerRuntime.start(assetId,
                                VfxAnchor.entityFacing(player, CombatResolver.yawDegFromAim(dir)),
                                null, false, Map.of(), vfxDuration);
                    }
                    StageDetectorRunner.playCue(level, player.getX(), player.getEyeY(), player.getZ(),
                            stage.effects().sounds().castSound(), SoundEvents.PLAYER_ATTACK_SWEEP, 1.0f, 0.95f);
                    if (stage.cadence().delayTicks() <= 0) {
                        StageDetectorRunner.stepConeSweep(st, level, player, inst.casterUuid, spec, stage,
                                inst.chargeRatio, dir, now, inst);
                        if (StageRunner.trySwitchOnKill(st, inst, player, now)) return true;
                        if (!initialCast) st.activeStages.remove(inst);
                        return true;
                    }
                    inst.endTick = now + stage.cadence().delayTicks();
                } else {
                    Vec3 muzzle;
                    Vec3 beamDir;
                    double initialLen;
                    if (originSpec.isPlainEyeForward()) {
                        muzzle = eyes.add(aim.scale(ca.launchForwardOffset()));
                        beamDir = aim;
                        initialLen = SkillAimQueries.beamLength(eyes,
                                SkillAimQueries.traceBeam(level, eyes, aim, ca.launchForwardOffset(), ca.range()),
                                ca.launchForwardOffset(), ca.range());
                    } else {
                        muzzle = CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aim);
                        Vec3 aimPoint = CastOriginResolver.resolveAimTargetPoint(level, player, eyes, aim,
                                ca.range() + Math.max(0.0, originSpec.forwardOffset()), spec.targetFilter(), lockedTarget);
                        beamDir = CastOriginResolver.convergeDirection(muzzle, aimPoint, aim);
                        var hit = SkillAimQueries.clipBlocks(level, muzzle, muzzle.add(beamDir.scale(ca.range())));
                        initialLen = hit.getType() == HitResult.Type.MISS ? ca.range() : muzzle.distanceTo(hit.getLocation());
                    }
                    inst.posX = muzzle.x; inst.posY = muzzle.y; inst.posZ = muzzle.z;
                    inst.dirX = beamDir.x; inst.dirY = beamDir.y; inst.dirZ = beamDir.z;
                    inst.travelled = initialLen;

                    String lp = stage.effects().lengthParam().isBlank() ? "beamLength" : stage.effects().lengthParam();
                    double life = stage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND + spec.vfx().tailSeconds();
                    if (initialCast && assetId != null) {
                        inst.vfxInstanceId = VfxServerRuntime.startBeam(assetId,
                                CastOriginResolver.toVfxAnchor(player, originSpec), life,
                                muzzle, (lockedTarget != null || !originSpec.isPlainEyeForward()) ? beamDir : null,
                                lp, initialLen);
                    }
                    StageDetectorRunner.playCue(level, player.getX(), player.getEyeY(), player.getZ(),
                            stage.effects().sounds().castSound(), SoundEvents.BEACON_ACTIVATE, 0.95f, 1.35f);
                }
            }
            case SkillMotionSpec.LinkedTether lt -> {
                if (player == null) return false;
                LivingEntity target = lockedTarget;
                if (target == null) {
                    var hit = inst.probeHit;
                    SkillAimQueries.sweepProjectile(level, player, eyes, eyes.add(aim.scale(lt.castRange())),
                            lt.hitRadius(), hit, false, false, spec.targetFilter());
                    if (hit.hit && !hit.isBlock && level.getEntity(hit.entityId) instanceof LivingEntity found
                            && SkillAimQueries.canTarget(player, inst.casterUuid, found, spec.targetFilter())) {
                        target = found;
                    }
                }
                if (target == null || !target.isAlive() || target.isRemoved()) return false;
                inst.tetheredTargetUuid = target.getUUID();
                Vec3 tc = target.getBoundingBox().getCenter();
                double dist = eyes.distanceTo(tc);
                Vec3 aimToCenter = dist > 1.0e-5 ? tc.subtract(eyes).scale(1.0 / dist) : aim;
                Vec3 origin = originSpec.isPlainEyeForward()
                        ? eyes.add(aimToCenter.scale(originSpec.forwardOffset()))
                        : CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aimToCenter);
                Vec3 surface = EntityVfxFit.frontSurfaceContact(origin, target);
                Vec3 beamDir = CastOriginResolver.convergeDirection(origin, surface, aimToCenter);
                double reach = Math.max(0.25, origin.distanceTo(surface));
                String lp = stage.effects().lengthParam().isBlank() ? "reach" : stage.effects().lengthParam();
                double life = stage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND + spec.vfx().tailSeconds();
                if (initialCast && assetId != null) {
                    inst.vfxInstanceId = VfxServerRuntime.startBeam(assetId,
                            CastOriginResolver.toVfxAnchor(player, originSpec), life, origin, beamDir, lp, reach,
                            Map.of("collarRadius", EntityVfxFit.tetherCollarRadius(target)));
                }
                int tetherCol = WorldVfxCues.accentColorForSkill(spec.id());
                WorldVfxCues.sendDynamicTether(level, inst.activeId, player.getId(), target.getId(),
                        origin, tc, tetherCol, 0xFFE8FBFF, 0.085f, 0.55f, (float) Math.max(0.6, life),
                        dev.runrender.runtime.network.EnginePayloads.TETHER_CHAIN_ENERGY);
                StageDetectorRunner.playCue(level, tc.x, tc.y, tc.z,
                        stage.effects().sounds().castSound(), SoundEvents.CHAIN_PLACE, 0.95f, 1.25f);
            }
            case SkillMotionSpec.Orbit orbit -> {
                LivingEntity anchorTarget = null;
                if (orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.CASTER && player != null) {
                    anchorTarget = player;
                } else if (orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.LOCKED_TARGET) {
                    anchorTarget = lockedTarget;
                }

                if (anchorTarget != null && anchorTarget.level() == level && anchorTarget.isAlive() && !anchorTarget.isRemoved()) {
                    inst.orbitAnchorUuid = anchorTarget.getUUID();
                    inst.orbitCenterX = anchorTarget.getX();
                    inst.orbitCenterY = anchorTarget.getY();
                    inst.orbitCenterZ = anchorTarget.getZ();
                    inst.orbitAnchorLost = false;
                } else if (orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.LOCKED_TARGET
                        && orbit.onAnchorLost() == SkillMotionSpec.Orbit.OnAnchorLost.EXPIRE) {
                    return false;
                } else {
                    anchorTarget = null;
                    inst.orbitAnchorUuid = null;
                    Vec3 fixedCenter = projectFromOrigin
                            ? new Vec3(eyes.x, player != null ? player.getY() : eyes.y, eyes.z)
                            : new Vec3(inst.posX, inst.posY, inst.posZ);
                    inst.orbitCenterX = fixedCenter.x;
                    inst.orbitCenterY = fixedCenter.y;
                    inst.orbitCenterZ = fixedCenter.z;
                    inst.orbitAnchorLost = true;
                }

                inst.orbitBaseAngleDeg = OrbitMotionMath.baseYawDegFromDir(aim.x, aim.z)
                        + orbit.initialAngleDeg() + inst.phaseAngleDeg;
                double durSec = orbit.flightDurationSeconds(stage.cadence().totalTicks());
                OrbitMotionMath.computePose(
                        inst.orbitCenterX, inst.orbitCenterY, inst.orbitCenterZ,
                        inst.orbitBaseAngleDeg, orbit.startRadius(), orbit.endRadius(),
                        orbit.angularSpeedDegPerSec() * inst.context.speedMultiplier(), orbit.heightOffset(),
                        0.0, durSec, st.orbitPoseScratch);
                inst.posX = st.orbitPoseScratch[0];
                inst.posY = st.orbitPoseScratch[1];
                inst.posZ = st.orbitPoseScratch[2];
                inst.dirX = st.orbitPoseScratch[3];
                inst.dirY = st.orbitPoseScratch[4];
                inst.dirZ = st.orbitPoseScratch[5];
                inst.capturePrevPos();

                if (initialCast && inst.vfxInstanceId < 0L && assetId != null) {
                    double life = durSec + spec.vfx().tailSeconds();
                    VfxAnchor vfxAnchor = (anchorTarget != null && orbit.anchor() != SkillMotionSpec.Orbit.AnchorMode.FIXED_POINT)
                            ? VfxAnchor.entity(anchorTarget)
                            : VfxAnchor.world(level, inst.orbitCenterX, inst.orbitCenterY, inst.orbitCenterZ, 0.0f, 0.0f);
                    double hitR = orbit.hitRadius() * inst.context.radiusMultiplier();
                    VfxPayloads.OrbitMotion orbitMsg = orbitMotion(inst, orbit);
                    inst.vfxInstanceId = VfxServerRuntime.startOrbit(assetId, vfxAnchor, orbitMsg,
                            Map.of("radius", hitR, "diameter", hitR * 2.0), life);
                }
                if (initialCast) {
                    StageDetectorRunner.playCue(level, inst.posX, inst.posY, inst.posZ,
                            stage.effects().sounds().castSound(), SoundEvents.BEACON_ACTIVATE, 0.85f, 1.35f);
                }
            }
        }

        configureCadenceAndRecast(st, inst, player, stage, now);
        if (initialCast) {
            st.activeStages.add(inst);
        }
        if (motion instanceof SkillMotionSpec.CasterAttached && stage.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE) {
            if (inst.cadence != null && inst.cadence.tryPulse(now)) {
                StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, player, now, true, StageRunner.LOGGER);
                if (StageRunner.trySwitchOnKill(st, inst, player, now)) return true;
            }
        }
        return true;
    }

    static VfxPayloads.OrbitMotion orbitMotion(StageInstance inst, SkillMotionSpec.Orbit orbit) {
        return new VfxPayloads.OrbitMotion(orbit.startRadius(), orbit.endRadius(),
                orbit.angularSpeedDegPerSec() * inst.context.speedMultiplier(), inst.orbitBaseAngleDeg,
                orbit.heightOffset(), orbit.flightDurationSeconds(inst.stage().cadence().totalTicks()));
    }

    private static void initTimedField(
            EngineServerState st, StageInstance inst, ServerPlayer player, boolean initialCast, Identifier assetId, long now
    ) {
        SkillSpec spec = inst.spec;
        SkillStageSpec stage = inst.stage();
        CadenceSpec cad = stage.cadence();
        double life = Math.max(1, cad.totalTicks()) / ThreeBeatEnvelope.TICKS_PER_SECOND + spec.vfx().tailSeconds();
        if (initialCast && inst.vfxInstanceId < 0L && assetId != null) {
            Map<String, Double> params;
            float yaw = player != null ? player.getYRot() : 0.0f;
            if (inst.wallFrame != null) {
                yaw = CombatResolver.yawDegFromAim(new Vec3(inst.wallFrame.normalX(), 0, inst.wallFrame.normalZ()));
                params = Map.of("width", inst.wallFrame.wallWidth(), "height", inst.wallFrame.wallHeight());
            } else {
                double r = inst.resolvedDetectorRadius;
                params = r > 0.0 ? Map.of("radius", r, "diameter", r * 2.0) : Map.of();
            }
            inst.vfxInstanceId = VfxServerRuntime.start(assetId,
                    VfxAnchor.world(inst.level, inst.posX, inst.posY, inst.posZ, yaw, 0.0f),
                    null, false, params, life);
        }
        if (initialCast) {
            var fallback = inst.wallFrame != null ? SoundEvents.SHIELD_BLOCK.value() : SoundEvents.BEACON_ACTIVATE;
            StageDetectorRunner.playCue(inst.level, inst.posX, inst.posY, inst.posZ,
                    stage.effects().sounds().castSound(), fallback, 0.95f, 1.0f);
        }
    }

    private static void configureCadenceAndRecast(
            EngineServerState st, StageInstance inst, ServerPlayer player, SkillStageSpec stage, long now
    ) {
        CadenceSpec cad = stage.cadence();
        boolean continuousSustain = inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0;
        int duration = continuousSustain
                ? (inst.spec.sustain().maxDurationTicks() > 0 ? inst.spec.sustain().maxDurationTicks() : 20 * 60 * 60)
                : Math.max(1, cad.totalTicks());
        if (cad.mode() == CadenceSpec.Mode.THREE_BEAT) {
            inst.envelope = ThreeBeatEnvelope.fromCadence(cad);
            int initDelay = cad.initialPulseDelayTicks() > 0 ? cad.initialPulseDelayTicks() : Math.max(0, cad.riseTicks() / 2);
            inst.cadence = new SkillArchetypeMath.PulseCadence(now + initDelay, duration, cad.intervalTicks());
            inst.endTick = now + duration;
        } else if (cad.mode() == CadenceSpec.Mode.PERIODIC) {
            inst.envelope = null;
            int initDelay = cad.initialPulseDelayTicks();
            inst.cadence = new SkillArchetypeMath.PulseCadence(now + initDelay, duration, cad.intervalTicks());
            inst.endTick = now + duration;
        } else {
            inst.envelope = null;
            inst.cadence = null;
            if (continuousSustain) {
                inst.endTick = now + duration;
            } else if (cad.mode() == CadenceSpec.Mode.DELAYED_CONTACT) {
                inst.endTick = now + cad.delayTicks();
            } else if (stage.motion() instanceof SkillMotionSpec.CasterAttached
                    && stage.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE) {
                inst.endTick = now;
            } else if (stage.motion() instanceof SkillMotionSpec.Orbit) {
                inst.endTick = now + 40L;
            } else {
                inst.endTick = Long.MAX_VALUE;
            }
        }

        // An old field may transition after its caster has changed dimension.
        if (player != null && player.level() == inst.level && !inst.context.cloneDescendant()
                && inst.spec.recast().enabled()) {
            RecastSpec r = inst.spec.recast();
            boolean eligibleStage = stage.transitions().onRecast().isPresent()
                    || !stage.effects().recastDamageExpr().isConstant()
                    || stage.effects().recastDamage() > 0.0 || stage.effects().recastForceStrength() > 0.0
                    || !r.recastVfxAsset().isBlank() || !stage.effects().recastVfxAsset().isBlank()
                    || DisplacementService.hasCasterRecastImpulse(inst.spec);
            if (eligibleStage) {
                st.recasts.arm(player.getUUID(), inst.spec.id(), inst.activeId,
                        now + r.minDelayTicks(), now + r.resolveWindowTicks(cad.defaultRecastWindowTicks()), r);
            }
        }
    }
}
