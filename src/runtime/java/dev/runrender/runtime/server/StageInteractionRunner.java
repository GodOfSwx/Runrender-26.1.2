package dev.runrender.runtime.server;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.StageTransitions;
import dev.runrender.engine.rules.StageInteractionResolver;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;

/**
 * Evaluates and applies declarative stage-to-stage interactions ({@link StageInteractionSpec}),
 * including generalized barrier blocking, projectile reflection/redirection, context amplification,
 * and cross-stage transitions with deferred lifecycle application.
 */
final class StageInteractionRunner {
    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private StageInteractionRunner() {}

    static boolean checkIncomingTerminalInteraction(EngineServerState st, StageInstance moving, long now) {
        int count = st.activeStages.size();
        if (count < 2 || moving.pendingCancel) return false;
        List<StageInteractionSpec> rulesMoving = moving.stage().effectiveInteractions();
        for (int i = 0; i < count; i++) {
            StageInstance other = st.activeStages.get(i);
            if (other == moving || other.pendingCancel || other.level != moving.level) continue;
            if (other.envelope != null && !other.envelope.isGameplayActive(now - other.stageStartTick)) continue;
            List<StageInteractionSpec> rulesOther = other.stage().effectiveInteractions();
            if (rulesMoving.isEmpty() && rulesOther.isEmpty()) continue;
            if (!st.stageInteractions.canInteract(moving.activeId, other.activeId, now)) continue;
            if (!intersectsStages(moving, other, st.vecScratch)) continue;

            boolean allied = areCastersAllied(moving, other);
            StageInteractionResolver.resolvePairWinners(
                    moving.activeId, moving.casterUuid, moving.stage().effectiveTags(), rulesMoving,
                    other.activeId, other.casterUuid, other.stage().effectiveTags(), rulesOther,
                    allied, st.stageMatchScratch);
            if (st.stageMatchScratch.isEmpty()) continue;

            int maxRetrigger = 0;
            boolean diverted = false;
            for (int k = 0; k < st.stageMatchScratch.size(); k++) {
                var match = st.stageMatchScratch.get(k);
                maxRetrigger = Math.max(maxRetrigger, match.rule().retriggerTicks());
                if (applyMatchedRule(st, moving, other, match, now) == moving) diverted = true;
            }
            st.stageInteractions.recordInteraction(moving.activeId, other.activeId, maxRetrigger, now);
            if (diverted || moving.pendingCancel) return true;
        }
        return false;
    }

    static void resolveStepInteractions(MinecraftServer server, EngineServerState st, long now, Logger logger) {
        int count = st.activeStages.size();
        if (count == 0) return;
        if (count == 1) {
            // The exiting mover may have queued an action on its last partner.
            StageInstance last = st.activeStages.getFirst();
            if (!last.pendingCancel && last.pendingInteractionTransition == null) return;
        }

        StagePairIndex pairs = st.stagePairIndex;
        pairs.begin(count);
        for (int i = count - 1; i >= 0; i--) {
            StageInstance stage = st.activeStages.get(i);
            pairs.add(i, stage.level, stage.stage().hasEffectiveInteractions());
        }
        pairs.finish();

        for (int i = 0; i < count; i++) {
            StageInstance a = st.activeStages.get(i);
            if (a.pendingCancel) continue;
            if (a.envelope != null && !a.envelope.isGameplayActive(now - a.stageStartTick)) continue;
            List<StageInteractionSpec> rulesA = a.stage().effectiveInteractions();
            boolean anyPartner = !rulesA.isEmpty();
            for (int j = pairs.next(i, anyPartner); j >= 0; j = pairs.next(j, anyPartner)) {
                StageInstance b = st.activeStages.get(j);
                if (b.pendingCancel) continue;
                if (b.envelope != null && !b.envelope.isGameplayActive(now - b.stageStartTick)) continue;
                List<StageInteractionSpec> rulesB = b.stage().effectiveInteractions();
                if (!st.stageInteractions.canInteract(a.activeId, b.activeId, now)) continue;
                if (!intersectsStages(a, b, st.vecScratch)) continue;

                boolean allied = areCastersAllied(a, b);
                StageInteractionResolver.resolvePairWinners(
                        a.activeId, a.casterUuid, a.stage().effectiveTags(), rulesA,
                        b.activeId, b.casterUuid, b.stage().effectiveTags(), rulesB,
                        allied, st.stageMatchScratch);
                if (st.stageMatchScratch.isEmpty()) continue;

                int maxRetrigger = 0;
                for (int k = 0; k < st.stageMatchScratch.size(); k++) {
                    var match = st.stageMatchScratch.get(k);
                    maxRetrigger = Math.max(maxRetrigger, match.rule().retriggerTicks());
                    applyMatchedRule(st, a, b, match, now);
                }
                st.stageInteractions.recordInteraction(a.activeId, b.activeId, maxRetrigger, now);
                if (a.pendingCancel) break;
            }
        }

        st.beginStagePairBatch();
        try {
            applyDeferredInteractions(st, now);
        } finally {
            st.endStagePairBatch();
        }
    }

    private static void applyDeferredInteractions(EngineServerState st, long now) {
        for (int i = st.activeStages.size() - 1; i >= 0; i--) {
            if (i >= st.activeStages.size()) {
                i = st.activeStages.size() - 1;
                if (i < 0) break;
            }
            StageInstance inst = st.activeStages.get(i);
            if (inst.pendingCancel) {
                StageRunner.removeSameElement(st.activeStages, i, inst);
                st.retireStagePairs(inst.activeId);
                st.recasts.disarmIfId(inst.casterUuid, inst.spec.id(), inst.activeId);
                VfxServerRuntime.stop(inst.vfxInstanceId);
                continue;
            }
            if (inst.pendingInteractionTransition != null && inst.pendingInteractionTransition.isPresent()) {
                StageTransitions.Target tr = inst.pendingInteractionTransition;
                inst.pendingInteractionTransition = null;
                Entity caster = CombatResolver.resolveCasterEntity(inst.level, inst.casterUuid, inst.casterRef);
                StageRunner.switchToStage(st, inst, caster, tr, now);
            }
        }
    }

    static boolean areCastersAllied(StageInstance a, StageInstance b) {
        if (a.casterUuid == null || b.casterUuid == null) return false;
        if (a.casterUuid.equals(b.casterUuid)) return true;
        Entity ca = CombatResolver.resolveCasterEntity(a.level, a.casterUuid, a.casterRef);
        Entity cb = CombatResolver.resolveCasterEntity(b.level, b.casterUuid, b.casterRef);
        return ca != null && cb != null && ca.isAlliedTo(cb);
    }

    /** Returns the stage whose terminal event was diverted, or null for non-diverting actions. */
    private static StageInstance applyMatchedRule(
            EngineServerState st,
            StageInstance a,
            StageInstance b,
            StageInteractionResolver.MatchedInteraction match,
            long now
    ) {
        StageInteractionSpec rule = match.rule();
        boolean ownerIsA = match.ruleOwnerStageId() == a.activeId;
        StageInstance owner = ownerIsA ? a : b;
        StageInstance other = ownerIsA ? b : a;
        StageInstance target = rule.targetSide() == StageInteractionSpec.TargetSide.SELF_STAGE ? owner : other;
        StageInstance partner = target == owner ? other : owner;

        spawnRuleCue(st, owner, target, rule);

        switch (rule.action()) {
            case CANCEL -> {
                target.pendingCancel = true;
                return target;
            }
            case REFLECT, REDIRECT -> {
                applyReflectOrRedirect(st, target, partner, rule, now);
                return target; // The reflection limit cancels the same target instead.
            }
            case AMPLIFY -> {
                double prevSpeed = target.context.speedMultiplier();
                target.context = target.context.withMultiplied(
                        rule.damageMultiplier(), rule.speedMultiplier(), rule.radiusMultiplier());
                double nextSpeed = target.context.speedMultiplier();
                if (prevSpeed > 1.0e-6 && Math.abs(nextSpeed - prevSpeed) > 1.0e-5) {
                    double ratio = nextSpeed / prevSpeed;
                    target.velX *= ratio;
                    target.velY *= ratio;
                    target.velZ *= ratio;
                    if (target.vfxInstanceId > 0L) {
                        target.vfxServerWorldDriven = true;
                        Vec3 curPos = new Vec3(target.posX, target.posY, target.posZ);
                        VfxServerRuntime.freezeWorldPosition(target.vfxInstanceId, curPos);
                        VfxServerRuntime.redirectFlight(target.vfxInstanceId, now, 0.0, curPos,
                                new Vec3(target.dirX, target.dirY, target.dirZ));
                    }
                }
                if (target.vfxInstanceId > 0L && Math.abs(rule.radiusMultiplier() - 1.0) > 1.0e-4) {
                    double r = target.scaledDetectorRadius();
                    if (r > 0.0) {
                        VfxServerRuntime.setParam(target.vfxInstanceId, "radius", r);
                        VfxServerRuntime.setParam(target.vfxInstanceId, "diameter", r * 2.0);
                    }
                }
            }
            case TRIGGER_TRANSITION -> {
                String nextId = !rule.nextStage().isBlank()
                        ? rule.nextStage()
                        : target.stage().transitions().onEntityHit().nextStageId();
                if (!nextId.isBlank()) {
                    target.pendingInteractionTransition = new StageTransitions.Target(nextId, "");
                }
            }
        }
        return null;
    }

    private static void applyReflectOrRedirect(
            EngineServerState st, StageInstance target, StageInstance partner, StageInteractionSpec rule, long now
    ) {
        if (target.reflectionCount >= rule.maxReflections()) {
            target.pendingCancel = true;
            return;
        }
        target.reflectionCount++;

        double curDirLen = Math.hypot(Math.hypot(target.dirX, target.dirY), target.dirZ);
        double vx = curDirLen > 1.0e-6 ? target.dirX / curDirLen : 0.0;
        double vy = curDirLen > 1.0e-6 ? target.dirY / curDirLen : 0.0;
        double vz = curDirLen > 1.0e-6 ? target.dirZ / curDirLen : 1.0;

        double nx, ny, nz;
        if (partner.wallFrame != null) {
            double sign = partner.wallFrame.signedNormalOffset(target.prevPosX, target.prevPosZ) >= 0.0 ? 1.0 : -1.0;
            nx = partner.wallFrame.normalX() * sign;
            ny = 0.0;
            nz = partner.wallFrame.normalZ() * sign;
        } else {
            double dx = target.posX - partner.posX;
            double dy = target.posY - partner.posY;
            double dz = target.posZ - partner.posZ;
            double d = Math.hypot(Math.hypot(dx, dy), dz);
            if (d > 1.0e-5) {
                nx = dx / d;
                ny = dy / d;
                nz = dz / d;
            } else {
                nx = -vx;
                ny = -vy;
                nz = -vz;
            }
        }

        double outX, outY, outZ;
        if (rule.action() == StageInteractionSpec.Action.REFLECT) {
            double dot = vx * nx + vy * ny + vz * nz;
            if (dot < 0.0) {
                outX = vx - 2.0 * dot * nx;
                outY = vy - 2.0 * dot * ny;
                outZ = vz - 2.0 * dot * nz;
            } else {
                outX = -vx;
                outY = -vy;
                outZ = -vz;
            }
        } else {
            Entity partnerCaster = CombatResolver.resolveCasterEntity(partner.level, partner.casterUuid, partner.casterRef);
            if (partnerCaster != null) {
                Vec3 look = partnerCaster.getLookAngle();
                outX = look.x;
                outY = look.y;
                outZ = look.z;
            } else {
                outX = vx;
                outY = vy;
                outZ = vz;
            }
            if (Math.abs(rule.redirectConeOffsetDeg()) > 1.0e-4) {
                double rad = Math.toRadians(rule.redirectConeOffsetDeg());
                double cos = Math.cos(rad);
                double sin = Math.sin(rad);
                double rx = outX * cos - outZ * sin;
                double rz = outX * sin + outZ * cos;
                outX = rx;
                outZ = rz;
            }
        }

        double outLen = Math.hypot(Math.hypot(outX, outY), outZ);
        if (outLen <= 1.0e-6) {
            outX = 0.0; outY = 0.0; outZ = 1.0;
        } else {
            outX /= outLen; outY /= outLen; outZ /= outLen;
        }

        // Push slightly outside the intersection surface so the projectile doesn't stay embedded inside the barrier.
        double pushDist = stageRadius(target) + 0.25;
        if (partner.wallFrame != null && partner.stage().motion() instanceof SkillMotionSpec.WallFrame wf) {
            double centerN = (target.posX - partner.wallFrame.centerX()) * partner.wallFrame.normalX()
                    + (target.posZ - partner.wallFrame.centerZ()) * partner.wallFrame.normalZ();
            double sign = partner.wallFrame.signedNormalOffset(target.prevPosX, target.prevPosZ) >= 0.0 ? 1.0 : -1.0;
            double desiredSigned = sign * (wf.halfThickness() + stageRadius(target) + 0.2);
            double shift = desiredSigned - centerN;
            target.posX += partner.wallFrame.normalX() * shift;
            target.posZ += partner.wallFrame.normalZ() * shift;
        } else {
            target.posX += nx * pushDist;
            target.posY += ny * pushDist;
            target.posZ += nz * pushDist;
        }

        target.dirX = outX;
        target.dirY = outY;
        target.dirZ = outZ;
        if (target.straightKinematics != null) {
            target.straightKinematics.redirect(target.posX, target.posY, target.posZ, outX, outY, outZ);
        }
        double speed = Math.hypot(Math.hypot(target.velX, target.velY), target.velZ);
        if (speed > 1.0e-6) {
            target.velX = outX * speed;
            target.velY = outY * speed;
            target.velZ = outZ * speed;
        }
        if (target.stage().motion() instanceof SkillMotionSpec.ArcBezier arc) {
            target.arcOriginX = target.posX;
            target.arcOriginY = target.posY;
            target.arcOriginZ = target.posZ;
            target.arcTargetX = target.posX + outX * arc.maxRange();
            target.arcTargetY = target.posY + outY * arc.maxRange();
            target.arcTargetZ = target.posZ + outZ * arc.maxRange();
            target.arcLength = dev.runrender.engine.rules.BallisticMotionMath.approximateArcLength(
                    target.arcOriginX, target.arcOriginY, target.arcOriginZ,
                    target.arcTargetX, target.arcTargetY, target.arcTargetZ, arc.arcHeight());
            target.arcProgress = 0.0;
        }

        if (rule.transferOwnership() && partner.casterUuid != null) {
            st.recasts.disarmIfId(target.casterUuid, target.spec.id(), target.activeId);
            target.casterUuid = partner.casterUuid;
            Entity newCaster = CombatResolver.resolveCasterEntity(partner.level, partner.casterUuid, partner.casterRef);
            target.casterRef = newCaster != null ? new WeakReference<>(newCaster) : partner.casterRef;
        }

        if (target.vfxInstanceId > 0L) {
            target.vfxServerWorldDriven = true;
            Vec3 newPos = new Vec3(target.posX, target.posY, target.posZ);
            VfxServerRuntime.freezeWorldPosition(target.vfxInstanceId, newPos);
            VfxServerRuntime.redirectFlight(target.vfxInstanceId, now, 0.0, newPos, new Vec3(outX, outY, outZ));
        }
    }

    private static void spawnRuleCue(
            EngineServerState st, StageInstance owner, StageInstance target, StageInteractionSpec rule
    ) {
        if (owner.wallFrame != null && rule.action() == StageInteractionSpec.Action.CANCEL) {
            StageDetectorRunner.playWallBlockCue(st, owner, target.posX, target.posY, target.posZ);
            return;
        }
        if (!rule.vfxAsset().isBlank()) {
            Identifier vfxId = EngineHudSync.resolveAssetId(st, LOGGER, rule.vfxAsset());
            if (vfxId != null) {
                VfxServerRuntime.start(vfxId, VfxAnchor.world(target.level, target.posX, target.posY, target.posZ, 0.0f, 0.0f),
                        null, false, Map.of(), 0.75);
            }
        } else if (rule.action() == StageInteractionSpec.Action.REFLECT || rule.action() == StageInteractionSpec.Action.REDIRECT) {
            StageDetectorRunner.playCue(target.level, target.posX, target.posY, target.posZ,
                    "", SoundEvents.SHIELD_BLOCK.value(), 0.9f, 1.35f);
        }
    }

    static boolean intersectsStages(StageInstance a, StageInstance b, double[] vecScratch) {
        if (a.wallFrame != null && a.stage().motion() instanceof SkillMotionSpec.WallFrame wfA) {
            return intersectsWallWithStage(a, wfA, b);
        }
        if (b.wallFrame != null && b.stage().motion() instanceof SkillMotionSpec.WallFrame wfB) {
            return intersectsWallWithStage(b, wfB, a);
        }
        if (isBeam(a)) {
            return intersectsBeamWithStage(a, b);
        }
        if (isBeam(b)) {
            return intersectsBeamWithStage(b, a);
        }
        double sumR = stageRadius(a) + stageRadius(b);
        return segmentToSegmentDistSq(
                a.prevPosX, a.prevPosY, a.prevPosZ, a.posX, a.posY, a.posZ,
                b.prevPosX, b.prevPosY, b.prevPosZ, b.posX, b.posY, b.posZ) <= sumR * sumR + 1.0e-6;
    }

    private static boolean isBeam(StageInstance inst) {
        return inst.stage().motion() instanceof SkillMotionSpec.CasterAttached
                && inst.stage().detector().shape() == DetectorSpec.Shape.RAY_CAPSULE
                && inst.travelled > 0.0;
    }

    private static boolean intersectsWallWithStage(StageInstance wallInst, SkillMotionSpec.WallFrame wf, StageInstance other) {
        if (isBeam(other)) {
            double endX = other.posX + other.dirX * other.travelled;
            double endY = other.posY + other.dirY * other.travelled;
            double endZ = other.posZ + other.dirZ * other.travelled;
            return wallInst.wallFrame.intersectsSegment(
                    other.posX, other.posY, other.posZ, endX, endY, endZ,
                    wf.halfThickness(), stageRadius(other));
        }
        return wallInst.wallFrame.intersectsSegment(
                other.prevPosX, other.prevPosY, other.prevPosZ,
                other.posX, other.posY, other.posZ,
                wf.halfThickness(), stageRadius(other));
    }

    private static boolean intersectsBeamWithStage(StageInstance beam, StageInstance other) {
        double endX = beam.posX + beam.dirX * beam.travelled;
        double endY = beam.posY + beam.dirY * beam.travelled;
        double endZ = beam.posZ + beam.dirZ * beam.travelled;
        double sumR = stageRadius(beam) + stageRadius(other);
        if (isBeam(other)) {
            // Both beams occupy their current clipped segments, not the path of either muzzle.
            return segmentToSegmentDistSq(
                    beam.posX, beam.posY, beam.posZ, endX, endY, endZ,
                    other.posX, other.posY, other.posZ,
                    other.posX + other.dirX * other.travelled,
                    other.posY + other.dirY * other.travelled,
                    other.posZ + other.dirZ * other.travelled) <= sumR * sumR + 1.0e-6;
        }
        return segmentToSegmentDistSq(
                beam.posX, beam.posY, beam.posZ, endX, endY, endZ,
                other.prevPosX, other.prevPosY, other.prevPosZ, other.posX, other.posY, other.posZ) <= sumR * sumR + 1.0e-6;
    }

    static double stageRadius(StageInstance inst) {
        SkillStageSpec stage = inst.stage();
        double mult = inst.context.radiusMultiplier();
        double base = switch (stage.motion()) {
            case SkillMotionSpec.Straight s -> Math.max(0.2, s.hitRadius());
            case SkillMotionSpec.GravityBallistic g -> Math.max(0.2, g.hitRadius());
            case SkillMotionSpec.ArcBezier a -> Math.max(0.2, a.hitRadius());
            case SkillMotionSpec.TerrainFollow t -> Math.max(0.25, t.hitRadius());
            case SkillMotionSpec.Orbit o -> Math.max(0.25, Math.max(o.hitRadius(), stage.detector().radius()));
            case SkillMotionSpec.Stationary s -> Math.max(0.5, stage.detector().radius());
            case SkillMotionSpec.WallFrame wf -> Math.max(wf.halfThickness(), 0.5);
            case SkillMotionSpec.CasterAttached ca -> Math.max(0.3, ca.hitRadius());
            case SkillMotionSpec.LinkedTether lt -> Math.max(0.25, lt.hitRadius());
        };
        return base * mult;
    }

    /** Exact squared distance between two 3D segments AB and CD without heap allocation. */
    static double segmentToSegmentDistSq(
            double ax, double ay, double az, double bx, double by, double bz,
            double cx, double cy, double cz, double dx, double dy, double dz
    ) {
        double ux = bx - ax, uy = by - ay, uz = bz - az;
        double vx = dx - cx, vy = dy - cy, vz = dz - cz;
        double wx = ax - cx, wy = ay - cy, wz = az - cz;
        double a = ux * ux + uy * uy + uz * uz;
        double b = ux * vx + uy * vy + uz * vz;
        double c = vx * vx + vy * vy + vz * vz;
        double d = ux * wx + uy * wy + uz * wz;
        double e = vx * wx + vy * wy + vz * wz;
        // A stationary stage is a point, not a parallel sweep. Project it onto
        // the other segment instead of fixing both parameters at the start.
        if (a == 0.0 || c == 0.0) {
            double sc = a == 0.0 ? 0.0 : Math.clamp(-d / a, 0.0, 1.0);
            double tc = c == 0.0 ? 0.0 : Math.clamp(e / c, 0.0, 1.0);
            double rx = wx + sc * ux - tc * vx;
            double ry = wy + sc * uy - tc * vy;
            double rz = wz + sc * uz - tc * vz;
            return rx * rx + ry * ry + rz * rz;
        }
        double denom = a * c - b * b;

        double sN, sD = denom;
        double tN, tD = denom;
        if (denom < 1.0e-12) {
            sN = 0.0;
            sD = 1.0;
            tN = e;
            tD = c;
        } else {
            sN = (b * e - c * d);
            tN = (a * e - b * d);
            if (sN < 0.0) {
                sN = 0.0;
                tN = e;
                tD = c;
            } else if (sN > sD) {
                sN = sD;
                tN = e + b;
                tD = c;
            }
        }
        if (tN < 0.0) {
            tN = 0.0;
            if (-d < 0.0) {
                sN = 0.0;
            } else if (-d > a) {
                sN = sD;
            } else {
                sN = -d;
                sD = a;
            }
        } else if (tN > tD) {
            tN = tD;
            if ((-d + b) < 0.0) {
                sN = 0.0;
            } else if ((-d + b) > a) {
                sN = sD;
            } else {
                sN = (-d + b);
                sD = a;
            }
        }
        double sc = Math.abs(sN) < 1.0e-12 ? 0.0 : sN / sD;
        double tc = Math.abs(tN) < 1.0e-12 ? 0.0 : tN / tD;
        double rx = wx + sc * ux - tc * vx;
        double ry = wy + sc * uy - tc * vy;
        double rz = wz + sc * uz - tc * vz;
        return rx * rx + ry * ry + rz * rz;
    }
}
