package dev.runrender.engine.rules;

import dev.runrender.engine.model.SkillSpec;

/**
 * Pure deterministic geometry and cadence rules for BEAM pulses, SWEEP arc cleaves,
 * AREA_PULL vortex forces, and caster mobility impulses.
 */
public final class SkillArchetypeMath {
    private SkillArchetypeMath() {}

    /** Monotonic periodic pulse tracker emitting tick indices spaced by intervalTicks inside [startTick, endTickExclusive). */
    public static final class PulseCadence {
        private final long startTick;
        private final long endTickExclusive;
        private final int intervalTicks;
        private long nextDueTick;

        public PulseCadence(long startTick, int durationTicks, int intervalTicks) {
            this.startTick = startTick;
            this.endTickExclusive = startTick + Math.max(1, durationTicks);
            this.intervalTicks = Math.max(1, intervalTicks);
            this.nextDueTick = startTick;
        }

        private PulseCadence(PulseCadence source) {
            this.startTick = source.startTick;
            this.endTickExclusive = source.endTickExclusive;
            this.intervalTicks = source.intervalTicks;
            this.nextDueTick = source.nextDueTick;
        }

        public PulseCadence fork() {
            return new PulseCadence(this);
        }

        public boolean isExpired(long nowTick) {
            return nowTick >= endTickExclusive;
        }

        public boolean tryPulse(long nowTick) {
            if (nowTick < nextDueTick || nowTick >= endTickExclusive) return false;
            long step = (nowTick - startTick) / intervalTicks;
            nextDueTick = startTick + (step + 1L) * intervalTicks;
            return true;
        }
    }

    /**
     * Evaluates whether a target bounding box intersects a horizontal melee sweep arc.
     * Returns squared horizontal score (>= 0) when inside range + halfAngle + verticalTolerance, or -1 if excluded.
     */
    public static double sweepScoreSq(
            double casterX, double casterY, double casterZ,
            double fwdX, double fwdZ,
            double range, double halfAngleDeg, double verticalTolerance,
            double targetX, double targetY, double targetZ, double targetHalfRadius
    ) {
        if (Math.abs(targetY - casterY) > verticalTolerance) return -1.0;

        double dx = targetX - casterX;
        double dz = targetZ - casterZ;
        double distSq = dx * dx + dz * dz;
        double effectiveRange = range + Math.max(0.0, targetHalfRadius);
        if (distSq > effectiveRange * effectiveRange) return -1.0;
        if (distSq <= Math.max(0.25, targetHalfRadius * targetHalfRadius)) return distSq;

        double horizLen = Math.hypot(fwdX, fwdZ);
        if (horizLen < 1.0e-8) return distSq;
        double fx = fwdX / horizLen;
        double fz = fwdZ / horizLen;

        double dist = Math.sqrt(distSq);
        double dot = (dx / dist) * fx + (dz / dist) * fz;
        double minCos = Math.cos(Math.toRadians(halfAngleDeg));
        return dot >= minCos ? distSq : -1.0;
    }

    public static final double AOE_DAMAGE_EDGE_FACTOR = 0.25;
    public static final double KNOCKBACK_EDGE_FACTOR = 0.50;
    public static final double PULL_EDGE_FACTOR = 0.35;

    /**
     * Unified linear radial falloff returning {@code 1.0} at center down to {@code edgeFactor}
     * at {@code distance >= radius}. When {@code radius <= 0}, returns {@code 1.0}.
     */
    public static double radialLinearFalloff(double distance, double radius, double edgeFactor) {
        double edge = Math.clamp(edgeFactor, 0.0, 1.0);
        if (!(radius > 0.0)) return 1.0;
        double proximity = Math.clamp(1.0 - Math.max(0.0, distance) / radius, 0.0, 1.0);
        return edge + (1.0 - edge) * proximity;
    }

    /** Computes bounded inward pull velocity vector (x, y, z) without overshooting past center. */
    public static void pullVelocity(
            double centerX, double centerY, double centerZ,
            double targetX, double targetY, double targetZ,
            double radius, double pullStrength, double liftStrength,
            double[] outVec
    ) {
        double dx = centerX - targetX;
        double dy = (centerY + 0.35) - targetY;
        double dz = centerZ - targetZ;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist > radius || dist < 1.0e-6) {
            outVec[0] = 0.0;
            outVec[1] = dist <= radius ? Math.max(0.0, liftStrength) : 0.0;
            outVec[2] = 0.0;
            return;
        }
        double inv = 1.0 / dist;
        double falloff = radialLinearFalloff(dist, radius, PULL_EDGE_FACTOR);
        double maxPull = Math.min(pullStrength * falloff, dist * 0.45);
        outVec[0] = dx * inv * maxPull;
        outVec[1] = dy * inv * maxPull * 0.65 + liftStrength;
        outVec[2] = dz * inv * maxPull;
    }

    /** Computes caster mobility impulse delta for DASH / LEAP along horizontal/aim direction. */
    public static void mobilityImpulse(
            SkillSpec.MobilitySpec mobility,
            double dirX, double dirY, double dirZ,
            double[] outVec
    ) {
        outVec[0] = outVec[1] = outVec[2] = 0.0;
        if (mobility == null || !mobility.active()) return;
        double horizSq = dirX * dirX + dirZ * dirZ;
        double hx = 0.0, hz = 1.0;
        if (horizSq > 1.0e-8) {
            double inv = 1.0 / Math.sqrt(horizSq);
            hx = dirX * inv;
            hz = dirZ * inv;
        }
        double len = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        double ax = len > 1.0e-8 ? dirX / len : hx;
        double ay = len > 1.0e-8 ? dirY / len : 0.0;
        double az = len > 1.0e-8 ? dirZ / len : hz;

        switch (mobility.kind()) {
            case NONE -> {}
            case DASH -> {
                outVec[0] = hx * mobility.strength();
                outVec[1] = mobility.lift();
                outVec[2] = hz * mobility.strength();
            }
            case LEAP -> {
                outVec[0] = ax * mobility.strength();
                outVec[1] = Math.max(0.15, ay * mobility.strength() + mobility.lift());
                outVec[2] = az * mobility.strength();
            }
        }
    }

    /** Blends caster momentum with skill mobility impulse without braking horizontal movement. */
    public static void blendCasterVelocity(
            double curX, double curY, double curZ,
            double impX, double impY, double impZ,
            double[] outVec
    ) {
        outVec[0] = curX + impX;
        outVec[1] = Math.max(curY, 0.0) + impY;
        outVec[2] = curZ + impZ;
    }
}
