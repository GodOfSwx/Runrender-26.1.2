package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.engine.model.ComboChainSpec;
import dev.runrender.engine.model.RecastSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SustainSpec;
import dev.runrender.engine.rules.ChargeSessionManager;
import dev.runrender.engine.rules.ComboChainTracker;
import dev.runrender.engine.rules.RecastTracker;
import dev.runrender.engine.rules.SustainTracker;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.VfxAnchor;
import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Coordinates skill input handling, preflight checks (status/cooldown/energy/capacity),
 * hold-to-charge lifecycles, secondary recasts, combo chains, sustained casting, input buffering,
 * and {@link CastPhaseSpec} windups/control locks.
 */
final class CastCoordinator {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Identifier CAST_LOCK_MOVE_MODIFIER_ID =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "cast_lock_move_scale");

    private CastCoordinator() {}

    static void handleInput(EngineServerState st, ServerPlayer player, EnginePayloads.SkillInput msg) {
        if (player == null || msg == null) return;
        rememberPlayer(st, player);
        String requestedId = msg.skillId().isBlank()
                ? EngineHudSync.getSelectedSkillId(st, player.getUUID())
                : SkillCatalog.normalizeId(msg.skillId());
        SkillSpec spec = SkillCatalog.get(requestedId);
        if (spec == null) {
            EngineHudSync.syncHud(st, player, "");
            return;
        }
        switch (msg.action()) {
            case PRESS -> handlePress(st, player, spec, msg.correlationId(), true);
            case RELEASE -> handleRelease(st, player, spec, msg.correlationId());
            case CANCEL -> handleCancel(st, player, msg.correlationId());
        }
    }

    static boolean castDirect(EngineServerState st, ServerPlayer player, SkillSpec spec, double chargeSeconds) {
        if (player == null || spec == null) return false;
        if (!EngineHudSync.canCast(player)) {
            if (st.trace != null && st.trace.inDispatch(player.getUUID(), spec.id()))
                st.trace.event(player.level().getGameTime(), "denied: player cannot cast");
            return false;
        }
        rememberPlayer(st, player);
        ServerLevel level = player.level();
        long now = level.getGameTime();
        if (st.pendingWindups.containsKey(player.getUUID())) {
            notifyWindupPending(st, player);
            return false;
        }
        if (spec.comboChain().enabled()) {
            return castComboStepDirect(st, player, spec, now);
        }
        String gateError = preflightRejection(st, player, spec, now);
        if (gateError != null) {
            int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, 0, now);
            EngineHudSync.notifyRejection(st, player, gateError, st.skillCharges.castCooldownRemainingTicks(
                    player.getUUID(), spec.id(), spec.maxCharges(), cdTicks, now));
            return false;
        }
        double chargeRatio = 1.0;
        if (spec.charge().requiresHold()) {
            double minSec = spec.charge().minTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND;
            double maxSec = spec.charge().maxTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND;
            int heldTicks = (int) Math.round(Math.clamp(chargeSeconds, minSec, maxSec) * ThreeBeatEnvelope.TICKS_PER_SECOND);
            chargeRatio = spec.charge().ratioForHeldTicks(heldTicks);
        }
        if (spec.sustain().enabled()) {
            return startSustainNow(st, player, spec, now, true);
        }
        double cost = EngineExprSupport.evalEnergyCost(st, spec, player, 0, now);
        if (!st.energy.trySpend(player.getUUID(), cost, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return false;
        }
        return dispatchOrWindupStage(st, player, spec, 0, chargeRatio, -1L, cost, false, 0, 0L, now);
    }

    private static boolean castComboStepDirect(EngineServerState st, ServerPlayer player, SkillSpec spec, long now) {
        UUID id = player.getUUID();
        if (st.status.isStunned(id, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.stunned", 0L);
            return false;
        }
        if (st.status.isSilenced(id, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.silenced", 0L);
            return false;
        }
        var res = st.combos.resolvePress(id, spec, now);
        if (!res.ready()) {
            if (st.trace != null && st.trace.inDispatch(id, spec.id())) st.trace.event(now, "denied: combo step not ready");
            return false;
        }
        if (res.startsNewChain()) {
            int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, res.stepIndex(), now);
            long cdRem = st.skillCharges.castCooldownRemainingTicks(id, spec.id(), spec.maxCharges(), cdTicks, now);
            if (cdRem > 0L) {
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.cooldown", cdRem);
                return false;
            }
        }
        ComboChainSpec.Step step = spec.comboChain().step(res.stepIndex());
        int stageIdx = spec.indexOfStage(step.stageId());
        if (stageIdx < 0) return false;
        double stepCost = EngineExprSupport.evalComboStepEnergyCost(st, spec, step, res.stepIndex(), player, now);
        if (!st.energy.trySpend(id, stepCost, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return false;
        }
        if (res.startsNewChain()) {
            settleAbandonedCombo(st, player, st.combos.abandonIfOtherSkill(id, spec.id()), now);
        }
        return dispatchOrWindupStage(st, player, spec, stageIdx, 1.0, -1L, stepCost,
                true, res.stepIndex(), 0L, now);
    }

    private enum PressOutcome {
        EXECUTED,
        WAITING_TEMPORAL,
        HARD_REJECTED
    }

    private static PressOutcome handlePress(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int correlationId, boolean allowBuffer
    ) {
        UUID id = player.getUUID();
        if (!EngineHudSync.canCast(player)) {
            st.bufferedPresses.remove(id);
            EngineHudSync.syncHud(st, player, "");
            return PressOutcome.HARD_REJECTED;
        }
        long now = player.level().getGameTime();
        if (st.charges.held(id) != null) {
            return PressOutcome.HARD_REJECTED;
        }
        if (st.status.isStunned(id, now)) {
            st.bufferedPresses.remove(id);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.stunned", 0L);
            return PressOutcome.HARD_REJECTED;
        }
        if (st.status.isSilenced(id, now)) {
            st.bufferedPresses.remove(id);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.silenced", 0L);
            return PressOutcome.HARD_REJECTED;
        }

        var windup = st.pendingWindups.get(id);
        if (spec.sustain().isToggle() && windup != null && windup.cancelable()
                && windup.sustainSessionId() > 0 && windup.spec().id().equals(spec.id())
                && st.sustains.isSustaining(id, spec.id())) {
            st.bufferedPresses.remove(id);
            stopSustain(st, player, spec, SustainTracker.StopReason.MANUAL_TOGGLE_OFF, now);
            return PressOutcome.EXECUTED;
        }
        var lock = st.controlLocks.get(id);
        if (lock != null && !lock.isExpired(now) && (lock.lockMask() & CastPhaseSpec.LOCK_CAST_BIT) != 0) {
            long rem = lock.expiresTick() - now;
            if (allowBuffer && rem <= bufferWindowTicks()) {
                bufferPress(st, id, spec.id(), correlationId, now);
            }
            return PressOutcome.WAITING_TEMPORAL;
        }
        // The old windup still owns this slot until stepWindups consumes it, even at its release tick.
        if (windup != null) {
            long rem = Math.max(0L, windup.releaseTick() - now);
            if (allowBuffer && rem <= bufferWindowTicks()) {
                bufferPress(st, id, spec.id(), correlationId, now);
            }
            return PressOutcome.WAITING_TEMPORAL;
        }

        if (spec.sustain().isToggle() && st.sustains.isSustaining(id, spec.id())) {
            st.bufferedPresses.remove(id);
            stopSustain(st, player, spec, SustainTracker.StopReason.MANUAL_TOGGLE_OFF, now);
            return PressOutcome.EXECUTED;
        }
        if (spec.sustain().isChannel() && st.sustains.isSustaining(id, spec.id())) {
            return PressOutcome.HARD_REJECTED;
        }
        if (st.sustains.isChanneling(id) && !st.sustains.isSustaining(id, spec.id())) {
            return PressOutcome.HARD_REJECTED;
        }

        if (spec.recast().enabled()) {
            var recast = st.recasts.peek(id, spec.id(), now);
            if (recast.status() == RecastTracker.Status.TOO_EARLY) {
                long rem = st.recasts.minDelayRemainingTicks(id, spec.id(), now);
                if (allowBuffer && rem > 0L && rem <= bufferWindowTicks()) {
                    bufferPress(st, id, spec.id(), correlationId, now);
                }
                return PressOutcome.WAITING_TEMPORAL;
            }
            if (recast.status() == RecastTracker.Status.READY) {
                st.bufferedPresses.remove(id);
                return executeRecast(st, player, spec, recast.activeId(), recast.spec(), now)
                        ? PressOutcome.EXECUTED : PressOutcome.HARD_REJECTED;
            }
        }

        if (spec.comboChain().enabled()) {
            return handleComboPress(st, player, spec, correlationId, allowBuffer, now);
        }

        double energyNeed = EngineExprSupport.evalEnergyCost(st, spec, player, 0, now);
        if (st.energy.current(id, now) + 1.0e-6 < energyNeed) {
            st.bufferedPresses.remove(id);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return PressOutcome.HARD_REJECTED;
        }
        String limitError = capacityRejection(st, id, spec);
        if (limitError != null) {
            st.bufferedPresses.remove(id);
            EngineHudSync.syncHud(st, player, limitError);
            return PressOutcome.HARD_REJECTED;
        }
        int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, 0, now);
        long cdRem = st.skillCharges.castCooldownRemainingTicks(id, spec.id(), spec.maxCharges(), cdTicks, now);
        if (cdRem > 0L) {
            if (allowBuffer && cdRem <= bufferWindowTicks()) {
                bufferPress(st, id, spec.id(), correlationId, now);
            } else {
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.cooldown", cdRem);
            }
            return PressOutcome.WAITING_TEMPORAL;
        }

        st.bufferedPresses.remove(id);
        String prevSelected = st.selectedSkills.put(id, spec.id());
        if (!spec.allowLockOn() && !spec.id().equals(prevSelected)) {
            TargetLockService.clearLock(st, player);
        }

        if (spec.sustain().enabled()) {
            return startSustainNow(st, player, spec, now, false)
                    ? PressOutcome.EXECUTED : PressOutcome.HARD_REJECTED;
        }

        if (!spec.charge().requiresHold()) {
            if (!st.energy.trySpend(id, energyNeed, now)) {
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
                return PressOutcome.HARD_REJECTED;
            }
            return dispatchOrWindupStage(st, player, spec, 0, 1.0, -1L, energyNeed, false, 0, 0L, now)
                    ? PressOutcome.EXECUTED : PressOutcome.HARD_REJECTED;
        }

        Identifier vdfId = EngineHudSync.resolveAssetId(st, LOGGER, spec.vfx().asset());
        double holdBudget = Math.max(15.0, spec.charge().maxTicks() / ThreeBeatEnvelope.TICKS_PER_SECOND + 4.0)
                + spec.maxFlightSeconds() + spec.vfx().tailSeconds();
        VfxAnchor pressAnchor = spec.castOrigin() != null
                ? CastOriginResolver.toVfxAnchor(player, spec.castOrigin())
                : VfxAnchor.entityEyes(player, Math.max(0.0, spec.entryStage().motion().launchForwardOffset()));
        long vfxId = vdfId != null
                ? VfxServerRuntime.start(vdfId, pressAnchor, null, false, Map.of(), holdBudget)
                : -1L;

        var res = st.charges.press(id, spec.id(), spec, vfxId, now, correlationId);
        if (!res.accepted()) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.syncHud(st, player, "");
            return PressOutcome.HARD_REJECTED;
        }
        player.level().playSound(null, player.getX(), player.getEyeY(), player.getZ(),
                SoundEvents.WIND_CHARGE_THROW, SoundSource.PLAYERS, 0.45f, 0.7f);
        EngineHudSync.syncHud(st, player, "");
        return PressOutcome.EXECUTED;
    }

    private static PressOutcome handleComboPress(
            EngineServerState st, ServerPlayer player, SkillSpec spec, int correlationId, boolean allowBuffer, long now
    ) {
        UUID id = player.getUUID();
        var stepRes = st.combos.resolvePress(id, spec, now);
        ComboChainSpec.Step step = spec.comboChain().step(stepRes.stepIndex());
        int stageIdx = spec.indexOfStage(step.stageId());
        if (stageIdx < 0) {
            st.bufferedPresses.remove(id);
            return PressOutcome.HARD_REJECTED;
        }
        double stepEnergyNeed = EngineExprSupport.evalComboStepEnergyCost(st, spec, step, stepRes.stepIndex(), player, now);
        if (st.energy.current(id, now) + 1.0e-6 < stepEnergyNeed) {
            st.bufferedPresses.remove(id);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return PressOutcome.HARD_REJECTED;
        }
        SkillStageSpec targetStage = spec.stages().get(stageIdx);
        if (!StageRunner.hasStageCapacityForStage(st, id, spec, targetStage, 1)) {
            st.bufferedPresses.remove(id);
            EngineHudSync.syncHud(st, player, "skill.runrender.feedback.limit");
            return PressOutcome.HARD_REJECTED;
        }
        if (stepRes.startsNewChain()) {
            int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, stepRes.stepIndex(), now);
            long cdRem = st.skillCharges.castCooldownRemainingTicks(id, spec.id(), spec.maxCharges(), cdTicks, now);
            if (cdRem > 0L) {
                if (allowBuffer && cdRem <= bufferWindowTicks()) {
                    bufferPress(st, id, spec.id(), correlationId, now);
                } else {
                    EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.cooldown", cdRem);
                }
                return PressOutcome.WAITING_TEMPORAL;
            }
        } else if (!stepRes.ready()) {
            long rem = stepRes.remainingStepCooldownTicks();
            if (allowBuffer && rem > 0L && rem <= bufferWindowTicks()) {
                bufferPress(st, id, spec.id(), correlationId, now);
            }
            return PressOutcome.WAITING_TEMPORAL;
        }

        st.bufferedPresses.remove(id);
        String prevSelected = st.selectedSkills.put(id, spec.id());
        if (!spec.allowLockOn() && !spec.id().equals(prevSelected)) {
            TargetLockService.clearLock(st, player);
        }
        if (stepRes.startsNewChain()) {
            settleAbandonedCombo(st, player, st.combos.abandonIfOtherSkill(id, spec.id()), now);
        }
        if (!st.energy.trySpend(id, stepEnergyNeed, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return PressOutcome.HARD_REJECTED;
        }
        boolean launched = dispatchOrWindupStage(st, player, spec, stageIdx, 1.0, -1L, stepEnergyNeed,
                true, stepRes.stepIndex(), 0L, now);
        return launched ? PressOutcome.EXECUTED : PressOutcome.HARD_REJECTED;
    }

    private static boolean startSustainNow(
            EngineServerState st, ServerPlayer player, SkillSpec spec, long now, boolean direct
    ) {
        UUID id = player.getUUID();
        if (st.pendingWindups.containsKey(id)) {
            notifyWindupPending(st, player);
            return false;
        }
        double cost = EngineExprSupport.evalEnergyCost(st, spec, player, 0, now);
        if (!st.energy.trySpend(id, cost, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return false;
        }
        var existing = st.sustains.active(id);
        if (existing != null) {
            stopSustain(st, player, SkillCatalog.get(existing.skillId()), SustainTracker.StopReason.REPLACED, now);
        }
        long sessionId = st.nextSustainSessionId++;
        if (direct || spec.castPhase().windupTicks() <= 0) {
            st.sustains.start(id, spec, now, sessionId);
            if (!StageRunner.launchStage(st, player, spec, 0, 1.0, -1L, sessionId, true, 0, now)) {
                st.sustains.stop(id, SustainTracker.StopReason.CANCEL);
                st.energy.refund(id, cost, now);
                EngineHudSync.syncHud(st, player, "");
                return false;
            }
            applyControlLock(st, player, spec.castPhase(), now);
            if (ownsActiveSustain(st, id, sessionId)) {
                SkillPoseSync.sendActive(st, player, spec, sessionId);
            }
            EngineHudSync.syncHud(st, player, "");
            return true;
        }
        var windup = new EngineServerState.PendingWindup(
                player.level(), id, spec, 0, 1.0, cost, false, 0,
                sessionId, spec.castPhase().cancelable(), now + spec.castPhase().windupTicks());
        if (!reserveWindup(st, player, windup, now)) return false;
        st.sustains.prepare(id, spec, sessionId);
        SkillPoseSync.sendWindup(st, player, windup);
        EngineHudSync.syncHud(st, player, "");
        return true;
    }

    private static boolean dispatchOrWindupStage(
            EngineServerState st,
            ServerPlayer player,
            SkillSpec spec,
            int stageIndex,
            double chargeRatio,
            long vfxId,
            double energySpent,
            boolean isComboStep,
            int comboStepIndex,
            long sustainSessionId,
            long now
    ) {
        CastPhaseSpec phase = spec.castPhase();
        if (phase.windupTicks() > 0 && vfxId < 0L) {
            var windup = new EngineServerState.PendingWindup(
                    player.level(), player.getUUID(), spec, stageIndex, chargeRatio, energySpent,
                    isComboStep, comboStepIndex, sustainSessionId, phase.cancelable(), now + phase.windupTicks());
            if (!reserveWindup(st, player, windup, now)) return false;
            SkillPoseSync.sendWindup(st, player, windup);
            EngineHudSync.syncHud(st, player, "");
            return true;
        }
        applyControlLock(st, player, phase, now);
        return finishStageDispatch(st, player, spec, stageIndex, chargeRatio, vfxId, energySpent,
                isComboStep, comboStepIndex, sustainSessionId, now, null);
    }

    private static boolean reserveWindup(EngineServerState st, ServerPlayer player,
                                         EngineServerState.PendingWindup windup, long now) {
        // Never replace a pending cast: it owns the release, refund and any preparing sustain.
        if (st.pendingWindups.putIfAbsent(windup.casterUuid(), windup) != null) {
            st.energy.refund(windup.casterUuid(), windup.energySpent(), now);
            notifyWindupPending(st, player);
            return false;
        }
        applyControlLock(st, player, windup.spec().castPhase(), now);
        return true;
    }

    private static void notifyWindupPending(EngineServerState st, ServerPlayer player) {
        EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.windup_pending", 0L);
    }

    private static boolean finishStageDispatch(
            EngineServerState st,
            ServerPlayer player,
            SkillSpec spec,
            int stageIndex,
            double chargeRatio,
            long vfxId,
            double energySpent,
            boolean isComboStep,
            int comboStepIndex,
            long sustainSessionId,
            long now,
            EngineServerState.PendingWindup finishedWindup
    ) {
        if (!StageRunner.launchStage(st, player, spec, stageIndex, chargeRatio, vfxId, sustainSessionId, true, comboStepIndex, now)) {
            if (vfxId > 0L) VfxServerRuntime.stop(vfxId);
            st.energy.refund(player.getUUID(), energySpent, now);
            if (sustainSessionId > 0L && ownsActiveSustain(st, player.getUUID(), sustainSessionId)) {
                st.sustains.stop(player.getUUID(), SustainTracker.StopReason.CANCEL);
            }
            clearControlLock(st, player);
            EngineHudSync.syncHud(st, player, "");
            return false;
        }
        if (sustainSessionId == 0L || ownsActiveSustain(st, player.getUUID(), sustainSessionId)) {
            SkillPoseSync.sendActive(st, player, spec, sustainSessionId, finishedWindup);
        }
        if (isComboStep) {
            boolean completed = st.combos.recordStepCast(player.getUUID(), spec, comboStepIndex, now);
            if (completed) {
                int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, comboStepIndex, now);
                st.skillCharges.tryConsumeCharge(player.getUUID(), spec.id(), spec.maxCharges(), cdTicks, now);
            }
        } else if (sustainSessionId == 0L) {
            int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, comboStepIndex, now);
            st.skillCharges.tryConsumeCharge(player.getUUID(), spec.id(), spec.maxCharges(), cdTicks, now);
        }
        EngineHudSync.syncHud(st, player, "");
        return true;
    }

    private static void handleRelease(EngineServerState st, ServerPlayer player, SkillSpec spec, int correlationId) {
        UUID id = player.getUUID();
        ServerLevel level = player.level();
        long now = level.getGameTime();
        if (spec.sustain().isChannel()) {
            st.bufferedPresses.remove(id);
            if (st.sustains.isSustaining(id, spec.id())) {
                stopSustain(st, player, spec, SustainTracker.StopReason.RELEASE, now);
            } else {
                EngineHudSync.syncHud(st, player, "");
            }
            return;
        }
        if (!spec.charge().requiresHold()) {
            return;
        }
        // Key-up may arrive before a buffered press has created a charge session.
        var buffered = st.bufferedPresses.get(id);
        if (buffered != null && buffered.correlationId() == correlationId && buffered.skillId().equals(spec.id())) {
            st.bufferedPresses.remove(id, buffered);
        }
        if (!EngineHudSync.canCast(player)) {
            var cleared = st.charges.forceClearHold(id);
            if (cleared != null) VfxServerRuntime.stop(cleared.vfxInstanceId());
            EngineHudSync.syncHud(st, player, "");
            return;
        }
        var rel = st.charges.release(id, spec.id(), spec, now, correlationId);
        if (!rel.accepted()) {
            if (rel.outcome() != ChargeSessionManager.ReleaseOutcome.DUPLICATE && rel.vfxInstanceId() > 0L) {
                VfxServerRuntime.stop(rel.vfxInstanceId());
            }
            if (rel.outcome() == ChargeSessionManager.ReleaseOutcome.EARLY_TAP) {
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.early_tap", 0L);
            } else if (rel.outcome() == ChargeSessionManager.ReleaseOutcome.COOLDOWN) {
                EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.cooldown", rel.remainingCooldownTicks());
            }
            return;
        }
        launchReadyHold(st, player, spec, rel.chargeRatio(), rel.vfxInstanceId(), now);
    }

    private static void handleCancel(EngineServerState st, ServerPlayer player, int correlationId) {
        UUID id = player.getUUID();
        long now = player.level().getGameTime();
        st.bufferedPresses.remove(id);
        boolean changed = false;

        var canceled = st.charges.cancel(id, correlationId);
        if (canceled != null) {
            VfxServerRuntime.stop(canceled.vfxInstanceId());
            changed = true;
        }
        var windup = st.pendingWindups.get(id);
        if (windup != null && windup.cancelable()) {
            cancelPendingWindup(st, windup, player, SustainTracker.StopReason.CANCEL, now);
            changed = true;
        }
        if (st.sustains.isChanneling(id)) {
            var cur = st.sustains.active(id);
            stopSustain(st, player, cur != null ? SkillCatalog.get(cur.skillId()) : null, SustainTracker.StopReason.CANCEL, now);
            return;
        }
        if (changed) {
            EngineHudSync.syncHud(st, player, "");
        }
    }

    private static void launchReadyHold(
            EngineServerState st, ServerPlayer player, SkillSpec spec,
            double chargeRatio, long vfxId, long now
    ) {
        if (st.status.isStunned(player.getUUID(), now)) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.stunned", 0L);
            return;
        }
        if (st.status.isSilenced(player.getUUID(), now)) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.silenced", 0L);
            return;
        }
        int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, 0, now);
        long cdRem = st.skillCharges.castCooldownRemainingTicks(
                player.getUUID(), spec.id(), spec.maxCharges(), cdTicks, now);
        if (cdRem > 0L) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.cooldown", cdRem);
            return;
        }
        String limitError = capacityRejection(st, player.getUUID(), spec);
        if (limitError != null) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.syncHud(st, player, limitError);
            return;
        }
        double cost = EngineExprSupport.evalEnergyCost(st, spec, player, 0, now);
        if (!st.energy.trySpend(player.getUUID(), cost, now)) {
            VfxServerRuntime.stop(vfxId);
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return;
        }
        applyControlLock(st, player, spec.castPhase(), now);
        if (!StageRunner.launch(st, player, spec, chargeRatio, vfxId, now)) {
            VfxServerRuntime.stop(vfxId);
            st.energy.refund(player.getUUID(), cost, now);
            clearControlLock(st, player);
            EngineHudSync.syncHud(st, player, "");
            return;
        }
        SkillPoseSync.sendActive(st, player, spec, 0L);
        st.skillCharges.tryConsumeCharge(player.getUUID(), spec.id(), spec.maxCharges(), cdTicks, now);
        EngineHudSync.syncHud(st, player, "");
    }

    static String preflightRejection(EngineServerState st, UUID casterUuid, SkillSpec spec, long now) {
        return preflightRejection(st, casterUuid, resolvePlayer(null, st, casterUuid), spec, now);
    }

    static String preflightRejection(EngineServerState st, ServerPlayer player, SkillSpec spec, long now) {
        return preflightRejection(st, player.getUUID(), player, spec, now);
    }

    private static String preflightRejection(
            EngineServerState st, UUID casterUuid, ServerPlayer player, SkillSpec spec, long now
    ) {
        if (st.status.isStunned(casterUuid, now)) {
            return "skill.runrender.feedback.stunned";
        }
        if (st.status.isSilenced(casterUuid, now)) {
            return "skill.runrender.feedback.silenced";
        }
        int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, 0, now);
        if (st.skillCharges.castCooldownRemainingTicks(
                casterUuid, spec.id(), spec.maxCharges(), cdTicks, now) > 0L) {
            return "skill.runrender.feedback.cooldown";
        }
        double energyNeed = EngineExprSupport.evalEnergyCost(st, spec, player, 0, now);
        if (st.energy.current(casterUuid, now) + 1.0e-6 < energyNeed) {
            return "skill.runrender.feedback.no_energy";
        }
        return capacityRejection(st, casterUuid, spec);
    }

    static String capacityRejection(EngineServerState st, UUID casterUuid, SkillSpec spec) {
        return StageRunner.capacityRejection(st, casterUuid, spec);
    }

    private static boolean executeRecast(
            EngineServerState st, ServerPlayer player, SkillSpec spec,
            long activeId, RecastSpec rSpec, long now
    ) {
        if (st.status.isStunned(player.getUUID(), now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.stunned", 0L);
            return false;
        }
        if (st.status.isSilenced(player.getUUID(), now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.silenced", 0L);
            return false;
        }
        double recastCost = EngineExprSupport.evalRecastEnergyCost(st, spec, rSpec, player, now);
        if (recastCost > 0.0 && !st.energy.trySpend(player.getUUID(), recastCost, now)) {
            EngineHudSync.notifyRejection(st, player, "skill.runrender.feedback.no_energy", 0L);
            return false;
        }
        // Reserve the old window only after all ordinary rejections. A successful stage
        // transition can arm another window with the same activeId during dispatch.
        if (rSpec.endOnRecast()) st.recasts.disarmIfId(player.getUUID(), spec.id(), activeId);
        if (!StageRunner.executeRecast(st, player, spec, activeId, rSpec, now)) {
            // Invalid/stale stage: release the reservation, not the next cast's recast window.
            if (recastCost > 0.0) st.energy.refund(player.getUUID(), recastCost, now);
            st.recasts.disarmIfId(player.getUUID(), spec.id(), activeId);
            EngineHudSync.syncHud(st, player, "");
            return false;
        }
        EngineHudSync.syncHud(st, player, "");
        return true;
    }

    static void stepControlLocks(MinecraftServer server, EngineServerState st, long now) {
        if (st.controlLocks.isEmpty()) return;
        st.lockPruneScratch.clear();
        for (var e : st.controlLocks.entrySet()) {
            if (e.getValue().isExpired(now)) {
                st.lockPruneScratch.add(e.getKey());
            }
        }
        for (int i = 0; i < st.lockPruneScratch.size(); i++) {
            UUID uid = st.lockPruneScratch.get(i);
            st.controlLocks.remove(uid);
            ServerPlayer player = resolvePlayer(server, st, uid);
            if (player != null) {
                removeLockMoveModifier(player);
                EngineHudSync.syncHud(st, player, "");
            }
        }
    }

    static void stepWindups(MinecraftServer server, EngineServerState st, long now) {
        if (st.pendingWindups.isEmpty()) return;
        st.windupReadyScratch.clear();
        for (var windup : st.pendingWindups.values()) {
            if (now >= windup.releaseTick()) {
                st.windupReadyScratch.add(windup);
            }
        }
        for (int i = 0; i < st.windupReadyScratch.size(); i++) {
            var w = st.windupReadyScratch.get(i);
            if (st.pendingWindups.get(w.casterUuid()) != w) continue;
            ServerPlayer player = resolvePlayer(server, st, w.casterUuid());
            if (w.sustainSessionId() > 0L) {
                var sustain = st.sustains.active(w.casterUuid());
                if (sustain == null || sustain.sessionId() != w.sustainSessionId() || !sustain.isPreparing()) {
                    // A queued windup can never launch on behalf of a replaced or stopped session.
                    discardWindup(st, w, player, now);
                    continue;
                }
            }
            if (player == null || player.level() != w.level() || !EngineHudSync.canCast(player)) {
                if (w.sustainSessionId() > 0L) {
                    stopSustain(st, w.casterUuid(), player, w.spec(), SustainTracker.StopReason.DISCONNECTED, now);
                } else {
                    discardWindup(st, w, player, now);
                    if (player != null) EngineHudSync.syncHud(st, player, "");
                }
                continue;
            }
            if (st.status.isStunned(w.casterUuid(), now) || st.status.isSilenced(w.casterUuid(), now)) {
                if (w.sustainSessionId() > 0L) {
                    stopSustain(st, w.casterUuid(), player, w.spec(), SustainTracker.StopReason.INTERRUPTED, now);
                } else {
                    discardWindup(st, w, player, now);
                    EngineHudSync.syncHud(st, player, "");
                }
                continue;
            }
            if (w.sustainSessionId() > 0L && !st.sustains.activate(w.casterUuid(), w.sustainSessionId(), now)) {
                discardWindup(st, w, player, now);
                continue;
            }
            st.pendingWindups.remove(w.casterUuid());
            // Restore tracing only for the exact windup created by the traced command.
            CastTrace trace = st.tracedWindup == w ? st.trace : null;
            if (trace != null) {
                st.tracedWindup = null;
                trace.dispatching = trace.open();
            }
            boolean dispatched;
            try {
                dispatched = finishStageDispatch(st, player, w.spec(), w.stageIndex(), w.chargeRatio(), -1L, w.energySpent(),
                        w.isComboStep(), w.comboStepIndex(), w.sustainSessionId(), now, w);
            } finally {
                if (trace != null) trace.dispatching = false;
            }
            if (!dispatched) {
                SkillPoseSync.cancelWindup(st, player, w);
            } else {
                SkillPoseSync.finishWindup(st, player, w);
            }
        }
    }

    static void stepCombos(MinecraftServer server, EngineServerState st, long now) {
        st.combos.tick(now, st.expiredCombosScratch, st.pendingWindups.isEmpty() ? null : combo -> {
            var pending = st.pendingWindups.get(combo.casterUuid());
            return pending != null && pending.isComboStep() && pending.spec().id().equals(combo.skillId())
                    && pending.comboStepIndex() == combo.nextStepFor(pending.spec().comboChain())
                    && pending.releaseTick() - pending.spec().castPhase().windupTicks() < combo.windowExpiresTick();
        });
        if (st.expiredCombosScratch.isEmpty()) return;
        for (int i = 0; i < st.expiredCombosScratch.size(); i++) {
            var exp = st.expiredCombosScratch.get(i);
            ServerPlayer player = resolvePlayer(server, st, exp.casterUuid());
            settleAbandonedCombo(st, player, exp, now);
            if (player != null) EngineHudSync.syncHud(st, player, "");
        }
    }

    static void stepSustains(MinecraftServer server, EngineServerState st, long now) {
        st.sustains.stepTick(now, st.energy, st.status, st.sustainStoppedScratch, st.sustainRepeatsScratch);
        for (int i = 0; i < st.sustainStoppedScratch.size(); i++) {
            var stop = st.sustainStoppedScratch.get(i);
            ServerPlayer player = resolvePlayer(server, st, stop.casterUuid());
            settleSustainStop(st, stop, player, SkillCatalog.get(stop.skillId()), now);
            if (player != null) {
                String fb = switch (stop.reason()) {
                    case NO_ENERGY -> "skill.runrender.feedback.no_energy";
                    case INTERRUPTED -> "skill.runrender.feedback.interrupted";
                    default -> "";
                };
                if (!fb.isEmpty()) {
                    EngineHudSync.notifyRejection(st, player, fb, 0L);
                } else {
                    EngineHudSync.syncHud(st, player, "");
                }
            }
        }
        for (int i = 0; i < st.sustainRepeatsScratch.size(); i++) {
            var rep = st.sustainRepeatsScratch.get(i);
            if (!ownsActiveSustain(st, rep.casterUuid(), rep.sessionId())) continue;
            ServerPlayer player = resolvePlayer(server, st, rep.casterUuid());
            SkillSpec spec = SkillCatalog.get(rep.skillId());
            if (player == null || spec == null || !EngineHudSync.canCast(player)) {
                stopSustain(st, rep.casterUuid(), player, spec, SustainTracker.StopReason.DISCONNECTED, now);
                continue;
            }
            StageRunner.launchStage(st, player, spec, 0, 1.0, -1L, rep.sessionId(), false, now);
        }
    }

    static void stepBufferedPresses(MinecraftServer server, EngineServerState st, long now) {
        if (st.bufferedPresses.isEmpty()) return;
        st.bufferCheckScratch.clear();
        st.bufferCheckScratch.addAll(st.bufferedPresses.values());
        for (int i = 0; i < st.bufferCheckScratch.size(); i++) {
            var buf = st.bufferCheckScratch.get(i);
            if (now > buf.expiresTick()) {
                st.bufferedPresses.remove(buf.playerUuid(), buf);
                continue;
            }
            ServerPlayer player = resolvePlayer(server, st, buf.playerUuid());
            if (player == null || !EngineHudSync.canCast(player)) {
                st.bufferedPresses.remove(buf.playerUuid(), buf);
                continue;
            }
            if (!EngineHudSync.getSelectedSkillId(st, buf.playerUuid()).equals(buf.skillId())) {
                st.bufferedPresses.remove(buf.playerUuid(), buf);
                continue;
            }
            SkillSpec spec = SkillCatalog.get(buf.skillId());
            if (spec == null) {
                st.bufferedPresses.remove(buf.playerUuid(), buf);
                continue;
            }
            PressOutcome out = handlePress(st, player, spec, buf.correlationId(), false);
            if (out != PressOutcome.WAITING_TEMPORAL) {
                st.bufferedPresses.remove(buf.playerUuid(), buf);
            }
        }
    }

    // A skill may keep its ID but switch to a mode that no longer consumes charge RELEASE.
    private static SkillSpec reconcileHeldCharge(EngineServerState st, ChargeSessionManager.HeldCharge hold) {
        SkillSpec spec = SkillCatalog.get(hold.skillId());
        if (spec != null && spec.charge().requiresHold()) return spec;
        st.charges.forceClearHold(hold.caster());
        VfxServerRuntime.stop(hold.vfxInstanceId());
        return null;
    }

    static void stepHeldCharges(MinecraftServer server, EngineServerState st) {
        for (ChargeSessionManager.HeldCharge hold : st.charges.allHeld()) {
            try {
                ServerPlayer player = resolvePlayer(server, st, hold.caster());
                if (player == null || !EngineHudSync.canCast(player)) {
                    st.charges.forceClearHold(hold.caster());
                    VfxServerRuntime.stop(hold.vfxInstanceId());
                    continue;
                }
                SkillSpec spec = reconcileHeldCharge(st, hold);
                if (spec == null) continue;
                int held = (int) Math.max(0L, player.level().getGameTime() - hold.pressTick());
                if (spec.charge().autoReleaseAtMax() && held >= spec.charge().maxTicks()) {
                    var rel = st.charges.release(player.getUUID(), spec.id(), spec,
                            player.level().getGameTime(), hold.correlationId());
                    if (rel.accepted()) {
                        launchReadyHold(st, player, spec, rel.chargeRatio(), rel.vfxInstanceId(), player.level().getGameTime());
                    }
                } else {
                    EngineHudSync.syncHud(st, player, "");
                }
            } catch (RuntimeException ex) {
                LOGGER.error("Dropping faulted held charge {} for {}", hold.skillId(), hold.caster(), ex);
                st.charges.forceClearHold(hold.caster());
                VfxServerRuntime.stop(hold.vfxInstanceId());
            }
        }
    }

    static void stopSustain(
            EngineServerState st, ServerPlayer player, SkillSpec spec,
            SustainTracker.StopReason reason, long now
    ) {
        if (player == null) return;
        stopSustain(st, player.getUUID(), player, spec, reason, now);
    }

    static void stopSustain(
            EngineServerState st, UUID playerUuid, ServerPlayer player, SkillSpec spec,
            SustainTracker.StopReason reason, long now
    ) {
        var stop = st.sustains.stop(playerUuid, reason);
        if (stop == null) return;
        SkillSpec resolved = spec != null && spec.id().equals(stop.skillId()) ? spec : SkillCatalog.get(stop.skillId());
        ServerPlayer livePlayer = player != null ? player : resolvePlayer(null, st, playerUuid);
        settleSustainStop(st, stop, livePlayer, resolved, now);
        if (player != null) EngineHudSync.syncHud(st, player, "");
    }

    private static boolean ownsActiveSustain(EngineServerState st, UUID id, long sessionId) {
        var sustain = st.sustains.active(id);
        return sustain != null && sustain.sessionId() == sessionId && !sustain.isPreparing();
    }

    private static void discardWindup(EngineServerState st, EngineServerState.PendingWindup windup,
                                      ServerPlayer player, long now) {
        UUID id = windup.casterUuid();
        if (!st.pendingWindups.remove(id, windup)) return;
        st.energy.refund(id, windup.energySpent(), now);
        SkillPoseSync.cancelWindup(st, player, windup);
        if (player != null) clearControlLock(st, player);
        else st.controlLocks.remove(id);
    }

    private static void settleSustainStop(EngineServerState st, SustainTracker.StopEvent stop,
                                          ServerPlayer player, SkillSpec spec, long now) {
        UUID id = stop.casterUuid();
        var pending = st.pendingWindups.get(id);
        boolean interrupted = stop.reason() == SustainTracker.StopReason.INTERRUPTED
                || stop.reason() == SustainTracker.StopReason.CANCEL;
        SkillPoseSync.stopSustain(st, id, player, stop.sessionId(), interrupted);
        if (pending != null && pending.sustainSessionId() == stop.sessionId()) {
            discardWindup(st, pending, player, now);
        }
        if (!stop.wasPreparing()) {
            StageRunner.stopSustainedStages(st, id, stop.sessionId());
            if (spec != null) {
                int cdTicks = EngineExprSupport.evalCooldownTicks(st, spec, player, 0, now);
                st.skillCharges.tryConsumeCharge(id, spec.id(), spec.maxCharges(), cdTicks, now);
            }
        }
    }

    private static void cancelPendingWindup(EngineServerState st, EngineServerState.PendingWindup windup,
                                            ServerPlayer player, SustainTracker.StopReason reason, long now) {
        var sustain = st.sustains.active(windup.casterUuid());
        if (windup.sustainSessionId() > 0L && sustain != null && sustain.sessionId() == windup.sustainSessionId()) {
            var stop = st.sustains.stop(windup.casterUuid(), reason);
            settleSustainStop(st, stop, player, windup.spec(), now);
        } else {
            discardWindup(st, windup, player, now);
        }
    }

    static void cancelWindupOnSwitch(EngineServerState st, ServerPlayer player) {
        if (player == null) return;
        var w = st.pendingWindups.get(player.getUUID());
        if (w != null && w.cancelable()) {
            cancelPendingWindup(st, w, player, SustainTracker.StopReason.SWITCHED_SKILL, player.level().getGameTime());
        }
    }

    static void cancelWindupOnCc(EngineServerState st, ServerPlayer player) {
        if (player == null) return;
        var w = st.pendingWindups.get(player.getUUID());
        if (w != null) {
            cancelPendingWindup(st, w, player, SustainTracker.StopReason.INTERRUPTED, player.level().getGameTime());
        }
    }

    static void stopChannelOnSwitch(EngineServerState st, ServerPlayer player, long now) {
        if (player == null) return;
        if (st.sustains.isChanneling(player.getUUID())) {
            var cur = st.sustains.active(player.getUUID());
            stopSustain(st, player, cur != null ? SkillCatalog.get(cur.skillId()) : null,
                    SustainTracker.StopReason.SWITCHED_SKILL, now);
        }
    }

    static void clearPlayerCastState(EngineServerState st, ServerPlayer player, long now) {
        if (player == null) return;
        UUID id = player.getUUID();
        st.bufferedPresses.remove(id);
        stopSustain(st, id, player, null, SustainTracker.StopReason.DISCONNECTED, now);
        var windup = st.pendingWindups.get(id);
        if (windup != null) discardWindup(st, windup, player, now);
        if (st.trace != null && st.trace.owner.equals(id)) st.clearTrace();
        st.combos.clearPlayer(id);
        st.skillPoses.remove(id);
        clearControlLock(st, player);
    }

    static void onCatalogReloaded(MinecraftServer server, EngineServerState st, long now) {
        // Reconcile every active hold before any HUD sync, not just players in the online list.
        for (var hold : st.charges.allHeld()) reconcileHeldCharge(st, hold);
        st.bufferedPresses.clear();
        st.combos.clearMissingSkills(id -> SkillCatalog.get(id) != null);
        if (!st.sustains.activeTargetIds().isEmpty()) {
            st.lockPruneScratch.clear();
            st.lockPruneScratch.addAll(st.sustains.activeTargetIds());
            for (int i = 0; i < st.lockPruneScratch.size(); i++) {
                UUID uid = st.lockPruneScratch.get(i);
                stopSustain(st, uid, resolvePlayer(server, st, uid), null, SustainTracker.StopReason.CANCEL, now);
            }
            st.lockPruneScratch.clear();
        }
        st.sustains.clearAll();
        // Prepared sustains were settled above. Discard the remaining reservations exactly once.
        for (var windup : List.copyOf(st.pendingWindups.values())) {
            discardWindup(st, windup, resolvePlayer(server, st, windup.casterUuid()), now);
        }
    }

    private static void applyControlLock(EngineServerState st, ServerPlayer player, CastPhaseSpec phase, long now) {
        if (player == null || phase == null || phase.lockMask() == 0 || phase.totalLockTicks() <= 0) return;
        int dur = phase.totalLockTicks();
        st.controlLocks.put(player.getUUID(), new EngineServerState.ControlLockState(
                phase.lockMask(), now, now + dur, dur));
        if (phase.lockMove()) {
            AttributeInstance moveAttr = player.getAttribute(Attributes.MOVEMENT_SPEED);
            if (moveAttr != null) {
                moveAttr.addOrUpdateTransientModifier(new AttributeModifier(
                        CAST_LOCK_MOVE_MODIFIER_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        } else {
            // The new lock replaces the previous mask and expiry, not just its HUD state.
            removeLockMoveModifier(player);
        }
    }

    static void clearControlLock(EngineServerState st, ServerPlayer player) {
        if (player == null) return;
        if (st.controlLocks.remove(player.getUUID()) != null) {
            removeLockMoveModifier(player);
        }
    }

    private static void removeLockMoveModifier(ServerPlayer player) {
        AttributeInstance moveAttr = player.getAttribute(Attributes.MOVEMENT_SPEED);
        if (moveAttr != null) {
            moveAttr.removeModifier(CAST_LOCK_MOVE_MODIFIER_ID);
        }
    }

    private static void settleAbandonedCombo(
            EngineServerState st, ServerPlayer player, ComboChainTracker.ExpiredCombo exp, long now
    ) {
        if (exp == null) return;
        SkillSpec oldSpec = SkillCatalog.get(exp.skillId());
        if (oldSpec != null) {
            int cdTicks = EngineExprSupport.evalCooldownTicks(st, oldSpec, player, 0, now);
            st.skillCharges.tryConsumeCharge(exp.casterUuid(), oldSpec.id(), oldSpec.maxCharges(), cdTicks, now);
        }
    }

    private static void bufferPress(EngineServerState st, UUID playerUuid, String skillId, int correlationId, long now) {
        int win = bufferWindowTicks();
        if (win > 0) {
            st.bufferedPresses.put(playerUuid, new EngineServerState.BufferedPress(playerUuid, skillId, correlationId, now + win));
        }
    }

    private static void rememberPlayer(EngineServerState st, ServerPlayer player) {
        if (st != null && player != null) {
            st.knownPlayers.put(player.getUUID(), new WeakReference<>(player));
        }
    }

    private static ServerPlayer resolvePlayer(MinecraftServer server, EngineServerState st, UUID uuid) {
        ServerPlayer live = server != null ? server.getPlayerList().getPlayer(uuid) : null;
        if (live != null) return live;
        if (st == null) return null;
        var ref = st.knownPlayers.get(uuid);
        ServerPlayer cached = ref != null ? ref.get() : null;
        return cached != null && !cached.isRemoved() ? cached : null;
    }

    private static int bufferWindowTicks() {
        return SkillCatalog.config().inputBufferTicks();
    }
}
