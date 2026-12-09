package dev.runrender.engine.rules;

import dev.runrender.engine.model.DisplacementSpec;

/**
 * Pure JVM displacement impulse, knockback-resistance scaling, and wall-slam threshold calculations.
 */
public final class DisplacementMath {
    private DisplacementMath() {}

    public static double resistanceFactor(
            double vanillaKnockbackResistance,
            boolean respectKnockbackResistance,
            double resistanceScale
    ) {
        if (!respectKnockbackResistance) return 1.0;
        double kb = Double.isFinite(vanillaKnockbackResistance) ? Math.clamp(vanillaKnockbackResistance, 0.0, 1.0) : 0.0;
        double scale = Double.isFinite(resistanceScale) ? Math.clamp(resistanceScale, 0.0, 1.0) : 1.0;
        return Math.clamp(1.0 - kb * scale, 0.0, 1.0);
    }

    /**
     * Computes impulse vector {@code outVec[0..2]} for {@code PUSH}, {@code PULL}, {@code VORTEX}, or {@code LAUNCH}.
     */
    public static void computeImpulse(
            DisplacementSpec spec,
            double resistanceFactor,
            boolean hasStageDirection,
            double centerX, double centerY, double centerZ,
            double casterX, double casterY, double casterZ,
            double targetX, double targetY, double targetZ,
            double aimX, double aimY, double aimZ,
            double stageRadius,
            double[] outVec
    ) {
        outVec[0] = outVec[1] = outVec[2] = 0.0;
        if (spec == null || resistanceFactor <= 1.0e-6) return;

        double strength = spec.strength() * resistanceFactor;
        double lift = spec.lift() * resistanceFactor;

        switch (spec.mode()) {
            case VORTEX -> {
                double r = spec.radius() > 0.0 ? spec.radius() : Math.max(2.0, stageRadius);
                SkillArchetypeMath.pullVelocity(
                        centerX, centerY, centerZ,
                        targetX, targetY, targetZ,
                        r, strength, lift, outVec);
                outVec[1] *= spec.verticalScale();
            }
            case PUSH -> {
                DisplacementSpec.DirectionSource src = spec.effectiveDirectionSource(hasStageDirection);
                double dx, dy, dz;
                if (src == DisplacementSpec.DirectionSource.STAGE_AIM) {
                    dx = aimX;
                    dy = aimY * spec.verticalScale();
                    dz = aimZ;
                } else if (src == DisplacementSpec.DirectionSource.FROM_CASTER) {
                    dx = targetX - casterX;
                    dy = (targetY - casterY) * spec.verticalScale();
                    dz = targetZ - casterZ;
                } else {
                    dx = targetX - centerX;
                    dy = (targetY - centerY) * spec.verticalScale();
                    dz = targetZ - centerZ;
                }
                double len = Math.hypot(Math.hypot(dx, dy), dz);
                if (len <= 1.0e-6) {
                    double hLen = Math.hypot(aimX, aimZ);
                    dx = hLen > 1.0e-6 ? aimX / hLen : 0.0;
                    dy = 0.0;
                    dz = hLen > 1.0e-6 ? aimZ / hLen : 1.0;
                } else {
                    dx /= len;
                    dy /= len;
                    dz /= len;
                }
                outVec[0] = dx * strength;
                outVec[1] = dy * strength + lift;
                outVec[2] = dz * strength;
            }
            case PULL -> {
                DisplacementSpec.DirectionSource src = spec.effectiveDirectionSource(hasStageDirection);
                double anchorX = src == DisplacementSpec.DirectionSource.FROM_CENTER ? centerX : casterX;
                double anchorY = src == DisplacementSpec.DirectionSource.FROM_CENTER ? centerY : casterY;
                double anchorZ = src == DisplacementSpec.DirectionSource.FROM_CENTER ? centerZ : casterZ;
                double dx = anchorX - targetX;
                double dy = (anchorY - targetY) * spec.verticalScale();
                double dz = anchorZ - targetZ;
                double dist = Math.hypot(Math.hypot(dx, dy), dz);
                if (dist > 1.0e-5) {
                    double capped = Math.min(strength, Math.max(0.15, dist * 0.65));
                    outVec[0] = (dx / dist) * capped;
                    outVec[1] = (dy / dist) * capped + lift;
                    outVec[2] = (dz / dist) * capped;
                } else {
                    outVec[1] = lift;
                }
            }
            case LAUNCH -> {
                double hLen = Math.hypot(aimX, aimZ);
                double hx = hLen > 1.0e-6 ? aimX / hLen : 0.0;
                double hz = hLen > 1.0e-6 ? aimZ / hLen : 0.0;
                double up = lift != 0.0 ? lift : Math.max(0.25, strength);
                outVec[0] = hx * strength * 0.35;
                outVec[1] = up;
                outVec[2] = hz * strength * 0.35;
            }
            case BLINK_BEHIND, SWAP -> {
                // Teleportation modes are resolved geometrically in runtime rather than via impulse velocity.
            }
        }
    }

    public static boolean shouldTriggerWallSlam(
            double horizontalSpeed,
            boolean hitSolidOrEnemyWall,
            DisplacementSpec.SlamSpec slam
    ) {
        return slam != null && slam.enabled() && hitSolidOrEnemyWall
                && Double.isFinite(horizontalSpeed) && horizontalSpeed >= slam.minHorizontalSpeed();
    }
}
