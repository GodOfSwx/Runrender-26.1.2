package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.CadenceSpec;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.GroundAlignmentSpec;
import dev.runrender.engine.model.HomingSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StageEffectSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.OrbitMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.SpawnPatternCalculator;
import dev.runrender.engine.rules.TargetSelector;
import dev.runrender.engine.rules.TelegraphMath;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.VfxPayloads;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Unified launcher and per-tick stepper for all composable {@link SkillStageSpec} pipelines.
 */
final class StageRunner {
    private static final Logger LOGGER = LogUtils.getLogger();

    private StageRunner() {}

    static void runIsolated(String phase, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException ex) {
            LOGGER.error("Skill engine tick phase '{}' threw an uncaught exception", phase, ex);
        }
    }

    static <T> boolean removeSameElement(List<T> list, int index, T expected) {
        if (index < list.size() && list.get(index) == expected) {
            list.remove(index);
            return true;
        }
        return list.remove(expected);
    }

    static String capacityRejection(EngineServerState st, UUID casterUuid, SkillSpec spec) {
        SkillStageSpec entry = spec.entryStage();
        int needed = entry.spawnPattern().effectiveCount();
        return hasStageCapacity(st, casterUuid, spec, entry, needed) ? null : "skill.runrender.feedback.limit";
    }

    static boolean hasStageCapacityForStage(
            EngineServerState st, UUID casterUuid, SkillSpec spec, SkillStageSpec targetStage, int needed
    ) {
        return hasStageCapacity(st, casterUuid, spec, targetStage, needed);
    }

    private static boolean hasStageCapacity(
            EngineServerState st, UUID casterUuid, SkillSpec spec, SkillStageSpec targetStage, int needed
    ) {
        int serverCount = 0;
        int casterCount = 0;
        for (int i = 0; i < st.activeStages.size(); i++) {
            StageInstance inst = st.activeStages.get(i);
            if (inst.spec.id().equals(spec.id())) {
                serverCount++;
                if (casterUuid != null && casterUuid.equals(inst.casterUuid)) casterCount++;
            } else if (inst.stage().motion().getClass() == targetStage.motion().getClass()) {
                serverCount++;
            }
        }
        // A dynamic staggered stage reserves its delayed slots along with live instances.
        if (!targetStage.spawnPattern().countExpr().isConstant()) {
            for (int i = 0; i < st.pendingSalvos.size(); i++) {
                var queued = st.pendingSalvos.get(i);
                if (queued.spec().id().equals(spec.id())) {
                    serverCount++;
                    if (casterUuid != null && casterUuid.equals(queued.casterUuid())) casterCount++;
                } else if (queued.spec().stages().get(queued.stageIndex()).motion().getClass() == targetStage.motion().getClass()) {
                    serverCount++;
                }
            }
        }
        if (serverCount + needed > targetStage.maxActivePerServer()) return false;
        return targetStage.maxActivePerCaster() <= 0 || casterCount + needed <= targetStage.maxActivePerCaster();
    }

    static boolean launch(
            EngineServerState st, ServerPlayer player, SkillSpec spec, double chargeRatio,
            long existingVfxId, long now
    ) {
        return launchStage(st, player, spec, 0, chargeRatio, existingVfxId, 0L, true, now);
    }

    static boolean launchStage(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int stageIndex,
            double chargeRatio, long existingVfxId, long sustainSessionId, boolean applyMobility, long now
    ) {
        return launchStage(st, player, spec, stageIndex, chargeRatio, existingVfxId, sustainSessionId, applyMobility, 0, now);
    }

    static boolean launchStage(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int stageIndex,
            double chargeRatio, long existingVfxId, long sustainSessionId, boolean applyMobility,
            int comboStepIndex, long now
    ) {
        if (player == null || spec == null || stageIndex < 0 || stageIndex >= spec.stages().size()) return false;
        Vec3 eyes = player.getEyePosition();
        SkillStageSpec entry = spec.stages().get(stageIndex);
        boolean isBeamRay = entry.motion() instanceof SkillMotionSpec.CasterAttached ca
                && entry.detector().shape() == DetectorSpec.Shape.RAY_CAPSULE;
        Vec3 look = isBeamRay ? player.getLookAngle() : player.getViewVector(1.0F);
        LivingEntity target = TargetLockService.resolveLockedTargetForCast(st, player, spec, eyes);
        Vec3 aim = SkillAimQueries.resolveAim(eyes, look, target, st.vecScratch);
        boolean horizontal = entry.motion() instanceof SkillMotionSpec.WallFrame
                || (entry.motion() instanceof SkillMotionSpec.CasterAttached ca && ca.horizontalOnly());
        Vec3 sweepAim = horizontal ? SkillAimQueries.horizontalAim(aim, Math.toRadians(player.getYRot())) : null;
        boolean launched = launch(st, player, spec, stageIndex, chargeRatio, existingVfxId, sustainSessionId,
                comboStepIndex, now, eyes, aim, sweepAim, target, applyMobility);
        // Only a committed cast can summon an echo; sustain repeats cannot create or refresh one.
        if (launched && applyMobility) st.casterEchoes.onCast(player, spec, now);
        return launched;
    }

    static boolean launch(
            EngineServerState st, ServerPlayer player, SkillSpec spec, double chargeRatio,
            long existingVfxId, long now, Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget
    ) {
        return launch(st, player, spec, 0, chargeRatio, existingVfxId, 0L, 0,
                now, eyes, aim, sweepAim, lockedTarget);
    }

    static boolean launch(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int stageIndex, double chargeRatio,
            long existingVfxId, long sustainSessionId, long now,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget
    ) {
        return launch(st, player, spec, stageIndex, chargeRatio, existingVfxId, sustainSessionId, 0,
                now, eyes, aim, sweepAim, lockedTarget);
    }

    static boolean launch(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int stageIndex, double chargeRatio,
            long existingVfxId, long sustainSessionId, int comboStepIndex, long now,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget
    ) {
        return launch(st, player, spec, stageIndex, chargeRatio, existingVfxId, sustainSessionId, comboStepIndex,
                now, eyes, aim, sweepAim, lockedTarget, false);
    }

    private static boolean launch(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int stageIndex, double chargeRatio,
            long existingVfxId, long sustainSessionId, int comboStepIndex, long now,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget, boolean applyMobility
    ) {
        SkillStageSpec entry = spec.stages().get(stageIndex);
        StageContext rootContext = StageContext.root(UUID.randomUUID(), chargeRatio, now);
        if (st.trace != null && st.trace.bind(player.getUUID(), spec.id(), rootContext.castId())) {
            st.trace.event(now, "entry " + entry.id() + " chargeRatio=" + chargeRatio
                    + (lockedTarget == null ? " aim=look direction" : " lockedTarget=" + lockedTarget.getUUID()));
        }
        var pattern = SpawnCountResolver.resolve(st, player.level(), player, player.getUUID(), spec, entry,
                rootContext, eyes, lockedTarget, comboStepIndex, now);
        if (!entry.spawnPattern().countExpr().isConstant()
                && !hasStageCapacity(st, player.getUUID(), spec, entry, pattern.effectiveCount())) {
            if (st.trace != null && st.trace.matches(rootContext.castId())) st.trace.event(now, "denied entry capacity: requested=" + pattern.effectiveCount());
            if (existingVfxId > 0L) VfxServerRuntime.stop(existingVfxId);
            return false;
        }
        if (applyMobility) {
            CombatResolver.applyMobility(st, player, spec,
                    sweepAim != null && spec.mobility().kind() == SkillSpec.MobilityKind.DASH ? sweepAim : aim);
        }
        boolean reuseExistingVfx = existingVfxId > 0L
                && entry.motion() instanceof SkillMotionSpec.Straight s && !s.homing().active()
                && pattern.effectiveCount() == 1;
        if (existingVfxId > 0L && !reuseExistingVfx) {
            VfxServerRuntime.stop(existingVfxId);
            existingVfxId = -1L;
        }

        // A dynamic launch can synchronously trigger a second pattern; do not overwrite its parent's slots.
        List<SpawnPatternCalculator.SpawnSlot> slots = entry.spawnPattern().countExpr().isConstant()
                ? st.spawnSlotsScratch : new ArrayList<>(pattern.effectiveCount());
        SpawnPatternCalculator.generateInto(
                pattern, aim.x, aim.y, aim.z, now ^ st.allocateInstanceId(), slots);
        if (slots.isEmpty()) return false;

        boolean anyStarted = false;
        int total = slots.size();
        for (int i = 0; i < total; i++) {
            SpawnPatternCalculator.SpawnSlot slot = slots.get(i);
            long slotVfxId = (i == 0 && reuseExistingVfx) ? existingVfxId : -1L;
            if (slot.delayTicks() > 0) {
                st.pendingSalvos.add(new EngineServerState.PendingSalvo(
                        player.level(),
                        player.getUUID(),
                        new WeakReference<>(player),
                        spec,
                        stageIndex,
                        rootContext,
                        slot,
                        eyes,
                        aim,
                        sweepAim,
                        lockedTarget != null ? lockedTarget.getUUID() : null,
                        now + slot.delayTicks(),
                        comboStepIndex
                ));
                anyStarted = true;
                continue;
            }
            if (launchSlotInstance(st, player.level(), player, spec, stageIndex, rootContext, slot,
                    slotVfxId, sustainSessionId, comboStepIndex, now, eyes, aim, sweepAim, lockedTarget)) {
                anyStarted = true;
            }
        }
        if (!anyStarted) {
            return false;
        }
        st.immunity.onCast(player.getUUID(), spec.damageImmunity().onCast(), now, spec.targetFilter(), spec.id());
        if (!spec.displacements().isEmpty()) {
            double castRadius = EngineExprSupport.evalDetectorRadius(st, spec, entry, player, comboStepIndex, rootContext, now);
            DisplacementService.applyEvent(
                    st, player.level(), DisplacementSpec.TriggerEvent.ON_CAST,
                    player, player.getUUID(), lockedTarget, spec, rootContext,
                    eyes, aim, castRadius, now);
        }
        for (StatusSpec.Entry entryStatus : spec.statuses().onCast()) {
            CombatResolver.applyStatusEntry(st, player.level(), player, player.getUUID(), player,
                    entryStatus, spec.id(), null, 0.0, now);
        }
        PassiveService.fireOnCast(st, player.level(), player, spec, rootContext, now);
        return true;
    }

    private static boolean launchSlotInstance(
            EngineServerState st,
            ServerLevel level,
            Entity caster,
            SkillSpec spec,
            int stageIndex,
            StageContext context,
            SpawnPatternCalculator.SpawnSlot slot,
            long existingVfxId,
            long sustainSessionId,
            int comboStepIndex,
            long now,
            Vec3 baseOrigin,
            Vec3 baseAim,
            Vec3 sweepAim,
            LivingEntity lockedTarget
    ) {
        SkillStageSpec stage = spec.stages().get(stageIndex);
        UUID casterUuid = caster != null ? caster.getUUID() : null;
        if (!hasStageCapacity(st, casterUuid, spec, stage, 1)) {
            if (st.trace != null && st.trace.matches(context.castId())) st.trace.event(now, "denied slot capacity: " + stage.id());
            if (existingVfxId > 0L) VfxServerRuntime.stop(existingVfxId);
            return false;
        }
        StageInstance inst = new StageInstance(
                st.allocateInstanceId(), level, caster, spec, context.chargeRatio(), now, existingVfxId);
        inst.stageIndex = stageIndex;
        inst.comboStepIndex = comboStepIndex;
        inst.context = context;
        if (st.tracing(inst)) st.trace.event(now, "slot stage=" + stage.id() + " activeId=" + inst.activeId);
        inst.sustainSessionId = sustainSessionId;
        inst.phaseAngleDeg = slot.phaseAngleDeg();
        Vec3 slotOrigin = stage.motion() instanceof SkillMotionSpec.Orbit
                ? baseOrigin
                : baseOrigin.add(slot.offsetX(), slot.offsetY(), slot.offsetZ());
        Vec3 slotDir = new Vec3(slot.dirX(), slot.dirY(), slot.dirZ());
        Vec3 slotSweep = sweepAim != null
                ? SkillAimQueries.horizontalAim(slotDir, Math.atan2(-slotDir.x, slotDir.z))
                : null;
        inst.posX = slotOrigin.x;
        inst.posY = slotOrigin.y;
        inst.posZ = slotOrigin.z;
        inst.dirX = slotDir.x;
        inst.dirY = slotDir.y;
        inst.dirZ = slotDir.z;
        inst.capturePrevPos();

        ServerPlayer sp = caster instanceof ServerPlayer player ? player : null;
        if (!initStage(st, inst, sp, true, slotOrigin, slotDir, slotSweep, lockedTarget, now)) {
            if (inst.vfxInstanceId > 0L) VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        return true;
    }

    /**
     * Initializes the current {@code inst.stage()}. Adds {@code inst} to {@code st.activeStages} on
     * {@code initialCast == true} unless the stage resolved instantaneously on cast (e.g., 0-delay sweep
     * or instant muzzle hit). On transitions ({@code initialCast == false}), {@code inst} stays at its
     * existing slot unless immediate resolution finishes it (removed if immediate).
     */
    private static boolean initStage(
            EngineServerState st, StageInstance inst, ServerPlayer player, boolean initialCast,
            Vec3 eyes, Vec3 aim, Vec3 sweepAim, LivingEntity lockedTarget, long now
    ) {
        SkillSpec spec = inst.spec;
        SkillStageSpec stage = inst.stage();
        ServerLevel level = inst.level;
        SkillMotionSpec motion = stage.motion();
        CastOriginSpec originSpec = spec.resolvedCastOrigin();
        Identifier assetId = EngineHudSync.resolveAssetId(st, LOGGER, spec.vfx().asset());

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
                    if (originSpec.isPlainEyeForward()) {
                        desiredOrigin = eyes.add(aim.scale(straight.launchForwardOffset()));
                        launchAim = aim;
                    } else {
                        desiredOrigin = CastOriginResolver.resolveSafeWorldOrigin(level, player, originSpec, aim);
                        Vec3 aimPoint = CastOriginResolver.resolveAimTargetPoint(level, player, eyes, aim,
                                straight.maxRange() + Math.max(0.0, originSpec.forwardOffset()),
                                spec.targetFilter(), lockedTarget);
                        launchAim = CastOriginResolver.convergeDirection(desiredOrigin, aimPoint, aim);
                    }
                    if (inst.vfxInstanceId < 0L && assetId != null) {
                        double life = Math.max(0.5, straight.flightDurationSeconds(0) + spec.vfx().tailSeconds() + 2.0);
                        inst.vfxInstanceId = straight.homing().active()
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
                    inst.straightKinematics.sweep(stageProbe(st, inst, straight), hit,
                            eyes.x, eyes.y, eyes.z, desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                            straight.hitRadius() * TelegraphMath.MUZZLE_CHECK_RADIUS_SCALE);
                    if (inst.straightKinematics.tryBounce(hit)) {
                        inst.posX = hit.x; inst.posY = hit.y; inst.posZ = hit.z;
                        inst.dirX = inst.straightKinematics.dirX();
                        inst.dirY = inst.straightKinematics.dirY();
                        inst.dirZ = inst.straightKinematics.dirZ();
                    } else if (hit.hit) {
                        Vec3 hitPos = new Vec3(hit.x, hit.y, hit.z);
                        inst.posX = hit.x; inst.posY = hit.y; inst.posZ = hit.z;
                        var routes = hit.isBlock ? stage.transitions().blockHitRoutes() : stage.transitions().entityHitRoutes();
                        LivingEntity struck = !hit.isBlock && level.getEntity(hit.entityId) instanceof LivingEntity e ? e : null;
                        var next = selectTransition(st, inst, player, routes, struck, now, hit.isBlock ? "on_block_hit" : "on_entity_hit");
                        double backoff = Math.max(0.15, eyes.distanceTo(hitPos) * 0.85);
                        Vec3 muzzle = eyes.add(launchAim.scale(backoff));
                        signal(st, inst, now, spec.vfx().releaseSignal(), muzzle, launchAim);
                        signal(st, inst, now, spec.vfx().hitSignal(), hitPos, launchAim);
                        StageDetectorRunner.resolveImpact(st, level, inst.casterUuid, player, spec, stage,
                                inst.chargeRatio, hitPos, launchAim, hit.isBlock ? -1 : hit.entityId, inst, LOGGER);
                        finishLaunchContact(st, inst, player, next, struck, now);
                        return true;
                    }
                    signal(st, inst, now, spec.vfx().releaseSignal(), desiredOrigin, launchAim);
                    StageDetectorRunner.playCue(level, desiredOrigin.x, desiredOrigin.y, desiredOrigin.z,
                            stage.effects().sounds().castSound(), SoundEvents.WIND_CHARGE_THROW, 0.9f, 1.15f);
                }
            }
            case SkillMotionSpec.GravityBallistic grav -> {
                Vec3 origin = initialCast
                        ? (originSpec.isPlainEyeForward() ? eyes.add(aim.scale(grav.launchForwardOffset()))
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
                        ? (originSpec.isPlainEyeForward() ? eyes.add(aim.scale(arc.launchForwardOffset()))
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
                            var next = selectTransition(st, inst, player, stage.transitions().blockHitRoutes(), null, now, "on_block_hit");
                            StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, player, now, true, LOGGER);
                            if (inst.vfxInstanceId > 0L) signal(st, inst, now, spec.vfx().hitSignal(), hitPos, hAim);
                            finishLaunchContact(st, inst, player, next, null, now);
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
                }
            }
            case SkillMotionSpec.Stationary s -> {
                if (initialCast) {
                    Vec3 center = s.ground().anchorToSurface()
                            ? SkillAimQueries.pullCenter(level, eyes, aim, s.castRange(), s.ground().snapDownRange(), lockedTarget)
                            : eyes.add(aim.scale(s.castRange()));
                    inst.posX = center.x;
                    inst.posY = center.y + s.ground().hoverHeight();
                    inst.posZ = center.z;
                }
                initTimedField(st, inst, player, initialCast, assetId, now);
            }
            case SkillMotionSpec.WallFrame wf -> {
                Vec3 forward = sweepAim != null ? sweepAim
                        : SkillAimQueries.horizontalAim(player.getLookAngle(), Math.toRadians(player.getYRot()));
                Vec3 basePoint = SkillAimQueries.pullCenter(level, player.position().add(0, 1.0, 0),
                        forward, wf.castDistance(), wf.ground().snapDownRange(), null);
                inst.wallFrame = NormalWallFrame.fromAim(player.getX(), basePoint.y + wf.ground().hoverHeight(), player.getZ(),
                        forward.x, forward.z, wf.castDistance(), wf.wallWidth(), wf.wallHeight());
                inst.posX = inst.wallFrame.centerX();
                inst.posY = inst.wallFrame.baseY();
                inst.posZ = inst.wallFrame.centerZ();
                initTimedField(st, inst, player, initialCast, assetId, now);
            }
            case SkillMotionSpec.CasterAttached ca -> {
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
                        if (trySwitchOnKill(st, inst, player, now)) return true;
                        if (!initialCast) st.activeStages.remove(inst);
                        return true;
                    }
                    inst.endTick = now + stage.cadence().delayTicks();
                } else {
                    // Beam-style caster-attached ray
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

                if (anchorTarget != null && anchorTarget.isAlive() && !anchorTarget.isRemoved()) {
                    inst.orbitAnchorUuid = anchorTarget.getUUID();
                    inst.orbitCenterX = anchorTarget.getX();
                    inst.orbitCenterY = anchorTarget.getY();
                    inst.orbitCenterZ = anchorTarget.getZ();
                    inst.orbitAnchorLost = false;
                } else if (orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.LOCKED_TARGET
                        && orbit.onAnchorLost() == SkillMotionSpec.Orbit.OnAnchorLost.EXPIRE && initialCast) {
                    return false;
                } else {
                    inst.orbitAnchorUuid = null;
                    Vec3 fixedCenter = initialCast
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
                    VfxPayloads.OrbitMotion orbitMsg = new VfxPayloads.OrbitMotion(
                            orbit.startRadius(), orbit.endRadius(),
                            orbit.angularSpeedDegPerSec() * inst.context.speedMultiplier(),
                            inst.orbitBaseAngleDeg, orbit.heightOffset(), durSec);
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
                StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, player, now, true, LOGGER);
                if (trySwitchOnKill(st, inst, player, now)) return true;
            }
        }
        return true;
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
            inst.envelope = cad.envelope();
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
            } else if (stage.motion() instanceof SkillMotionSpec.Orbit) {
                inst.endTick = now + 40L;
            } else {
                inst.endTick = Long.MAX_VALUE;
            }
        }

        if (player != null && !inst.context.cloneDescendant() && inst.spec.recast().enabled()) {
            RecastSpec r = inst.spec.recast();
            boolean eligibleStage = stage.transitions().onRecast().isPresent()
                    || stage.effects().recastDamage() > 0.0 || stage.effects().recastForceStrength() > 0.0
                    || !r.recastVfxAsset().isBlank() || !stage.effects().recastVfxAsset().isBlank();
            if (eligibleStage) {
                st.recasts.arm(player.getUUID(), inst.spec.id(), inst.activeId,
                        now + r.minDelayTicks(), now + r.resolveWindowTicks(cad.defaultRecastWindowTicks()), r);
            }
        }
    }

    static void stepAll(MinecraftServer server, EngineServerState st, long now) {
        drainPendingSalvos(st, now);
        st.dueStageClones.clear();
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            StageInstance inst = st.activeStages.get(i);
            try {
                inst.capturePrevPos();
                SkillStageSpec beforeStage = inst.stage();
                double beforeDistance = inst.flightDistance();
                if (!stepSingle(server, st, inst, i, now)) {
                    st.stageInteractions.clearStage(inst.activeId);
                    st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
                } else if (beforeStage.cloneSelf().maxClones() > 0 && inst.stage() == beforeStage
                        && !inst.context.cloneDescendant() && inst.emittedClones < beforeStage.cloneSelf().maxClones()
                        && inst.lastCloneAttemptTick != now
                        && beforeStage.cloneSelf().due(now - inst.stageStartTick, beforeDistance, inst.flightDistance())) {
                    inst.lastCloneAttemptTick = now;
                    st.dueStageClones.add(inst);
                }
            } catch (RuntimeException ex) {
                LOGGER.error("Dropping faulted skill stage {} (activeId={})",
                        inst != null && inst.spec != null ? inst.spec.id() : "<null>",
                        inst != null ? inst.activeId : -1L, ex);
                removeSameElement(st.activeStages, i, inst);
                if (inst != null) {
                    st.stageInteractions.clearStage(inst.activeId);
                    if (inst.spec != null) st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                }
            }
        }
        try {
            StageInteractionRunner.resolveStepInteractions(server, st, now, LOGGER);
            StageCloneService.emitDue(st, now);
        } finally {
            st.dueStageClones.clear();
        }
    }

    private static void drainPendingSalvos(EngineServerState st, long now) {
        if (st.pendingSalvos.isEmpty()) return;
        for (int i = 0; i < st.pendingSalvos.size(); ) {
            EngineServerState.PendingSalvo salvo = st.pendingSalvos.get(i);
            if (now < salvo.releaseTick()) {
                i++;
                continue;
            }
            st.pendingSalvos.remove(i);
            Entity caster = CombatResolver.resolveCasterEntity(salvo.level(), salvo.casterUuid(), salvo.casterRef());
            boolean casterValid = caster != null && caster.isAlive() && !caster.isRemoved()
                    && caster.level() == salvo.level()
                    && (!(caster instanceof ServerPlayer sp) || EngineHudSync.canCast(sp));
            if (!casterValid) {
                UUID deadCastId = salvo.context().castId();
                st.pendingSalvos.removeIf(p -> p.context().castId().equals(deadCastId));
                continue;
            }
            LivingEntity locked = salvo.lockedTargetUuid() != null
                    && salvo.level().getEntity(salvo.lockedTargetUuid()) instanceof LivingEntity le
                    && le.isAlive() && !le.isRemoved() ? le : null;
            Vec3 origin = caster instanceof ServerPlayer sp ? sp.getEyePosition() : salvo.eyes();
            Vec3 aim = caster instanceof ServerPlayer sp
                    ? SkillAimQueries.resolveAim(origin, sp.getViewVector(1.0F), locked, st.vecScratch)
                    : salvo.baseAim();
            var rawSlot = salvo.slot();
            var liveSlot = new SpawnPatternCalculator.SpawnSlot(
                    rawSlot.index(), rawSlot.total(),
                    rawSlot.offsetX(), rawSlot.offsetY(), rawSlot.offsetZ(),
                    aim.x, aim.y, aim.z, rawSlot.phaseAngleDeg(), 0);
            launchSlotInstance(st, salvo.level(), caster, salvo.spec(), salvo.stageIndex(), salvo.context(),
                    liveSlot, -1L, 0L, salvo.comboStepIndex(), now, origin, aim, salvo.sweepAim(), locked);
        }
    }

    /** Returns {@code true} if the stage instance remains active after this tick. */
    private static boolean stepSingle(
            MinecraftServer server, EngineServerState st, StageInstance inst, int listIndex, long now
    ) {
        inst.resetStepOutcome();
        SkillStageSpec stage = inst.stage();
        SkillMotionSpec motion = stage.motion();
        Entity caster = CombatResolver.resolveCasterEntity(inst.level, inst.casterUuid, inst.casterRef);
        if (inst.sustainSessionId > 0L && inst.vfxInstanceId > 0L && (now - inst.stageStartTick) % 40L == 0L) {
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
                            st.activeStages.remove(listIndex);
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
                if (trySwitchOnKill(st, inst, caster, now)) return true;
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
                        inst.level, caster, grav.maxBounces() > 0, inst.spec.targetFilter());
                BallisticMotionMath.stepGravity(inst.posX, inst.posY, inst.posZ,
                        inst.velX, inst.velY, inst.velZ, grav.gravityPerTick(), grav.hitRadius(),
                        grav.ground(), gp, sp, inst.probeHit, st.motionStepScratch);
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
                if (outcome == BallisticMotionMath.Outcome.CONTINUE && inst.travelled >= grav.maxRange() - 1.0e-9) {
                    outcome = BallisticMotionMath.Outcome.EXPIRED;
                }
                if (outcome != BallisticMotionMath.Outcome.CONTINUE) {
                    if (StageInteractionRunner.checkIncomingTerminalInteraction(st, inst, now)) {
                        if (inst.pendingCancel) {
                            st.activeStages.remove(listIndex);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        return true;
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, outcome, step.targetEntityId);
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (trySwitchOnKill(st, inst, caster, now)) return true;
                return true;
            }
            case SkillMotionSpec.ArcBezier arc -> {
                double ds = (arc.speedPerTick() * inst.context.speedMultiplier()) / Math.max(1.0e-4, inst.arcLength);
                double nextS = Math.min(1.0, inst.arcProgress + ds);
                BallisticMotionMath.GroundProbe gp = (wx, refY, wz, su, md) ->
                        SkillAimQueries.sampleTerrainSurfaceY(inst.level, wx, refY, wz, su, md, st.terrainPosScratch);
                BallisticMotionMath.SegmentSweepProbe sp = SkillAimQueries.segmentProbe(
                        inst.level, caster, false, inst.spec.targetFilter());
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
                            st.activeStages.remove(listIndex);
                            VfxServerRuntime.stop(inst.vfxInstanceId);
                            return false;
                        }
                        return true;
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, step.outcome, step.targetEntityId);
                }
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (trySwitchOnKill(st, inst, caster, now)) return true;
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
                    st.activeStages.remove(listIndex);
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
                        StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, true, LOGGER);
                    }
                    return finishMovingTerminal(st, inst, caster, listIndex, now, BallisticMotionMath.Outcome.BLOCK_HIT, -1);
                }
                inst.travelled += advance;
                tickPeriodicDetectorIfArmed(st, inst, caster, now);
                if (trySwitchOnKill(st, inst, caster, now)) return true;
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
                        signal(st, inst, now, inst.spec.vfx().hitSignal(),
                                new Vec3(inst.posX, inst.posY + 0.6, inst.posZ), new Vec3(0, 0, 1));
                        StageDetectorRunner.resolveEndOrRecastBurst(st, inst, caster,
                                stage.effects().endPopDamageExpr(), stage.effects().endPopKnockback(),
                                "", SoundEvents.WIND_CHARGE_BURST.value(), LOGGER);
                        if (stage.transitions().onKill().isPresent() && inst.consumeKillAnchor()) {
                            return handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().onKill(), true);
                        }
                    }
                    return handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                boolean active = inst.envelope == null
                        || (inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0)
                        || inst.envelope.isGameplayActive(now - inst.stageStartTick);
                if (active) {
                    boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, LOGGER);
                    if (trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.WallFrame ignored -> {
                if (now >= inst.endTick) {
                    return handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                boolean active = inst.envelope == null
                        || (inst.sustainSessionId > 0L && inst.spec.sustain().repeatIntervalTicks() == 0)
                        || inst.envelope.isGameplayActive(now - inst.stageStartTick);
                if (active) {
                    boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, LOGGER);
                    if (trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.CasterAttached ca -> {
                if (stage.detector().shape() == DetectorSpec.Shape.CONE_SWEEP) {
                    if (now < inst.endTick) return true;
                    if (caster instanceof ServerPlayer sp && sp.level() == inst.level && EngineHudSync.canCast(sp)) {
                        StageDetectorRunner.stepConeSweep(st, inst.level, sp, inst.casterUuid, inst.spec, stage,
                                inst.chargeRatio, new Vec3(inst.dirX, inst.dirY, inst.dirZ), now, inst);
                        if (trySwitchOnKill(st, inst, sp, now)) return true;
                    }
                    st.activeStages.remove(listIndex);
                    return false;
                }
                // Beam tracking caster aim
                ServerPlayer sp = server.getPlayerList().getPlayer(inst.casterUuid);
                if (sp == null && inst.casterRef != null && inst.casterRef.get() instanceof ServerPlayer cached) sp = cached;
                if (sp == null || sp.level() != inst.level || !EngineHudSync.canCast(sp)) {
                    st.activeStages.remove(listIndex);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                if (inst.cadence != null && inst.cadence.isExpired(now)) {
                    return handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), true);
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
                boolean pulse = inst.cadence != null && inst.cadence.tryPulse(now);
                if (pulse) {
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, sp, now, true, LOGGER);
                    if (trySwitchOnKill(st, inst, sp, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.LinkedTether lt -> {
                ServerPlayer sp = server.getPlayerList().getPlayer(inst.casterUuid);
                if (sp == null && inst.casterRef != null && inst.casterRef.get() instanceof ServerPlayer cached) sp = cached;
                Entity te = inst.tetheredTargetUuid == null ? null : inst.level.getEntity(inst.tetheredTargetUuid);
                if (sp == null || sp.level() != inst.level || !EngineHudSync.canCast(sp)
                        || !(te instanceof LivingEntity target) || !target.isAlive() || target.isRemoved()) {
                    st.activeStages.remove(listIndex);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                Vec3 eyes = sp.getEyePosition();
                Vec3 tc = target.getBoundingBox().getCenter();
                double dist = eyes.distanceTo(tc);
                if (dist > lt.breakRange()) {
                    if (stage.effects().breakDamage() > 0.0) {
                        var src = CombatResolver.bypassCooldownMagicSource(inst.level, sp);
                        var outcome = CombatResolver.applyHitDamage(inst.level, src, target, stage.effects().breakDamage());
                        CombatResolver.applySkillHitEffects(st, inst.level, sp, inst.casterUuid, target, inst.spec, tc, outcome);
                        CombatResolver.recordKillIfDead(inst, outcome, target);
                    }
                    if (trySwitchOnKill(st, inst, sp, now)) return true;
                    Identifier breakId = EngineHudSync.resolveAssetId(st, LOGGER, stage.effects().secondaryVfxAsset());
                    if (breakId != null) {
                        VfxServerRuntime.start(breakId, VfxAnchor.world(inst.level, tc.x, tc.y, tc.z, 0, 0),
                                null, false, Map.of(), 0.8);
                    }
                    StageDetectorRunner.playCue(inst.level, tc.x, tc.y, tc.z,
                            stage.effects().sounds().endSound(), SoundEvents.CHAIN_BREAK, 0.95f, 1.1f);
                    st.activeStages.remove(listIndex);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                    return false;
                }
                if (now >= inst.endTick) {
                    return handleTransitionOrStop(st, inst, sp, listIndex, now, stage.transitions().expireRoutes(), false);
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
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, sp, now, true, LOGGER);
                    if (trySwitchOnKill(st, inst, sp, now)) return true;
                }
                return true;
            }
            case SkillMotionSpec.Orbit orbit -> {
                if (now >= inst.endTick) {
                    if (stage.effects().endPopDamage() > 0.0 || stage.effects().endPopKnockback() > 0.0) {
                        signal(st, inst, now, inst.spec.vfx().hitSignal(),
                                new Vec3(inst.posX, inst.posY, inst.posZ), new Vec3(inst.dirX, 0, inst.dirZ));
                        StageDetectorRunner.resolveEndOrRecastBurst(st, inst, caster,
                                stage.effects().endPopDamage(), stage.effects().endPopKnockback(),
                                "", SoundEvents.WIND_CHARGE_BURST.value(), LOGGER);
                        if (stage.transitions().onKill().isPresent() && inst.consumeKillAnchor()) {
                            return handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().onKill(), true);
                        }
                    }
                    return handleTransitionOrStop(st, inst, caster, listIndex, now, stage.transitions().expireRoutes(), false);
                }
                if (!inst.orbitAnchorLost && orbit.anchor() != SkillMotionSpec.Orbit.AnchorMode.FIXED_POINT) {
                    Entity anchor = orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.CASTER
                            ? caster
                            : (inst.orbitAnchorUuid == null ? null : inst.level.getEntity(inst.orbitAnchorUuid));
                    if (anchor == null || !anchor.isAlive() || anchor.isRemoved() || anchor.level() != inst.level) {
                        if (orbit.onAnchorLost() == SkillMotionSpec.Orbit.OnAnchorLost.EXPIRE) {
                            st.activeStages.remove(listIndex);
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
                    StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, pulse, LOGGER);
                    if (trySwitchOnKill(st, inst, caster, now)) return true;
                }
                return true;
            }
        }
    }

    private static void tickPeriodicDetectorIfArmed(EngineServerState st, StageInstance inst, Entity caster, long now) {
        if (inst.cadence == null) return;
        CadenceSpec.Mode m = inst.stage().cadence().mode();
        if ((m == CadenceSpec.Mode.PERIODIC || m == CadenceSpec.Mode.THREE_BEAT) && inst.cadence.tryPulse(now)) {
            StageDetectorRunner.stepPeriodicOrWallPulse(st, inst, caster, now, true, LOGGER);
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
            st.activeStages.remove(listIndex);
            VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }

        // 1. New hover_height stop semantics: do NOT detonate block impact; hover cleanly & follow on_ground_hover!
        if (outcome == BallisticMotionMath.Outcome.HOVER_LANDED) {
            if (tr.onGroundHover().isPresent()) {
                return handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onGroundHover(), false);
            }
            if (stage.effects().explodeOnExpire()) {
                signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
                StageDetectorRunner.resolveImpact(st, inst.level, inst.casterUuid, caster, inst.spec, stage,
                        inst.chargeRatio, pos, aim, -1, inst, LOGGER);
                if (tr.onKill().isPresent() && inst.consumeKillAnchor()) {
                    return handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onKill(), true);
                }
            } else {
                VfxServerRuntime.stop(inst.vfxInstanceId);
            }
            st.activeStages.remove(listIndex);
            return false;
        }

        // 2. Block/Entity/Expire transitions & impacts
        LivingEntity hit = outcome == BallisticMotionMath.Outcome.ENTITY_HIT
                && inst.level.getEntity(targetEntityId) instanceof LivingEntity living ? living : null;
        StageTransitions.Routes routes = switch (outcome) {
            case BLOCK_HIT -> tr.blockHitRoutes();
            case ENTITY_HIT -> tr.entityHitRoutes();
            case EXPIRED -> tr.expireRoutes();
            default -> StageTransitions.Routes.NONE;
        };
        StageTransitions.Target next = selectTransition(st, inst, caster, routes, hit, now, outcome.name());

        boolean shouldExplode = outcome == BallisticMotionMath.Outcome.BLOCK_HIT
                || outcome == BallisticMotionMath.Outcome.ENTITY_HIT
                || (outcome == BallisticMotionMath.Outcome.EXPIRED && stage.effects().explodeOnExpire());
        if (shouldExplode && !(stage.motion() instanceof SkillMotionSpec.TerrainFollow)) {
            signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
            StageDetectorRunner.resolveImpact(st, inst.level, inst.casterUuid, caster, inst.spec, stage,
                    inst.chargeRatio, pos, aim, targetEntityId, inst, LOGGER);
        } else if (stage.motion() instanceof SkillMotionSpec.TerrainFollow) {
            signal(st, inst, now, inst.spec.vfx().hitSignal(), pos, aim);
            StageDetectorRunner.playCue(inst.level, pos.x, pos.y, pos.z,
                    stage.effects().sounds().endSound(), SoundEvents.WIND_CHARGE_BURST.value(), 0.85f, 1.3f);
        }

        if (tr.onKill().isPresent() && inst.consumeKillAnchor()) {
            return handleTransitionOrStop(st, inst, caster, listIndex, now, tr.onKill(), true);
        }
        if (next.isPresent()) {
            if (hit != null) inst.stepTriggerTargetUuid = hit.getUUID(); // Not an adjacent splash victim.
            return handleTransitionOrStop(st, inst, caster, listIndex, now, next, true);
        }
        if (!shouldExplode && !(stage.motion() instanceof SkillMotionSpec.TerrainFollow)) {
            VfxServerRuntime.stop(inst.vfxInstanceId);
        }
        st.activeStages.remove(listIndex);
        return false;
    }

    /** A launch-offset collision occurs before initStage registers the instance in activeStages. */
    private static void finishLaunchContact(EngineServerState st, StageInstance inst, Entity caster,
                                            StageTransitions.Target next, LivingEntity hit, long now) {
        var kill = inst.stage().transitions().onKill();
        if (kill.isPresent() && inst.consumeKillAnchor()) next = kill;
        else if (hit != null) inst.stepTriggerTargetUuid = hit.getUUID();
        if (!next.isPresent()) return;
        if (!st.activeStages.contains(inst)) st.activeStages.add(inst);
        switchToStage(st, inst, caster, next, now);
    }

    private static boolean trySwitchOnKill(
            EngineServerState st, StageInstance inst, Entity caster, long now
    ) {
        StageTransitions.Target killTarget = inst.stage().transitions().onKill();
        if (!killTarget.isPresent() || !inst.consumeKillAnchor()) return false;
        if (!st.activeStages.contains(inst)) st.activeStages.add(inst);
        return switchToStage(st, inst, caster, killTarget, now);
    }

    private static StageTransitions.Target selectTransition(EngineServerState st, StageInstance inst, Entity caster,
                                                            StageTransitions.Routes routes, LivingEntity hit, long now, String event) {
        // Evaluate the same ordered rules once; never rerun the conditions just for tracing.
        StageTransitions.Target chosen;
        if (routes.conditional()) {
            StageContext ctx = inst.context;
            double distance = caster != null && hit != null ? Math.sqrt(caster.distanceToSqr(hit)) : 0.0;
            EngineExprSupport.populateConditionAndExpr(st, ctx.chargeRatio(), ctx.damageMultiplier(), ctx.speedMultiplier(),
                    ctx.radiusMultiplier(), inst.comboStepIndex, 0.0, caster, hit, distance, now);
            chosen = routes.select(st.exprScratch, st.status, inst.casterUuid, hit != null ? hit.getUUID() : null,
                    st.envScratch, now);
        } else {
            chosen = routes.fallback();
        }
        if (st.tracing(inst)) {
            String reason = "no match";
            for (int i = 0; i < routes.branches().size(); i++) {
                var b = routes.branches().get(i);
                if (b.target() == chosen) {
                    reason = (b.when() == null ? "default" : "condition matched") + " branch[" + i + "] -> " + chosen.nextStageId();
                    break;
                }
            }
            st.trace.event(now, inst.stage().id() + " " + event + ": " + reason
                    + (hit == null ? "" : " target=" + hit.getUUID()));
        }
        return chosen;
    }

    private static boolean handleTransitionOrStop(
            EngineServerState st, StageInstance inst, Entity caster, int listIndex, long now,
            StageTransitions.Routes routes, boolean keepVfxIfNone
    ) {
        return handleTransitionOrStop(st, inst, caster, listIndex, now,
                selectTransition(st, inst, caster, routes, null, now, "on_expire"), keepVfxIfNone);
    }

    static boolean handleTransitionOrStop(
            EngineServerState st, StageInstance inst, Entity caster, int listIndex, long now,
            StageTransitions.Target target, boolean keepVfxIfNone
    ) {
        if (target == null || !target.isPresent()) {
            st.activeStages.remove(listIndex);
            if (!keepVfxIfNone) VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        return switchToStage(st, inst, caster, target, now);
    }

    static boolean switchToStage(
            EngineServerState st, StageInstance inst, Entity caster, StageTransitions.Target target, long now
    ) {
        StageContext nextContext = inst.context.advance(inst.stepTriggerTargetUuid, target.excludeTriggerTarget());
        if (st.tracing(inst)) {
            var tr = inst.stage().transitions();
            String cause = target == tr.onKill() ? "on_kill" : target == tr.onRecast() ? "on_recast"
                    : target == tr.onGroundHover() ? "on_ground_hover" : "route/interaction";
            st.trace.event(now, "transition request " + cause + ": " + inst.stage().id() + " -> " + target.nextStageId());
        }
        if (nextContext.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH)) {
            if (st.tracing(inst)) st.trace.event(now, "denied transition: depth limit");
            LOGGER.warn("Blocked stage transition depth limit on skill '{}' activeId={} at stage '{}' (maxDepth={})",
                    inst.spec.id(), inst.activeId, inst.stage().id(), StageContext.DEFAULT_MAX_SPAWN_DEPTH);
            st.activeStages.remove(inst);
            VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        if (!inst.tryConsumeTransitionBudget(now, LOGGER)) {
            if (st.tracing(inst)) st.trace.event(now, "denied transition: per-tick limit");
            st.activeStages.remove(inst);
            VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        int nextIdx = inst.spec.indexOfStage(target.nextStageId());
        if (nextIdx < 0) return false;
        st.stageInteractions.clearStage(inst.activeId);
        inst.context = nextContext;
        inst.stageIndex = nextIdx;
        SkillStageSpec nextStage = inst.stage();
        inst.resolvedDetectorRadius = EngineExprSupport.evalDetectorRadius(
                st, inst.spec, nextStage, caster, inst.comboStepIndex, nextContext, now);
        Vec3 baseDir = new Vec3(inst.dirX, inst.dirY, inst.dirZ);
        List<SpawnPatternCalculator.SpawnSlot> patternSlots = List.of();
        var pattern = nextStage.spawnPattern();
        if (!pattern.countExpr().isConstant()) {
            LivingEntity trigger = nextContext.triggerTargetId() != null
                    && inst.level.getEntity(nextContext.triggerTargetId()) instanceof LivingEntity le ? le : null;
            pattern = SpawnCountResolver.resolve(st, inst.level, caster, inst.casterUuid, inst.spec, nextStage,
                    nextContext, new Vec3(inst.posX, inst.posY, inst.posZ), trigger, inst.comboStepIndex, now);
            int additional = pattern.effectiveCount() - (st.activeStages.contains(inst) ? 1 : 0);
            if (!hasStageCapacity(st, inst.casterUuid, inst.spec, nextStage, additional)) {
                if (st.tracing(inst)) st.trace.event(now, "denied transition capacity: requested=" + additional);
                st.activeStages.remove(inst);
                VfxServerRuntime.stop(inst.vfxInstanceId);
                return false;
            }
        }
        if (pattern.effectiveCount() > 1) {
            patternSlots = SpawnPatternCalculator.generate(
                    pattern, baseDir.x, baseDir.y, baseDir.z, now ^ inst.activeId);
            SpawnPatternCalculator.SpawnSlot first = patternSlots.get(0);
            inst.phaseAngleDeg = first.phaseAngleDeg();
            if (!(nextStage.motion() instanceof SkillMotionSpec.Orbit)) {
                inst.posX += first.offsetX();
                inst.posY += first.offsetY();
                inst.posZ += first.offsetZ();
            }
            inst.dirX = first.dirX();
            inst.dirY = first.dirY();
            inst.dirZ = first.dirZ();
        }
        String sig = !target.vfxSignal().isBlank() ? target.vfxSignal() : nextStage.onEnterVfxSignal();
        Vec3 p = new Vec3(inst.posX, inst.posY, inst.posZ);
        if (inst.vfxInstanceId > 0L) {
            VfxServerRuntime.moveWorld(inst.vfxInstanceId, p);
            double r = inst.scaledDetectorRadius();
            if (r > 0.0) {
                VfxServerRuntime.setParam(inst.vfxInstanceId, "radius", r);
                VfxServerRuntime.setParam(inst.vfxInstanceId, "diameter", r * 2.0);
            }
            double nextSec = Math.max(0.5, nextStage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND
                    + inst.spec.vfx().tailSeconds());
            VfxServerRuntime.extendMinimumSeconds(inst.vfxInstanceId, nextSec);
            if (!sig.isBlank()) {
                Vec3 vfxFwd = stageVfxForward(nextStage, inst.dirX, inst.dirY, inst.dirZ);
                signal(st, inst, now, sig, p, vfxFwd);
            }
        }
        ServerPlayer sp = caster instanceof ServerPlayer pCaster ? pCaster : null;
        if (!initStage(st, inst, sp, false, p, new Vec3(inst.dirX, inst.dirY, inst.dirZ),
                new Vec3(inst.dirX, 0.0, inst.dirZ), null, now)) {
            st.activeStages.remove(inst);
            VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        if (patternSlots.size() > 1) {
            Vec3 baseOrigin = new Vec3(inst.posX, inst.posY, inst.posZ);
            for (int s = 1; s < patternSlots.size(); s++) {
                SpawnPatternCalculator.SpawnSlot extra = patternSlots.get(s);
                if (extra.delayTicks() > 0) {
                    st.pendingSalvos.add(new EngineServerState.PendingSalvo(
                            inst.level, inst.casterUuid, inst.casterRef, inst.spec,
                            nextIdx, nextContext, extra, baseOrigin, baseDir,
                            new Vec3(baseDir.x, 0.0, baseDir.z), null, now + extra.delayTicks()));
                } else {
                    launchSlotInstance(st, inst.level, caster, inst.spec, nextIdx, nextContext,
                            extra, -1L, inst.sustainSessionId, inst.comboStepIndex, now, baseOrigin, baseDir,
                            new Vec3(baseDir.x, 0.0, baseDir.z), null);
                }
            }
        }
        return st.activeStages.contains(inst);
    }

    static void stopSustainedStages(EngineServerState st, UUID casterUuid, long sessionId) {
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            StageInstance inst = st.activeStages.get(i);
            boolean matchesSession = sessionId > 0L
                    ? inst.sustainSessionId == sessionId
                    : (casterUuid != null && casterUuid.equals(inst.casterUuid) && inst.sustainSessionId > 0L);
            if (!matchesSession) continue;
            st.activeStages.remove(i);
            st.stageInteractions.clearStage(inst.activeId);
            st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
            VfxServerRuntime.stop(inst.vfxInstanceId);
        }
    }

    private static void signal(EngineServerState st, StageInstance inst, long now, String name, Vec3 position, Vec3 forward) {
        boolean sent = VfxServerRuntime.signal(inst.vfxInstanceId, name, position, forward);
        if (sent && st.tracing(inst)) st.trace.event(now, "VFX signal=" + name + " instance=" + inst.vfxInstanceId);
    }

    static Vec3 stageVfxForward(SkillStageSpec stage, double dirX, double dirY, double dirZ) {
        if (stage.motion() instanceof SkillMotionSpec.Stationary
                || stage.motion() instanceof SkillMotionSpec.WallFrame
                || stage.motion() instanceof SkillMotionSpec.TerrainFollow) {
            return SkillAimQueries.horizontalAim(new Vec3(dirX, 0.0, dirZ), 0.0);
        }
        Vec3 raw = new Vec3(dirX, dirY, dirZ);
        return raw.lengthSqr() > 1.0e-8 ? raw.normalize() : new Vec3(0.0, 0.0, 1.0);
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
        StageDetectorRunner.collectCandidates(st, inst.level, inst.casterUuid, caster,
                inst.spec, homing.selector(), nearby, now, locked);
        double minCos = homing.maxConeDeg() >= 179.9 ? -1.0 : Math.cos(Math.toRadians(homing.maxConeDeg()));
        TargetSelector.LosProbe los = (x0, y0, z0, x1, y1, z1) ->
                SkillAimQueries.hasLineOfSight(inst.level, new Vec3(x0, y0, z0), new Vec3(x1, y1, z1));

        int idx = TargetSelector.pickBestIndex(inst.posX, inst.posY, inst.posZ,
                inst.dirX, inst.dirY, inst.dirZ, minCos, r, homing.selector(),
                st.selectorCandidatesScratch, los);
        if (idx < 0) return;

        var chosen = st.selectorCandidatesScratch.get(idx);
        if (st.tracing(inst)) st.trace.event(now, "homing " + homing.selector().priority() + " entity=" + chosen.id());
        BallisticMotionMath.steerDirection(inst.dirX, inst.dirY, inst.dirZ,
                chosen.centerX() - inst.posX, chosen.centerY() - inst.posY, chosen.centerZ() - inst.posZ,
                homing.turnRateDegPerTick(), st.vecScratch);
        inst.dirX = st.vecScratch[0];
        inst.dirY = st.vecScratch[1];
        inst.dirZ = st.vecScratch[2];
    }

    private static ProjectileKinematics.HitProbe stageProbe(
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

    static boolean executeRecast(
            EngineServerState st, ServerPlayer player, SkillSpec spec, long activeId, RecastSpec rSpec, long now
    ) {
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            StageInstance inst = st.activeStages.get(i);
            if (inst.activeId != activeId) continue;

            inst.resetStepOutcome();
            SkillStageSpec stage = inst.stage();
            StageEffectSpec fx = stage.effects();
            StageTransitions.Target recastTarget = stage.transitions().onRecast();

            boolean hasRecastBurst = !fx.recastDamageExpr().isConstant()
                    || fx.recastDamage() > 0.0
                    || fx.recastForceStrength() > 0.0;
            if (hasRecastBurst) {
                String vfxOverride = !rSpec.recastVfxAsset().isBlank() ? rSpec.recastVfxAsset() : fx.recastVfxAsset();
                var fallbackSound = inst.wallFrame != null ? SoundEvents.GLASS_BREAK : SoundEvents.WIND_CHARGE_BURST.value();
                StageDetectorRunner.resolveEndOrRecastBurst(st, inst, player,
                        fx.recastDamageExpr(), fx.recastForceStrength(), vfxOverride, fallbackSound, LOGGER);
            }
            boolean hasRecastDisplacement = false;
            for (int d = 0; d < inst.spec.displacements().size(); d++) {
                if (inst.spec.displacements().get(d).trigger() == DisplacementSpec.TriggerEvent.ON_RECAST) {
                    hasRecastDisplacement = true;
                    break;
                }
            }
            if (hasRecastDisplacement) {
                DisplacementService.applyEvent(
                        st, inst.level, DisplacementSpec.TriggerEvent.ON_RECAST,
                        player, inst.casterUuid, null, inst.spec, inst.context,
                        new Vec3(inst.posX, inst.posY, inst.posZ),
                        new Vec3(inst.dirX, inst.dirY, inst.dirZ),
                        inst.scaledDetectorRadius(), now);
            }

            if (stage.transitions().onKill().isPresent() && inst.consumeKillAnchor()) {
                recastTarget = stage.transitions().onKill();
            }
            if (recastTarget.isPresent()) {
                boolean switched = switchToStage(st, inst, player, recastTarget, now);
                if (!switched) st.recasts.disarmIfId(inst.casterUuid, spec.id(), activeId);
                // A dispatched burst/displacement is already a cast even if the follow-up
                // transition stops. Do not refund an action whose world effects ran.
                return switched || hasRecastBurst || hasRecastDisplacement;
            }
            if (rSpec.endOnRecast()) {
                st.activeStages.remove(i);
                st.stageInteractions.clearStage(inst.activeId);
                boolean hasOverride = !rSpec.recastVfxAsset().isBlank() || !fx.recastVfxAsset().isBlank();
                if (inst.vfxInstanceId > 0L) {
                    if (hasOverride) {
                        VfxServerRuntime.stop(inst.vfxInstanceId);
                    } else {
                        VfxServerRuntime.extendMinimumSeconds(inst.vfxInstanceId, 1.1);
                        signal(st, inst, now, "recast", null, null);
                    }
                }
            }
            return true;
        }
        return false;
    }

    static void launchWallSlamFollowUp(
            EngineServerState st,
            ServerLevel level,
            Entity caster,
            UUID casterUuid,
            WeakReference<Entity> casterRef,
            SkillSpec spec,
            StageContext context,
            String stageId,
            Vec3 hitPos,
            long now
    ) {
        if (spec == null || context == null || context.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH)) return;
        int idx = spec.indexOfStage(stageId);
        if (idx < 0) return;
        SkillStageSpec targetStage = spec.stages().get(idx);
        if (!targetStage.spawnPattern().countExpr().isConstant()) {
            spawnExternalStage(st, level, caster, casterUuid, spec, idx, context, hitPos, new Vec3(0, 0, 1), null, 0, now);
            return;
        }
        if (!hasStageCapacity(st, casterUuid, spec, targetStage, 1)) return;
        StageInstance inst = new StageInstance(
                st.allocateInstanceId(), level, caster, spec, context.chargeRatio(), now, -1L);
        if (casterUuid != null) {
            inst.casterUuid = casterUuid;
            inst.casterRef = casterRef;
        }
        inst.stageIndex = idx;
        inst.context = context;
        inst.posX = hitPos.x;
        inst.posY = hitPos.y;
        inst.posZ = hitPos.z;
        inst.dirX = 0.0;
        inst.dirY = 0.0;
        inst.dirZ = 1.0;
        inst.capturePrevPos();
        ServerPlayer sp = caster instanceof ServerPlayer pCaster ? pCaster : null;
        if (initStage(st, inst, sp, false, hitPos, new Vec3(0, 0, 1), new Vec3(0, 0, 1), null, now)) {
            st.activeStages.add(inst);
        }
    }

    static boolean spawnExternalStage(
            EngineServerState st,
            ServerLevel level,
            Entity caster,
            UUID casterUuid,
            SkillSpec spec,
            int stageIndex,
            StageContext context,
            Vec3 origin,
            Vec3 aim,
            LivingEntity target,
            int comboStepIndex,
            long now
    ) {
        if (st == null || level == null || spec == null || context == null
                || context.exceedsMaxDepth(StageContext.DEFAULT_MAX_SPAWN_DEPTH)
                || stageIndex < 0 || stageIndex >= spec.stages().size()) {
            return false;
        }
        SkillStageSpec targetStage = spec.stages().get(stageIndex);
        Vec3 safeOrigin = origin != null ? origin : (caster != null ? caster.getEyePosition() : Vec3.ZERO);
        var pattern = SpawnCountResolver.resolve(st, level, caster, casterUuid, spec, targetStage,
                context, safeOrigin, target, comboStepIndex, now);
        int needed = pattern.effectiveCount();
        if (!hasStageCapacity(st, casterUuid, spec, targetStage, needed)) {
            return false;
        }
        Vec3 safeAim = (aim != null && aim.lengthSqr() > 1.0e-8) ? aim.normalize() : new Vec3(0.0, 0.0, 1.0);
        Vec3 sweepAim = SkillAimQueries.horizontalAim(safeAim, 0.0);
        // A dynamic launch can synchronously trigger a second pattern; do not overwrite its parent's slots.
        List<SpawnPatternCalculator.SpawnSlot> slots = targetStage.spawnPattern().countExpr().isConstant()
                ? st.spawnSlotsScratch : new ArrayList<>(pattern.effectiveCount());
        SpawnPatternCalculator.generateInto(
                pattern, safeAim.x, safeAim.y, safeAim.z,
                now ^ st.allocateInstanceId(), slots);
        if (slots.isEmpty()) return false;

        boolean anyStarted = false;
        int total = slots.size();
        for (int i = 0; i < total; i++) {
            SpawnPatternCalculator.SpawnSlot slot = slots.get(i);
            if (slot.delayTicks() > 0) {
                st.pendingSalvos.add(new EngineServerState.PendingSalvo(
                        level, casterUuid,
                        caster != null ? new WeakReference<>(caster) : null,
                        spec, stageIndex, context, slot,
                        safeOrigin, safeAim, sweepAim,
                        target != null ? target.getUUID() : null,
                        now + slot.delayTicks(),
                        comboStepIndex));
                anyStarted = true;
            } else {
                if (launchSlotInstance(st, level, caster, spec, stageIndex, context, slot,
                        -1L, 0L, comboStepIndex, now, safeOrigin, safeAim, sweepAim, target)) {
                    anyStarted = true;
                }
            }
        }
        return anyStarted;
    }
}
