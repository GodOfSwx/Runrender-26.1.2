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
    static final Logger LOGGER = LogUtils.getLogger();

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

        List<SpawnPatternCalculator.SpawnSlot> slots = st.acquireSpawnSlots();
        boolean anyStarted = false;
        try {
            SpawnPatternCalculator.generateInto(
                    pattern, aim.x, aim.y, aim.z, now ^ st.allocateInstanceId(), slots);
            if (slots.isEmpty()) return false;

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
                            comboStepIndex,
                            sustainSessionId,
                            true, null
                    ));
                    anyStarted = true;
                    continue;
                }
                if (launchSlotInstance(st, player.level(), player, spec, stageIndex, rootContext, slot,
                        slotVfxId, sustainSessionId, comboStepIndex, now, eyes, aim, sweepAim, lockedTarget)) {
                    anyStarted = true;
                }
            }
        } finally {
            st.releaseSpawnSlots();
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
        PassiveService.fireOnCast(st, player.level(), player, spec, rootContext, comboStepIndex, now);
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
        return launchSlotInstance(st, level, caster, spec, stageIndex, context, slot, existingVfxId,
                sustainSessionId, comboStepIndex, now, baseOrigin, baseAim, sweepAim, lockedTarget, true, null);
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
            LivingEntity lockedTarget,
            boolean projectFromOrigin,
            EngineServerState.TransitionSibling sibling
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
        if (sibling != null) inst.castLockedTargetUuid = sibling.castLockedTargetUuid();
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
        // Orbit adds the slot phase itself; the slot aim already includes it for RING/FAN.
        Vec3 initAim = stage.motion() instanceof SkillMotionSpec.Orbit ? baseAim : slotDir;
        if (!StageInitializer.initStage(st, inst, sp, true, projectFromOrigin, slotOrigin, initAim, slotSweep, lockedTarget, now)) {
            if (inst.vfxInstanceId > 0L) VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        if (sibling != null && stage.motion() instanceof SkillMotionSpec.Orbit
                && inst.vfxInstanceId > 0L && !sibling.entrySignal().isBlank()) {
            // This sibling already started on its own orbit. A targeted signal would freeze it.
            signal(st, inst, now, sibling.entrySignal(), null, null);
        }
        return true;
    }

    static void stepAll(MinecraftServer server, EngineServerState st, long now) {
        drainPendingSalvos(st, now);
        st.dueStageClones.clear();
        st.beginStagePairBatch();
        try {
            stepActiveStages(server, st, now);
        } finally {
            st.endStagePairBatch();
        }
        try {
            StageInteractionRunner.resolveStepInteractions(server, st, now, LOGGER);
            StageCloneService.emitDue(st, now);
        } finally {
            st.dueStageClones.clear();
        }
    }

    private static void stepActiveStages(MinecraftServer server, EngineServerState st, long now) {
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            if (i >= st.activeStages.size()) {
                i = st.activeStages.size() - 1;
                if (i < 0) break;
            }
            StageInstance inst = st.activeStages.get(i);
            if (inst.pendingCancel) continue; // An earlier terminal interaction canceled it; the sweep removes it.
            try {
                SkillStageSpec beforeStage = inst.stage();
                double beforeDistance = inst.flightDistance();
                inst.capturePrevPos();
                if (!StageMotionStepper.stepSingle(server, st, inst, i, now)) {
                    st.retireStagePairs(inst.activeId);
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
                    st.retireStagePairs(inst.activeId);
                    if (inst.spec != null) st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
                    VfxServerRuntime.stop(inst.vfxInstanceId);
                }
            }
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
            Vec3 origin = (salvo.trackCasterEyes() && caster instanceof ServerPlayer sp)
                    ? sp.getEyePosition() : salvo.eyes();
            Vec3 aim = (salvo.trackCasterEyes() && caster instanceof ServerPlayer sp)
                    ? SkillAimQueries.resolveAim(origin, sp.getViewVector(1.0F), locked, st.vecScratch)
                    : salvo.baseAim();
            var rawSlot = salvo.slot();
            Vec3 slotDir;
            if (salvo.trackCasterEyes()) {
                double baseYaw = Math.atan2(-salvo.baseAim().x, salvo.baseAim().z);
                double liveYaw = Math.atan2(-aim.x, aim.z);
                double dYaw = liveYaw - baseYaw;
                double c = Math.cos(dYaw), s = Math.sin(dYaw);
                double rx = rawSlot.dirX() * c - rawSlot.dirZ() * s;
                double rz = rawSlot.dirX() * s + rawSlot.dirZ() * c;
                double ry = rawSlot.dirY() + (aim.y - salvo.baseAim().y);
                Vec3 rotated = new Vec3(rx, ry, rz);
                slotDir = rotated.lengthSqr() > 1.0e-8 ? rotated.normalize() : aim;
            } else {
                slotDir = new Vec3(rawSlot.dirX(), rawSlot.dirY(), rawSlot.dirZ());
            }
            var liveSlot = new SpawnPatternCalculator.SpawnSlot(
                    rawSlot.index(), rawSlot.total(),
                    rawSlot.offsetX(), rawSlot.offsetY(), rawSlot.offsetZ(),
                    slotDir.x, slotDir.y, slotDir.z, rawSlot.phaseAngleDeg(), 0);
            launchSlotInstance(st, salvo.level(), caster, salvo.spec(), salvo.stageIndex(), salvo.context(),
                    liveSlot, -1L, salvo.sustainSessionId(), salvo.comboStepIndex(), now, origin, aim, salvo.sweepAim(), locked,
                    salvo.sibling() == null || !(salvo.spec().stages().get(salvo.stageIndex()).motion() instanceof SkillMotionSpec.Orbit),
                    salvo.sibling());
        }
    }

    static boolean trySwitchOnKill(
            EngineServerState st, StageInstance inst, Entity caster, long now
    ) {
        StageTransitions.Target killTarget = inst.stage().transitions().onKill();
        if (!killTarget.isPresent() || !inst.consumeKillAnchor()) return false;
        if (!st.activeStages.contains(inst)) st.activeStages.add(inst);
        return switchToStage(st, inst, caster, killTarget, now);
    }

    /** A launch-offset collision occurs before initStage registers the instance in activeStages. */
    static void finishLaunchContact(
            EngineServerState st, StageInstance inst, Entity caster,
            StageTransitions.Target next, LivingEntity hit, long now
    ) {
        var kill = inst.stage().transitions().onKill();
        if (kill.isPresent() && inst.consumeKillAnchor()) next = kill;
        else if (hit != null) inst.stepTriggerTargetUuid = hit.getUUID();
        if (!next.isPresent()) return;
        if (!st.activeStages.contains(inst)) st.activeStages.add(inst);
        switchToStage(st, inst, caster, next, now);
    }

    static StageTransitions.Target selectTransition(
            EngineServerState st, StageInstance inst, Entity caster,
            StageTransitions.Routes routes, LivingEntity hit, long now, String event
    ) {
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

    static boolean handleTransitionOrStop(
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
            removeSameElement(st.activeStages, listIndex, inst);
            if (!keepVfxIfNone) VfxServerRuntime.stop(inst.vfxInstanceId);
            return false;
        }
        return switchToStage(st, inst, caster, target, now);
    }

    // A deferred interaction or recast can hit a guard outside the motion step's exit cleanup.
    private static void abortGuardedTransition(EngineServerState st, StageInstance inst) {
        st.retireStagePairs(inst.activeId);
        abortAfterPairCleanup(st, inst);
    }

    // Pair cleanup has already been requested. Never disarm a newer cast of the same skill.
    private static void abortAfterPairCleanup(EngineServerState st, StageInstance inst) {
        st.activeStages.remove(inst);
        st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
        VfxServerRuntime.stop(inst.vfxInstanceId);
    }

    private enum TransitionResult { REJECTED, COMPLETED, ACTIVE }

    // Motion callers need liveness; recast settlement needs to know whether the action ran.
    static boolean switchToStage(
            EngineServerState st, StageInstance inst, Entity caster, StageTransitions.Target target, long now
    ) {
        return transition(st, inst, caster, target, now) == TransitionResult.ACTIVE;
    }

    private static TransitionResult transition(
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
            abortGuardedTransition(st, inst);
            return TransitionResult.REJECTED;
        }
        if (!inst.tryConsumeTransitionBudget(now, LOGGER)) {
            if (st.tracing(inst)) st.trace.event(now, "denied transition: per-tick limit");
            abortGuardedTransition(st, inst);
            return TransitionResult.REJECTED;
        }
        int nextIdx = inst.spec.indexOfStage(target.nextStageId());
        if (nextIdx < 0) return TransitionResult.REJECTED;
        st.stageInteractions.clearStage(inst.activeId);
        boolean wasOrbit = inst.stage().motion() instanceof SkillMotionSpec.Orbit;
        inst.context = nextContext;
        inst.stageIndex = nextIdx;
        SkillStageSpec nextStage = inst.stage();
        inst.resolvedDetectorRadius = EngineExprSupport.evalDetectorRadius(
                st, inst.spec, nextStage, caster, inst.comboStepIndex, nextContext, now);
        Vec3 baseOrigin = new Vec3(inst.posX, inst.posY, inst.posZ);
        Vec3 baseDir = new Vec3(inst.dirX, inst.dirY, inst.dirZ);
        List<SpawnPatternCalculator.SpawnSlot> patternSlots = List.of();
        var pattern = nextStage.spawnPattern();
        boolean dynamic = !pattern.countExpr().isConstant();
        if (dynamic) {
            LivingEntity trigger = nextContext.triggerTargetId() != null
                    && inst.level.getEntity(nextContext.triggerTargetId()) instanceof LivingEntity le ? le : null;
            pattern = SpawnCountResolver.resolve(st, inst.level, caster, inst.casterUuid, inst.spec, nextStage,
                    nextContext, new Vec3(inst.posX, inst.posY, inst.posZ), trigger, inst.comboStepIndex, now);
        }
        // Admit the whole destination before reusing the first slot or queuing siblings.
        // Fixed patterns can skip both scans when even counting every active stage and
        // charging the reused slot twice fits. Dynamic counts also reserve pending salvos.
        int count = pattern.effectiveCount();
        long upperBound = (long) st.activeStages.size() + count;
        if (dynamic || upperBound > nextStage.maxActivePerServer()
                || (nextStage.maxActivePerCaster() > 0 && upperBound > nextStage.maxActivePerCaster())) {
            int additional = count - (st.activeStages.contains(inst) ? 1 : 0);
            if (!hasStageCapacity(st, inst.casterUuid, inst.spec, nextStage, additional)) {
                if (st.tracing(inst)) st.trace.event(now, "denied transition capacity: requested=" + additional);
                abortAfterPairCleanup(st, inst);
                return TransitionResult.REJECTED;
            }
        }
        if (count > 1) {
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
        } else {
            // The stored phase belongs to the outgoing spawn pattern, not the destination.
            inst.phaseAngleDeg = 0.0;
        }
        String sig = !target.vfxSignal().isBlank() ? target.vfxSignal() : nextStage.onEnterVfxSignal();
        Vec3 p = new Vec3(inst.posX, inst.posY, inst.posZ);
        boolean toOrbit = nextStage.motion() instanceof SkillMotionSpec.Orbit;
        LivingEntity orbitLock = toOrbit && inst.castLockedTargetUuid != null
                && inst.level.getEntity(inst.castLockedTargetUuid) instanceof LivingEntity locked
                && locked.isAlive() && !locked.isRemoved() ? locked : null;
        // Orbit resolves its actual world point and tangent in initStage. Other
        // stages (including instant contact) keep their existing pre-init ordering.
        if (!toOrbit && inst.vfxInstanceId > 0L) {
            boolean detach = wasOrbit && nextStage.motion() instanceof SkillMotionSpec.Stationary;
            if (!detach) VfxServerRuntime.moveWorld(inst.vfxInstanceId, p);
            publishStageEntry(st, inst, now, sig, p, nextStage.cadence().totalTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND);
            if (detach) {
                VfxServerRuntime.changeMotion(inst.vfxInstanceId, p,
                        stageVfxForward(nextStage, inst.dirX, inst.dirY, inst.dirZ), null, null);
            }
        }
        ServerPlayer sp = caster instanceof ServerPlayer pCaster ? pCaster : null;
        // The instance ID survives the switch, but the window belongs to the outgoing stage.
        // Clear it before initialization so an eligible successor can arm its own window.
        if (inst.spec.recast().enabled()) {
            st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
        }
        Vec3 initAim = nextStage.motion() instanceof SkillMotionSpec.Orbit ? baseDir : new Vec3(inst.dirX, inst.dirY, inst.dirZ);
        if (!StageInitializer.initStage(st, inst, sp, false, p, initAim,
                new Vec3(inst.dirX, 0.0, inst.dirZ), orbitLock, now)) {
            abortAfterPairCleanup(st, inst);
            return TransitionResult.REJECTED;
        }
        if (inst.vfxInstanceId > 0L && nextStage.motion() instanceof SkillMotionSpec.Orbit orbit) {
            var motion = StageInitializer.orbitMotion(inst, orbit);
            var startPoint = new Vec3(inst.posX, inst.posY, inst.posZ);
            publishStageEntry(st, inst, now, sig, startPoint, motion.durationSeconds());
            Entity owner = inst.orbitAnchorLost ? null
                    : orbit.anchor() == SkillMotionSpec.Orbit.AnchorMode.CASTER ? sp : orbitLock;
            VfxServerRuntime.changeMotion(inst.vfxInstanceId,
                    new Vec3(inst.orbitCenterX, inst.orbitCenterY, inst.orbitCenterZ), null, owner, motion);
        }
        if (patternSlots.size() > 1) {
            var sibling = new EngineServerState.TransitionSibling(inst.castLockedTargetUuid, sig);
            for (int s = 1; s < patternSlots.size(); s++) {
                SpawnPatternCalculator.SpawnSlot extra = patternSlots.get(s);
                if (extra.delayTicks() > 0) {
                    st.pendingSalvos.add(new EngineServerState.PendingSalvo(
                            inst.level, inst.casterUuid, inst.casterRef, inst.spec,
                            nextIdx, nextContext, extra, baseOrigin, baseDir,
                            new Vec3(baseDir.x, 0.0, baseDir.z), orbitLock == null ? null : orbitLock.getUUID(),
                            now + extra.delayTicks(),
                            inst.comboStepIndex, inst.sustainSessionId, false, sibling));
                } else {
                    launchSlotInstance(st, inst.level, caster, inst.spec, nextIdx, nextContext,
                            extra, -1L, inst.sustainSessionId, inst.comboStepIndex, now, baseOrigin, baseDir,
                            new Vec3(baseDir.x, 0.0, baseDir.z), orbitLock, !toOrbit, sibling);
                }
            }
        }
        if (st.activeStages.contains(inst)) return TransitionResult.ACTIVE;
        // An instant sweep can finish during successful initialization. Keep its VFX tail.
        st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
        return TransitionResult.COMPLETED;
    }

    private static void publishStageEntry(EngineServerState st, StageInstance inst, long now,
                                          String signalName, Vec3 point, double duration) {
        double r = inst.stage().motion() instanceof SkillMotionSpec.Orbit orbit
                ? orbit.hitRadius() * inst.context.radiusMultiplier() : inst.scaledDetectorRadius();
        if (r > 0.0) {
            VfxServerRuntime.setParam(inst.vfxInstanceId, "radius", r);
            VfxServerRuntime.setParam(inst.vfxInstanceId, "diameter", r * 2.0);
        }
        VfxServerRuntime.extendMinimumSeconds(inst.vfxInstanceId, Math.max(0.5, duration + inst.spec.vfx().tailSeconds()));
        if (!signalName.isBlank()) {
            signal(st, inst, now, signalName, point, stageVfxForward(inst.stage(), inst.dirX, inst.dirY, inst.dirZ));
        }
    }

    static void stopSustainedStages(EngineServerState st, UUID casterUuid, long sessionId) {
        st.pendingSalvos.removeIf(p -> sessionId > 0L
                ? p.sustainSessionId() == sessionId
                : (casterUuid != null && casterUuid.equals(p.casterUuid()) && p.sustainSessionId() > 0L));
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            StageInstance inst = st.activeStages.get(i);
            boolean matchesSession = sessionId > 0L
                    ? inst.sustainSessionId == sessionId
                    : (casterUuid != null && casterUuid.equals(inst.casterUuid) && inst.sustainSessionId > 0L);
            if (!matchesSession) continue;
            removeSameElement(st.activeStages, i, inst);
            st.stageInteractions.clearStage(inst.activeId);
            st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
            VfxServerRuntime.stop(inst.vfxInstanceId);
        }
    }

    static void signal(EngineServerState st, StageInstance inst, long now, String name, Vec3 position, Vec3 forward) {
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

    static boolean executeRecast(
            EngineServerState st, ServerPlayer player, SkillSpec spec, long activeId, RecastSpec rSpec, long now
    ) {
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            StageInstance inst = st.activeStages.get(i);
            if (inst.activeId != activeId) continue;
            if (inst.casterUuid != null && !inst.casterUuid.equals(player.getUUID())) continue;
            if (inst.level != player.level()) return false;

            inst.resetStepOutcome();
            SkillStageSpec stage = inst.stage();
            StageEffectSpec fx = stage.effects();
            StageTransitions.Target recastTarget = stage.transitions().onRecast();

            String vfxOverride = !rSpec.recastVfxAsset().isBlank() ? rSpec.recastVfxAsset() : fx.recastVfxAsset();
            boolean hasRecastBurst = !fx.recastDamageExpr().isConstant()
                    || fx.recastDamage() > 0.0
                    || fx.recastForceStrength() > 0.0;
            if (hasRecastBurst) {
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
                var result = transition(st, inst, player, recastTarget, now);
                if (result == TransitionResult.REJECTED) st.recasts.disarmIfId(inst.casterUuid, spec.id(), activeId);
                // A dispatched burst/displacement is already a cast even if the follow-up
                // transition stops. Do not refund an action whose world effects ran.
                return result != TransitionResult.REJECTED || hasRecastBurst || hasRecastDisplacement;
            }
            // An override alone can arm a recast. Do not run a zero-damage burst:
            // that would still query contacts, play a sound and dispatch hit effects.
            boolean hasOverride = !vfxOverride.isBlank();
            if (hasOverride && !hasRecastBurst) {
                StageDetectorRunner.playBurstVisual(st, inst, vfxOverride, LOGGER);
            }
            if (rSpec.endOnRecast()) {
                removeSameElement(st.activeStages, i, inst);
                st.stageInteractions.clearStage(inst.activeId);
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
        Entity resolvedCaster = caster != null ? caster : CombatResolver.resolveCasterEntity(level, casterUuid, casterRef);
        Vec3 aim = resolvedCaster != null ? resolvedCaster.getLookAngle() : new Vec3(0.0, 0.0, 1.0);
        spawnExternalStage(st, level, resolvedCaster, casterUuid, spec, idx, context, hitPos, aim, null, 0, now, false);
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
        return spawnExternalStage(st, level, caster, casterUuid, spec, stageIndex, context,
                origin, aim, target, comboStepIndex, now, true);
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
            long now,
            boolean projectFromOrigin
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
        List<SpawnPatternCalculator.SpawnSlot> slots = st.acquireSpawnSlots();
        boolean anyStarted = false;
        try {
            SpawnPatternCalculator.generateInto(
                    pattern, safeAim.x, safeAim.y, safeAim.z,
                    now ^ st.allocateInstanceId(), slots);
            if (slots.isEmpty()) return false;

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
                            comboStepIndex,
                            0L,
                            false, null));
                    anyStarted = true;
                } else {
                    if (launchSlotInstance(st, level, caster, spec, stageIndex, context, slot,
                            -1L, 0L, comboStepIndex, now, safeOrigin, safeAim, sweepAim, target, projectFromOrigin, null)) {
                        anyStarted = true;
                    }
                }
            }
        } finally {
            st.releaseSpawnSlots();
        }
        return anyStarted;
    }
}
