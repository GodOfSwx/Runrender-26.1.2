package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable server runtime state for a single active multi-stage skill execution.
 */
final class StageInstance {
    static final int MAX_STAGE_TRANSITIONS_PER_TICK = 8;

    final long activeId;
    final ServerLevel level;
    final UUID initialCasterUuid;
    UUID casterUuid;
    WeakReference<Entity> casterRef;
    final SkillSpec spec;
    final double chargeRatio;
    final long launchTick;
    long vfxInstanceId;

    int emittedClones;
    long lastCloneAttemptTick = Long.MIN_VALUE;
    StageContext context;
    UUID stepTriggerTargetUuid;

    int stageIndex;
    private int interactionViewIndex = -1;
    private Set<String> interactionTags;
    private List<StageInteractionSpec> interactionRules;
    int comboStepIndex;
    double resolvedDetectorRadius;
    long stageStartTick;
    long transitionTick = Long.MIN_VALUE;
    int transitionsThisTick;

    double phaseAngleDeg;
    double posX, posY, posZ;
    double prevPosX, prevPosY, prevPosZ;
    double velX, velY, velZ;
    double dirX, dirY, dirZ;
    double travelled;

    double orbitBaseAngleDeg;
    double orbitCenterX, orbitCenterY, orbitCenterZ;
    UUID castLockedTargetUuid;
    UUID orbitAnchorUuid;
    boolean orbitAnchorLost;

    int reflectionCount;
    boolean pendingCancel;
    boolean vfxServerWorldDriven;
    long sustainSessionId;
    dev.runrender.engine.model.StageTransitions.Target pendingInteractionTransition;

    ProjectileKinematics straightKinematics;
    final ProjectileKinematics.ProbeHit probeHit = new ProjectileKinematics.ProbeHit();

    double arcOriginX, arcOriginY, arcOriginZ;
    double arcTargetX, arcTargetY, arcTargetZ;
    double arcLength, arcProgress;

    NormalWallFrame wallFrame;
    UUID tetheredTargetUuid;

    SkillArchetypeMath.PulseCadence cadence;
    ThreeBeatEnvelope envelope;
    long endTick;

    StageInstance(
            long activeId,
            ServerLevel level,
            Entity caster,
            SkillSpec spec,
            double chargeRatio,
            long launchTick,
            long vfxInstanceId
    ) {
        this.activeId = activeId;
        this.level = level;
        this.initialCasterUuid = caster != null ? caster.getUUID() : null;
        this.casterUuid = this.initialCasterUuid;
        this.casterRef = caster != null ? new WeakReference<>(caster) : null;
        this.spec = spec;
        this.chargeRatio = chargeRatio;
        this.launchTick = launchTick;
        this.stageStartTick = launchTick;
        this.vfxInstanceId = vfxInstanceId;
        this.context = StageContext.root(UUID.randomUUID(), chargeRatio, launchTick);
    }

    /** Fork only after movement and interactions settle; never run initStage or replay cast effects. */
    StageInstance(StageInstance from, long newId, Entity currentOwner) {
        this.activeId = newId;
        this.level = from.level;
        this.initialCasterUuid = from.initialCasterUuid;
        this.casterUuid = from.casterUuid;
        this.casterRef = new WeakReference<>(currentOwner);
        this.spec = from.spec;
        this.chargeRatio = from.chargeRatio;
        this.launchTick = from.launchTick;
        this.stageStartTick = from.stageStartTick;
        this.endTick = from.endTick;
        this.vfxInstanceId = -1L;
        this.context = from.context.forClone();
        this.stageIndex = from.stageIndex;
        this.comboStepIndex = from.comboStepIndex;
        this.resolvedDetectorRadius = from.resolvedDetectorRadius;
        this.phaseAngleDeg = from.phaseAngleDeg;
        this.castLockedTargetUuid = from.castLockedTargetUuid;
        this.orbitBaseAngleDeg = from.orbitBaseAngleDeg;
        this.orbitCenterX = from.orbitCenterX;
        this.orbitCenterY = from.orbitCenterY;
        this.orbitCenterZ = from.orbitCenterZ;
        this.orbitAnchorUuid = from.orbitAnchorUuid;
        this.orbitAnchorLost = from.orbitAnchorLost;
        this.posX = from.posX; this.posY = from.posY; this.posZ = from.posZ;
        capturePrevPos(); // no collision sweep over the parent's already-travelled segment
        this.velX = from.velX; this.velY = from.velY; this.velZ = from.velZ;
        this.dirX = from.dirX; this.dirY = from.dirY; this.dirZ = from.dirZ;
        this.travelled = from.travelled;
        this.sustainSessionId = from.sustainSessionId;
        this.reflectionCount = from.reflectionCount;
        this.vfxServerWorldDriven = from.vfxServerWorldDriven;
        this.straightKinematics = from.straightKinematics == null ? null : from.straightKinematics.fork();
        this.arcOriginX = from.arcOriginX; this.arcOriginY = from.arcOriginY; this.arcOriginZ = from.arcOriginZ;
        this.arcTargetX = from.arcTargetX; this.arcTargetY = from.arcTargetY; this.arcTargetZ = from.arcTargetZ;
        this.arcLength = from.arcLength; this.arcProgress = from.arcProgress;
        this.cadence = from.cadence == null ? null : from.cadence.fork();
        this.envelope = from.envelope; // immutable
    }

    double flightDistance() {
        return straightKinematics == null ? travelled : straightKinematics.travelled();
    }

    boolean killedInStep;
    double killPosX;
    double killPosY;
    double killPosZ;

    void resetStepOutcome() {
        killedInStep = false;
        stepTriggerTargetUuid = null;
    }

    void recordTouchTarget(UUID targetUuid) {
        if (targetUuid != null && stepTriggerTargetUuid == null) {
            stepTriggerTargetUuid = targetUuid;
        }
    }

    void recordKill(double x, double y, double z, UUID targetUuid) {
        killedInStep = true;
        killPosX = x;
        killPosY = y;
        killPosZ = z;
        if (targetUuid != null) {
            stepTriggerTargetUuid = targetUuid;
        }
    }

    void recordKill(double x, double y, double z) {
        recordKill(x, y, z, null);
    }

    boolean consumeKillAnchor() {
        if (!killedInStep) return false;
        posX = killPosX;
        posY = killPosY;
        posZ = killPosZ;
        killedInStep = false;
        return true;
    }

    SkillStageSpec stage() {
        return spec.stages().get(stageIndex);
    }

    // The final spec owns an immutable stage list. Rebuild merged defaults only on
    // first contact, including after a same-ID transition or in a fresh clone.
    private void prepareInteractionViews() {
        if (interactionViewIndex == stageIndex) return;
        var current = stage();
        interactionTags = current.effectiveTags();
        interactionRules = current.effectiveInteractions();
        interactionViewIndex = stageIndex;
    }

    Set<String> interactionTags() {
        prepareInteractionViews();
        return interactionTags;
    }

    List<StageInteractionSpec> interactionRules() {
        prepareInteractionViews();
        return interactionRules;
    }

    void capturePrevPos() {
        prevPosX = posX;
        prevPosY = posY;
        prevPosZ = posZ;
    }

    double scaledDetectorRadius() {
        return resolvedDetectorRadius * context.radiusMultiplier();
    }

    boolean tryConsumeTransitionBudget(long now, Logger logger) {
        if (transitionTick != now) {
            transitionTick = now;
            transitionsThisTick = 0;
        }
        if (transitionsThisTick >= MAX_STAGE_TRANSITIONS_PER_TICK) {
            logger.warn("Blocked stage transition cycle on skill '{}' activeId={} at stage '{}' (max {} per tick)",
                    spec.id(), activeId, stage().id(), MAX_STAGE_TRANSITIONS_PER_TICK);
            return false;
        }
        transitionsThisTick++;
        return true;
    }
}
