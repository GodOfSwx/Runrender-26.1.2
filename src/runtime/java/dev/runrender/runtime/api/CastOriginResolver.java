package dev.runrender.runtime.api;

import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Resolves {@link CastOriginSpec} body-relative cast origins (hand, shoulder, back ring, body, feet, eyes)
 * and computes aim-converged directions so visuals fire from natural body points toward crosshair targets.
 * All linear coordinates and offsets are in Minecraft world blocks.
 */
public final class CastOriginResolver {
    private static final double CROSSHAIR_PROBE_RADIUS = 0.06;

    private CastOriginResolver() {}

    public static double effectiveRight(Entity caster, CastOriginSpec spec) {
        if (spec.mirrorMainArm() && caster instanceof LivingEntity living && living.getMainArm() == HumanoidArm.LEFT) {
            return -spec.rightOffset();
        }
        return spec.rightOffset();
    }

    public static double effectiveUp(Entity caster, CastOriginSpec spec) {
        return effectiveUp(caster.getBbHeight(), spec);
    }

    public static double effectiveUp(double bbHeight, CastOriginSpec spec) {
        double baseHeight = switch (spec.base()) {
            case BACK_RING -> 0.72 * bbHeight;
            case BODY_CENTER -> 0.50 * bbHeight;
            case EYES, HAND, SHOULDER, FEET -> 0.0;
        };
        return baseHeight + spec.upOffset();
    }

    public static boolean isLeftHanded(Entity caster) {
        return caster instanceof LivingEntity living && living.getMainArm() == HumanoidArm.LEFT;
    }

    public static VfxAnchor toVfxAnchor(Entity caster, CastOriginSpec spec) {
        if (spec == null) return VfxAnchor.entityEyes(caster, 0.0);
        boolean fromEyes = !spec.base().isHorizontalBodySpace();
        return VfxAnchor.entityOffset(
                caster,
                fromEyes,
                effectiveRight(caster, spec),
                effectiveUp(caster, spec),
                spec.forwardOffset());
    }

    public static Vec3 resolveWorldOrigin(Entity caster, CastOriginSpec spec, Vec3 aimLook) {
        return resolveOffsetPoint(
                caster.getEyePosition(),
                caster.position(),
                caster.getBbHeight(),
                caster.getYRot(),
                aimLook,
                isLeftHanded(caster),
                spec);
    }

    /** Wall-safe cast origin: pulls back along body->origin ray if the offset enters a solid block. */
    public static Vec3 resolveSafeWorldOrigin(Level level, Entity caster, CastOriginSpec spec, Vec3 aimLook) {
        Vec3 desired = resolveWorldOrigin(caster, spec, aimLook);
        if (level == null || spec.isPlainEyeForward()) return desired;
        Vec3 safeRoot = spec.base().isHorizontalBodySpace()
                ? caster.position().add(0.0, caster.getBbHeight() * 0.5, 0.0)
                : caster.getEyePosition();
        BlockHitResult clip = SkillAimQueries.clipBlocks(level, safeRoot, desired);
        if (clip.getType() == HitResult.Type.MISS) return desired;
        double fullDist = safeRoot.distanceTo(desired);
        double hitDist = safeRoot.distanceTo(clip.getLocation());
        if (fullDist <= 1.0e-6) return safeRoot;
        double safeFrac = Math.clamp((hitDist / fullDist) * 0.85, 0.0, 1.0);
        return safeRoot.add(desired.subtract(safeRoot).scale(safeFrac));
    }

    /** Pure coordinate calculation for unit tests and client/server parity. */
    public static Vec3 resolveOffsetPoint(
            Vec3 eyes, Vec3 feet, double bbHeight, float yawDeg, Vec3 aimLook, boolean leftHanded, CastOriginSpec spec
    ) {
        double yawRad = Math.toRadians(yawDeg);
        Vec3 fwd;
        Vec3 screenRight;
        Vec3 upVec;
        Vec3 base;
        if (spec.base().isHorizontalBodySpace()) {
            fwd = new Vec3(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
            screenRight = new Vec3(-Math.cos(yawRad), 0.0, -Math.sin(yawRad));
            upVec = new Vec3(0.0, 1.0, 0.0);
            base = feet;
        } else {
            fwd = aimLook.lengthSqr() > 1.0e-8
                    ? aimLook.normalize()
                    : new Vec3(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
            double horizLen = Math.hypot(fwd.x, fwd.z);
            if (horizLen > 1.0e-5) {
                screenRight = new Vec3(-fwd.z / horizLen, 0.0, fwd.x / horizLen);
            } else {
                screenRight = new Vec3(-Math.cos(yawRad), 0.0, -Math.sin(yawRad));
            }
            upVec = screenRight.cross(fwd).normalize();
            base = eyes;
        }
        double right = (spec.mirrorMainArm() && leftHanded) ? -spec.rightOffset() : spec.rightOffset();
        double up = effectiveUp(bbHeight, spec);
        return base
                .add(fwd.scale(spec.forwardOffset()))
                .add(screenRight.scale(right))
                .add(upVec.scale(up));
    }

    /** Computes the world-space point under the caster's crosshair (or locked target center). */
    public static Vec3 resolveAimTargetPoint(
            Level level, Entity caster, Vec3 eyes, Vec3 eyeAim, double range, TargetFilter filter, LivingEntity lockedTarget
    ) {
        return resolveAimTargetPoint(level, caster, eyes, eyeAim, range, filter, lockedTarget, null);
    }

    /** Computes the world-space point under the caster's crosshair using a caller-owned {@link ProjectileKinematics.ProbeHit} scratch. */
    public static Vec3 resolveAimTargetPoint(
            Level level, Entity caster, Vec3 eyes, Vec3 eyeAim, double range,
            TargetFilter filter, LivingEntity lockedTarget, ProjectileKinematics.ProbeHit hitScratch
    ) {
        if (lockedTarget != null) {
            return lockedTarget.getBoundingBox().getCenter();
        }
        Vec3 fallbackEnd = eyes.add(eyeAim.scale(range));
        if (level == null || range <= 1.0e-5) return fallbackEnd;
        ProjectileKinematics.ProbeHit hit = hitScratch != null ? hitScratch : new ProjectileKinematics.ProbeHit();
        hit.clear();
        SkillAimQueries.sweepProjectile(level, caster, eyes, fallbackEnd, CROSSHAIR_PROBE_RADIUS, hit, false, false, filter);
        return hit.hit ? new Vec3(hit.x, hit.y, hit.z) : fallbackEnd;
    }

    /** Normalized launch vector from body-offset {@code spawnOrigin} converging onto {@code aimPoint}. */
    public static Vec3 convergeDirection(Vec3 spawnOrigin, Vec3 aimPoint, Vec3 fallbackAim) {
        Vec3 delta = aimPoint.subtract(spawnOrigin);
        if (delta.lengthSqr() < 1.0e-4) {
            return fallbackAim;
        }
        return delta.normalize();
    }
}
