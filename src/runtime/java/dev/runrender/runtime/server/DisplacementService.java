package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.rules.DisplacementMath;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Executes {@link DisplacementSpec} movements (including safe {@code BLINK_BEHIND} / {@code SWAP})
 * and tracks short-lived {@code ForcedMotionEntry} windows for {@code on_wall_slam} impacts.
 */
final class DisplacementService {
    private static final Logger LOGGER = LogUtils.getLogger();

    static final class ForcedMotionEntry {
        final WeakReference<LivingEntity> actorRef;
        final UUID actorUuid;
        final ServerLevel level;
        final UUID casterUuid;
        final WeakReference<Entity> casterRef;
        final SkillSpec skillSpec;
        final StageContext context;
        final DisplacementSpec.SlamSpec slam;
        double lastX, lastY, lastZ;
        double lastHorizSpeed;
        final long armedTick;
        final long expiresTick;

        ForcedMotionEntry(
                LivingEntity actor, ServerLevel level,
                UUID casterUuid, WeakReference<Entity> casterRef,
                SkillSpec skillSpec, StageContext context, DisplacementSpec.SlamSpec slam,
                double lastHorizSpeed, long nowTick
        ) {
            this.actorRef = new WeakReference<>(actor);
            this.actorUuid = actor.getUUID();
            this.level = level;
            this.casterUuid = casterUuid;
            this.casterRef = casterRef;
            this.skillSpec = skillSpec;
            this.context = context;
            this.slam = slam;
            this.lastX = actor.getX();
            this.lastY = actor.getY();
            this.lastZ = actor.getZ();
            this.lastHorizSpeed = lastHorizSpeed;
            this.armedTick = nowTick + 1L;
            this.expiresTick = nowTick + slam.trackTicks();
        }
    }

    private DisplacementService() {}

    // StageRunner dispatches ON_RECAST without a target. Only a caster impulse can
    // independently arm that window; resistance and ICD still apply at dispatch.
    static boolean hasCasterRecastImpulse(SkillSpec spec) {
        var rules = spec.displacements();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            if (rule.trigger() != DisplacementSpec.TriggerEvent.ON_RECAST
                    || rule.targetRole() != DisplacementSpec.TargetRole.CASTER) continue;
            boolean needsTarget = switch (rule.mode()) {
                case PUSH, PULL, VORTEX, LAUNCH -> false;
                case BLINK_BEHIND, SWAP -> true;
            };
            if (!needsTarget) return true;
        }
        return false;
    }

    static void applyEvent(
            EngineServerState st,
            ServerLevel level,
            DisplacementSpec.TriggerEvent event,
            Entity caster,
            UUID casterUuid,
            LivingEntity target,
            SkillSpec spec,
            StageContext context,
            Vec3 center,
            Vec3 aim,
            double stageRadius,
            long now
    ) {
        if (spec == null || spec.displacements().isEmpty() || level == null) return;
        Vec3 safeAim = aim != null && aim.lengthSqr() > 1.0e-8 ? aim.normalize() : new Vec3(0.0, 0.0, 1.0);
        Vec3 safeCenter = center != null ? center : (caster != null ? caster.position() : Vec3.ZERO);
        Vec3 casterPos = caster != null ? caster.position() : safeCenter;
        StageContext ctx = context != null ? context : StageContext.root(UUID.randomUUID(), 1.0, now);

        for (int i = 0; i < spec.displacements().size(); i++) {
            DisplacementSpec disp = spec.displacements().get(i);
            if (disp.trigger() != event) continue;

            LivingEntity mover = disp.targetRole() == DisplacementSpec.TargetRole.CASTER
                    ? (caster instanceof LivingEntity cl ? cl : null)
                    : target;
            if (mover == null || !mover.isAlive() || mover.isRemoved()) continue;

            UUID gateActor = mover.getUUID();
            String gateKey = "disp:" + spec.id() + ":" + disp.id();
            HitOutcome outcome = HitOutcome.of(true, 0.0, event == DisplacementSpec.TriggerEvent.ON_KILL);
            if (!st.triggers.tryBegin(gateActor, gateKey, HitOutcome.Condition.ON_TOUCH, disp.icdTicks(), outcome, now)) {
                continue;
            }
            try {
                applySingle(st, level, disp, caster, casterUuid, target, mover, spec, ctx,
                        safeCenter, casterPos, safeAim, stageRadius, now);
            } finally {
                st.triggers.end(gateActor, gateKey);
            }
        }
    }

    static void applySingle(
            EngineServerState st,
            ServerLevel level,
            DisplacementSpec disp,
            Entity caster,
            UUID casterUuid,
            LivingEntity target,
            LivingEntity mover,
            SkillSpec spec,
            StageContext ctx,
            Vec3 center,
            Vec3 casterPos,
            Vec3 aim,
            double stageRadius,
            long now
    ) {
        switch (disp.mode()) {
            case BLINK_BEHIND -> {
                LivingEntity anchor = (disp.targetRole() == DisplacementSpec.TargetRole.CASTER)
                        ? target
                        : (caster instanceof LivingEntity cl ? cl : null);
                if (anchor == null || !anchor.isAlive() || anchor.isRemoved() || anchor.level() != level) return;
                Vec3 fwd = SkillAimQueries.horizontalAim(anchor.getLookAngle(), Math.toRadians(anchor.getYRot()));
                Vec3 dest = findSafeBlinkBehind(level, mover, anchor.position(), fwd, disp.behindDistance());
                if (dest == null) return;
                Vec3 toAnchor = anchor.position().subtract(dest);
                float facingYaw = Math.hypot(toAnchor.x, toAnchor.z) > 1.0e-5
                        ? CombatResolver.yawDegFromAim(toAnchor) : mover.getYRot();
                teleportSafely(level, mover, dest, facingYaw, mover.getXRot());
            }
            case SWAP -> {
                if (!(caster instanceof LivingEntity cl) || target == null
                        || !cl.isAlive() || cl.isRemoved()
                        || !target.isAlive() || target.isRemoved()
                        || cl == target || cl.level() != level || target.level() != level) {
                    return;
                }
                Vec3 posA = cl.position();
                Vec3 posB = target.position();
                Vec3 safeForA = findSafeSpot(level, cl, posB);
                Vec3 safeForB = findSafeSpot(level, target, posA);
                if (safeForA == null || safeForB == null) return;
                teleportSafely(level, cl, safeForA, cl.getYRot(), cl.getXRot());
                teleportSafely(level, target, safeForB, target.getYRot(), target.getXRot());
            }
            case PUSH, PULL, VORTEX, LAUNCH -> {
                double kbRes = mover.getAttribute(Attributes.KNOCKBACK_RESISTANCE) != null
                        ? mover.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) : 0.0;
                double resFactor = DisplacementMath.resistanceFactor(
                        kbRes, disp.respectKnockbackResistance(), disp.resistanceScale());
                if (resFactor <= 1.0e-6) return;

                Vec3 mCenter = mover.getBoundingBox().getCenter();
                DisplacementMath.computeImpulse(
                        disp, resFactor, true,
                        center.x, center.y, center.z,
                        casterPos.x, casterPos.y, casterPos.z,
                        mCenter.x, mCenter.y, mCenter.z,
                        aim.x, aim.y, aim.z,
                        stageRadius, st.vecScratch);
                double vx = st.vecScratch[0];
                double vy = st.vecScratch[1];
                double vz = st.vecScratch[2];
                if (disp.mode() == DisplacementSpec.Mode.VORTEX) {
                    Vec3 cur = mover.getDeltaMovement();
                    mover.setDeltaMovement(cur.x * 0.6 + vx, cur.y * 0.55 + vy, cur.z * 0.6 + vz);
                } else {
                    mover.setDeltaMovement(vx, vy, vz);
                }
                mover.hurtMarked = true;
                mover.fallDistance = 0.0F;

                double hSpeed = Math.hypot(vx, vz);
                if (disp.onWallSlam().enabled() && hSpeed >= disp.onWallSlam().minHorizontalSpeed() * 0.5) {
                    st.forcedMotions.put(mover.getUUID(), new ForcedMotionEntry(
                            mover, level, casterUuid,
                            caster != null ? new WeakReference<>(caster) : null,
                            spec, ctx, disp.onWallSlam(), hSpeed, now));
                }
            }
        }
    }

    static void stepForcedMotions(MinecraftServer server, EngineServerState st, long now) {
        if (st.forcedMotions.isEmpty()) return;
        st.forcedMotionPruneScratch.clear();
        st.forcedMotionStepScratch.clear();
        st.forcedMotionStepScratch.addAll(st.forcedMotions.values());

        for (int i = 0; i < st.forcedMotionStepScratch.size(); i++) {
            ForcedMotionEntry entry = st.forcedMotionStepScratch.get(i);
            if (st.forcedMotions.get(entry.actorUuid) != entry) continue;
            LivingEntity actor = resolveLiving(entry);
            if (actor == null || !actor.isAlive() || actor.isRemoved() || actor.level() != entry.level || now >= entry.expiresTick) {
                st.forcedMotionPruneScratch.add(entry.actorUuid);
                continue;
            }
            if (now < entry.armedTick) {
                entry.lastX = actor.getX();
                entry.lastY = actor.getY();
                entry.lastZ = actor.getZ();
                continue;
            }

            Vec3 dm = actor.getDeltaMovement();
            double dmHoriz = Math.hypot(dm.x, dm.z);
            double stepDx = actor.getX() - entry.lastX;
            double stepDz = actor.getZ() - entry.lastZ;
            double stepHoriz = Math.hypot(stepDx, stepDz);
            double curSpeed = Math.max(dmHoriz, stepHoriz);

            boolean enemyWallHit = intersectsEnemyWall(st, entry, actor, now);
            boolean blockHit = actor.horizontalCollision;
            if (!blockHit && !enemyWallHit && actor instanceof ServerPlayer sp) {
                if (sp.getClass().getSimpleName().contains("Fake") && dmHoriz > 1.0e-4) {
                    blockHit = probeFakePlayerWallAhead(entry.level, actor, dm, entry.slam.minHorizontalSpeed());
                } else if (entry.lastHorizSpeed >= entry.slam.minHorizontalSpeed()
                        && stepHoriz < entry.lastHorizSpeed * 0.35
                        && dmHoriz > 1.0e-4) {
                    blockHit = probeFakePlayerWallAhead(entry.level, actor, dm, entry.slam.minHorizontalSpeed());
                }
            }

            boolean collided = blockHit || enemyWallHit;
            double impactSpeed = collided ? Math.max(entry.lastHorizSpeed, curSpeed) : curSpeed;

            if (DisplacementMath.shouldTriggerWallSlam(impactSpeed, collided, entry.slam)) {
                st.forcedMotions.remove(entry.actorUuid, entry);
                triggerWallSlam(st, entry, actor, now);
                continue;
            }

            if (curSpeed < entry.slam.minHorizontalSpeed() * 0.5) {
                st.forcedMotionPruneScratch.add(entry.actorUuid);
                continue;
            }

            entry.lastX = actor.getX();
            entry.lastY = actor.getY();
            entry.lastZ = actor.getZ();
            entry.lastHorizSpeed = Math.max(curSpeed, entry.lastHorizSpeed * 0.9);
        }

        for (int i = 0; i < st.forcedMotionPruneScratch.size(); i++) {
            UUID pruneId = st.forcedMotionPruneScratch.get(i);
            ForcedMotionEntry cur = st.forcedMotions.get(pruneId);
            if (cur != null && st.forcedMotionStepScratch.contains(cur)) {
                st.forcedMotions.remove(pruneId, cur);
            }
        }
        st.forcedMotionStepScratch.clear();
    }

    private static boolean probeFakePlayerWallAhead(ServerLevel level, LivingEntity actor, Vec3 dm, double minSpeed) {
        double h = Math.hypot(dm.x, dm.z);
        if (h < minSpeed * 0.5) return false;
        double reach = actor.getBbWidth() * 0.5 + Math.max(0.55, h * 1.1);
        Vec3 start = new Vec3(actor.getX(), actor.getY() + actor.getBbHeight() * 0.5, actor.getZ());
        Vec3 end = start.add((dm.x / h) * reach, 0.0, (dm.z / h) * reach);
        return SkillAimQueries.clipBlocks(level, start, end).getType() != HitResult.Type.MISS;
    }

    private static boolean intersectsEnemyWall(EngineServerState st, ForcedMotionEntry entry, LivingEntity actor, long now) {
        double halfW = Math.max(0.3, actor.getBbWidth() * 0.5);
        double midY = actor.getY() + actor.getBbHeight() * 0.5;
        double lastMidY = entry.lastY + actor.getBbHeight() * 0.5;
        for (int i = 0; i < st.activeStages.size(); i++) {
            StageInstance s = st.activeStages.get(i);
            if (s.level != entry.level || s.wallFrame == null || s.pendingCancel) continue;
            if (entry.actorUuid.equals(s.casterUuid)) continue;
            if (!(s.stage().motion() instanceof SkillMotionSpec.WallFrame wf)) continue;
            if (s.envelope != null && !s.envelope.isGameplayActive(now - s.stageStartTick)) continue;
            if (s.wallFrame.contains(actor.getX(), midY, actor.getZ(), wf.halfThickness() + halfW)
                    || s.wallFrame.intersectsSegment(
                    entry.lastX, lastMidY, entry.lastZ, actor.getX(), midY, actor.getZ(),
                    wf.halfThickness(), halfW)) {
                return true;
            }
        }
        return false;
    }

    private static void triggerWallSlam(EngineServerState st, ForcedMotionEntry entry, LivingEntity actor, long now) {
        String gateId = "wall_slam:" + (entry.skillSpec != null ? entry.skillSpec.id() : "_effect");
        HitOutcome touch = HitOutcome.of(true, 1.0, false);
        if (!st.triggers.tryBegin(actor.getUUID(), gateId, HitOutcome.Condition.ON_TOUCH, 10, touch, now)) {
            return;
        }
        try {
            Entity caster = CombatResolver.resolveCasterEntity(entry.level, entry.casterUuid, entry.casterRef);
            if (caster instanceof ServerPlayer casterPlayer) {
                EngineHudSync.sendCombatToast(casterPlayer,
                        dev.runrender.runtime.network.EnginePayloads.TOAST_WALL_SLAM,
                        "hud.runrender.toast.wall_slam", entry.slam.damage());
            }
            Vec3 hitPos = actor.getBoundingBox().getCenter();
            StageDetectorRunner.playCue(entry.level, hitPos.x, hitPos.y, hitPos.z,
                    "", SoundEvents.GENERIC_BIG_FALL, 1.0f, 0.85f);
            double dxWall = entry.lastX - actor.getX();
            double dzWall = entry.lastZ - actor.getZ();
            double vLen = Math.hypot(dxWall, dzWall);
            float slamNx = vLen > 1e-4 ? (float) (dxWall / vLen) : 0.0f;
            float slamNz = vLen > 1e-4 ? (float) (dzWall / vLen) : 0.0f;
            WorldVfxCues.sendTerrainImpact(entry.level, hitPos.x, hitPos.y, hitPos.z,
                    1.85f, 16, dev.runrender.runtime.network.EnginePayloads.DECAL_CRATER,
                    0xFFFFA84D, 2.4f, slamNx, 0.45f, slamNz);
            Identifier slamVfx = EngineHudSync.resolveAssetId(st, LOGGER, entry.slam.vfxAsset());
            if (slamVfx != null) {
                VfxServerRuntime.start(slamVfx, VfxAnchor.world(entry.level, hitPos.x, hitPos.y, hitPos.z, 0.0f, 0.0f),
                        null, false, Map.of(), 0.9);
            }
            if (entry.slam.damage() > 0.0) {
                double dmg = entry.slam.damage() * entry.context.damageMultiplier();
                DamageSource src = CombatResolver.bypassCooldownMagicSource(entry.level, caster);
                HitOutcome out;
                if (entry.skillSpec != null) {
                    st.suppressDamageOnHitDepth++;
                    try {
                        out = CombatResolver.applyHitDamage(entry.level, src, actor, dmg);
                    } finally {
                        st.suppressDamageOnHitDepth--;
                    }
                    if (out.touched()) {
                        CombatResolver.applySkillHitEffects(st, entry.level, caster, entry.casterUuid, actor,
                                entry.skillSpec, hitPos, out);
                    }
                } else {
                    out = CombatResolver.applyHitDamage(entry.level, src, actor, dmg);
                }
            }
            if (actor.isAlive() && !actor.isRemoved()) {
                for (StatusSpec.Entry status : entry.slam.statuses()) {
                    CombatResolver.applyStatusEntry(st, entry.level, caster, entry.casterUuid, actor, status, now);
                }
            }
            if (entry.slam.followUpStage() != null && !entry.slam.followUpStage().isBlank() && entry.skillSpec != null) {
                StageRunner.launchWallSlamFollowUp(
                        st, entry.level, caster, entry.casterUuid, entry.casterRef,
                        entry.skillSpec, entry.context.advance(actor.getUUID(), false),
                        entry.slam.followUpStage(), hitPos, now);
            }
        } finally {
            st.triggers.end(actor.getUUID(), gateId);
        }
    }

    private static Vec3 findSafeBlinkBehind(
            ServerLevel level, LivingEntity mover, Vec3 anchorPos, Vec3 anchorForward, double desiredDist
    ) {
        double[] scales = {1.0, 0.7, 0.45};
        double latX = -anchorForward.z;
        double latZ = anchorForward.x;
        double[] latOffsets = {0.0, 0.85, -0.85};
        for (double scale : scales) {
            for (double lat : latOffsets) {
                Vec3 cand = anchorPos
                        .subtract(anchorForward.scale(desiredDist * scale))
                        .add(latX * lat, 0.0, latZ * lat);
                Vec3 safe = findSafeSpot(level, mover, cand);
                if (safe != null) return safe;
            }
        }
        return null;
    }

    static Vec3 findSafeSpot(ServerLevel level, LivingEntity mover, Vec3 center) {
        if (!level.getWorldBorder().isWithinBounds(center.x, center.z)) return null;
        if (!level.isLoaded(BlockPos.containing(center.x, center.y, center.z))) return null;
        double[] dyOffsets = {0.0, 0.5, 1.0, -0.5, -1.0};
        Vec3 basePos = mover.position();
        for (double dy : dyOffsets) {
            double cx = center.x;
            double cy = center.y + dy;
            double cz = center.z;
            if (cy < level.getMinY() + 1.0) continue;
            AABB moved = mover.getBoundingBox().move(cx - basePos.x, cy - basePos.y, cz - basePos.z);
            if (!level.noCollision(mover, moved)) continue;
            BlockPos feet = BlockPos.containing(cx, cy + 0.05, cz);
            BlockState feetState = level.getBlockState(feet);
            if (feetState.is(Blocks.LAVA) || feetState.is(Blocks.FIRE)) continue;
            return new Vec3(cx, cy, cz);
        }
        return null;
    }

    private static void teleportSafely(ServerLevel level, LivingEntity actor, Vec3 dest, float yawDeg, float pitchDeg) {
        actor.fallDistance = 0.0F;
        actor.teleportTo(level, dest.x, dest.y, dest.z, Set.of(), yawDeg, pitchDeg, false);
        // NeoForge's FakePlayerNetHandler.teleport(...) is a no-op, so mirror FakePlayer coords directly in tests.
        if (actor instanceof ServerPlayer sp && sp.isFakePlayer()) {
            sp.setPos(dest.x, dest.y, dest.z);
            sp.setYRot(yawDeg);
            sp.yRotO = yawDeg;
            sp.setYHeadRot(yawDeg);
            sp.setXRot(pitchDeg);
            sp.xRotO = pitchDeg;
        }
    }

    private static LivingEntity resolveLiving(ForcedMotionEntry entry) {
        Entity e = entry.level.getEntity(entry.actorUuid);
        if (e == null && entry.actorRef != null) e = entry.actorRef.get();
        return e instanceof LivingEntity le ? le : null;
    }
}
