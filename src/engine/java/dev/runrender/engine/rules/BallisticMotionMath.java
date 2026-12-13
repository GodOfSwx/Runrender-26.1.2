package dev.runrender.engine.rules;

import dev.runrender.engine.model.GroundAlignmentSpec;

/**
 * Pure deterministic ballistic gravity, cubic-Bezier arc, homing steering, and stepped-terrain
 * hover-cushion crossing math. Zero Minecraft dependencies and zero per-step heap allocations when
 * callers reuse {@link StepResult}.
 */
public final class BallisticMotionMath {
    public static final double SUBSTEP_MAX_LENGTH = 0.25;

    public enum Outcome {
        CONTINUE,
        HOVER_LANDED,
        BLOCK_HIT,
        ENTITY_HIT,
        EXPIRED,
        UNLOADED
    }

    public interface GroundProbe {
        /** Returns finite surface Y beneath {@code (worldX, refY, worldZ)}, or {@code Double.NaN} if none. */
        double sampleSurfaceY(double worldX, double refY, double worldZ, double stepUp, double maxDrop);
    }

    public interface SegmentSweepProbe {
        boolean isLoaded(double x, double y, double z);
        void sweep(double x0, double y0, double z0, double x1, double y1, double z1,
                   double hitRadius, ProjectileKinematics.ProbeHit out);
    }

    public static final class StepResult {
        public Outcome outcome = Outcome.CONTINUE;
        public boolean stoppedAtHover;
        public double x, y, z;
        public double vx, vy, vz;
        public double hitNx, hitNy, hitNz;
        public int targetEntityId = -1;
        public double segmentTravelled;

        public void reset(double x, double y, double z, double vx, double vy, double vz) {
            this.outcome = Outcome.CONTINUE;
            this.stoppedAtHover = false;
            this.x = x;
            this.y = y;
            this.z = z;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.hitNx = 0.0;
            this.hitNy = 1.0;
            this.hitNz = 0.0;
            this.targetEntityId = -1;
            this.segmentTravelled = 0.0;
        }
    }

    private BallisticMotionMath() {}

    /**
     * Rotates unit vector {@code (dx, dy, dz)} toward {@code (tx, ty, tz)} by at most {@code maxTurnDeg}.
     * Writes normalized direction to {@code outDir[0..2]}.
     */
    public static void steerDirection(
            double dx, double dy, double dz,
            double tx, double ty, double tz,
            double maxTurnDeg,
            double[] outDir
    ) {
        double dLen = Math.hypot(Math.hypot(dx, dy), dz);
        double tLen = Math.hypot(Math.hypot(tx, ty), tz);
        if (!(dLen > 1.0e-12) || !(tLen > 1.0e-12)) {
            outDir[0] = dx;
            outDir[1] = dy;
            outDir[2] = dz;
            return;
        }
        double ux = dx / dLen, uy = dy / dLen, uz = dz / dLen;
        double gx = tx / tLen, gy = ty / tLen, gz = tz / tLen;
        double dot = Math.clamp(ux * gx + uy * gy + uz * gz, -1.0, 1.0);
        double angle = Math.acos(dot);
        double maxRad = Math.toRadians(Math.max(0.0, maxTurnDeg));
        if (angle <= maxRad || angle < 1.0e-9) {
            outDir[0] = gx;
            outDir[1] = gy;
            outDir[2] = gz;
            return;
        }
        double t = maxRad / angle;
        // Near 180 degrees avoid dividing the slerp weights by a vanishing sine.
        double rx, ry, rz;
        if (dot < -0.9999) {
            // Keep the target's turn plane unless it is numerically indistinguishable
            // from the exact antipode, where either turn direction is equally good.
            double ax = gx - dot * ux, ay = gy - dot * uy, az = gz - dot * uz;
            if (ax * ax + ay * ay + az * az <= 1.0e-24) {
                ax = Math.abs(ux) < 0.9 ? 1.0 : 0.0;
                ay = Math.abs(ux) < 0.9 ? 0.0 : 1.0;
                az = 0.0;
            }
            // Orthogonalize the fallback or remove residual roundoff before normalization.
            double pr = ax * ux + ay * uy + az * uz;
            ax -= pr * ux;
            ay -= pr * uy;
            az -= pr * uz;
            double aLen = Math.hypot(Math.hypot(ax, ay), az);
            ax /= aLen; ay /= aLen; az /= aLen;
            double cosM = Math.cos(maxRad);
            double sinM = Math.sin(maxRad);
            rx = cosM * ux + sinM * ax;
            ry = cosM * uy + sinM * ay;
            rz = cosM * uz + sinM * az;
        } else {
            double sinA = Math.sin(angle);
            double w0 = Math.sin((1.0 - t) * angle) / sinA;
            double w1 = Math.sin(t * angle) / sinA;
            rx = w0 * ux + w1 * gx;
            ry = w0 * uy + w1 * gy;
            rz = w0 * uz + w1 * gz;
        }
        double outLen = Math.hypot(Math.hypot(rx, ry), rz);
        outDir[0] = rx / outLen;
        outDir[1] = ry / outLen;
        outDir[2] = rz / outLen;
    }

    /**
     * Evaluates position on the cubic Bezier arc between {@code origin} and {@code target} at {@code s in [0, 1]}.
     */
    public static void evalArcBezier(
            double ox, double oy, double oz,
            double tx, double ty, double tz,
            double arcHeight, double s,
            double[] outPos
    ) {
        double u = Math.clamp(s, 0.0, 1.0);
        double inv = 1.0 - u;
        double peak = Math.max(oy, ty) + arcHeight * (4.0 / 3.0);
        double cx1 = ox + (tx - ox) / 3.0;
        double cz1 = oz + (tz - oz) / 3.0;
        double cx2 = ox + (tx - ox) * (2.0 / 3.0);
        double cz2 = oz + (tz - oz) * (2.0 / 3.0);

        double b0 = inv * inv * inv;
        double b1 = 3.0 * inv * inv * u;
        double b2 = 3.0 * inv * u * u;
        double b3 = u * u * u;
        outPos[0] = b0 * ox + b1 * cx1 + b2 * cx2 + b3 * tx;
        outPos[1] = b0 * oy + b1 * peak + b2 * peak + b3 * ty;
        outPos[2] = b0 * oz + b1 * cz1 + b2 * cz2 + b3 * tz;
    }

    /** Approximate arc length of the cubic Bezier using 16 chord segments. */
    public static double approximateArcLength(
            double ox, double oy, double oz,
            double tx, double ty, double tz,
            double arcHeight
    ) {
        double[] prev = new double[3];
        double[] cur = new double[3];
        prev[0] = ox; prev[1] = oy; prev[2] = oz;
        double len = 0.0;
        int segs = 16;
        for (int i = 1; i <= segs; i++) {
            evalArcBezier(ox, oy, oz, tx, ty, tz, arcHeight, (double) i / segs, cur);
            len += Math.hypot(Math.hypot(cur[0] - prev[0], cur[1] - prev[1]), cur[2] - prev[2]);
            prev[0] = cur[0]; prev[1] = cur[1]; prev[2] = cur[2];
        }
        return Math.max(1.0e-4, len);
    }

    /**
     * Advances a gravity-driven projectile one tick with sub-stepped collision and stepped-terrain
     * hover-ceiling crossing detection.
     */
    public static void stepGravity(
            double x, double y, double z,
            double vx, double vy, double vz,
            double gravityPerTick, double hitRadius,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            StepResult out
    ) {
        stepGravity(x, y, z, vx, vy, vz, gravityPerTick, hitRadius, Double.POSITIVE_INFINITY,
                ground, groundProbe, sweepProbe, hitScratch, out);
    }

    /**
     * As above, but limits the swept path to the remaining three-dimensional travel budget.
     * A contact reported at the endpoint wins over expiry. Velocity still advances by one tick.
     * Terrain hover alignment can snap vertically after contact; it is not another sweep.
     */
    public static void stepGravity(
            double x, double y, double z,
            double vx, double vy, double vz,
            double gravityPerTick, double hitRadius, double remainingRange,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            StepResult out
    ) {
        double nextVy = vy - gravityPerTick;
        // Symplectic / semi-implicit Euler per tick; sub-steps interpolate along this tick's displacement.
        double endX = x + vx;
        double endY = y + nextVy;
        double endZ = z + vz;
        stepLinear(x, y, z, endX, endY, endZ, vx, nextVy, vz, hitRadius, remainingRange,
                ground, groundProbe, sweepProbe, hitScratch, out);
    }

    /**
     * Advances an {@link dev.runrender.engine.model.SkillMotionSpec.ArcBezier} projectile from
     * normalized curve parameter {@code s0} to {@code s1}, checking sub-stepped collisions and hover crossings.
     * The supplied current point is the curve position at {@code s0}.
     */
    public static void stepArcSegment(
            double curX, double curY, double curZ,
            double ox, double oy, double oz,
            double tx, double ty, double tz,
            double arcHeight, double s0, double s1,
            double hitRadius,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            double[] posScratch,
            StepResult out
    ) {
        evalArcBezier(ox, oy, oz, tx, ty, tz, arcHeight, Math.clamp(s1, 0.0, 1.0), posScratch);
        double endX = posScratch[0], endY = posScratch[1], endZ = posScratch[2];
        double vx = endX - curX, vy = endY - curY, vz = endZ - curZ;
        // A short chord can hide an entire rise and fall. XZ is linear, and the two
        // equal upper controls make Y' monotone, so endpoint slopes bound each leg.
        double top = Math.max(oy, ty) + arcHeight * (4.0 / 3.0);
        double rise = top - oy, fall = top - ty;
        double horizontal = Math.hypot(tx - ox, tz - oz);
        double start = Math.clamp(s0, 0.0, 1.0), end = Math.clamp(s1, 0.0, 1.0);
        double startSlope = arcSlope(rise, fall, start);
        double endSlope = arcSlope(rise, fall, end);
        double split = end;
        if (startSlope * endSlope < 0.0) {
            // Include the exact apex, even when both endpoints have the same height.
            double root = Math.sqrt(rise);
            double apex = root / (root + Math.sqrt(fall));
            if (apex > Math.min(start, end) && apex < Math.max(start, end)) split = apex;
        }
        out.reset(curX, curY, curZ, vx, vy, vz);
        double sx0 = curX, sy0 = curY, sz0 = curZ;
        double totalMoved = 0.0;
        int legs = split == end ? 1 : 2;
        for (int leg = 0; leg < legs; leg++) {
            double from = leg == 0 ? start : split;
            double to = leg == 0 ? split : end;
            double slope = legs == 1 ? Math.max(Math.abs(startSlope), Math.abs(endSlope))
                    : Math.abs(leg == 0 ? startSlope : endSlope);
            double bound = Math.abs(to - from) * Math.hypot(horizontal, slope);
            int subSteps = Math.max(1, (int) Math.ceil(bound / SUBSTEP_MAX_LENGTH));
            for (int k = 0; k < subSteps; k++) {
                double sk = k + 1 == subSteps ? to : from + (to - from) * ((k + 1.0) / subSteps);
                evalArcBezier(ox, oy, oz, tx, ty, tz, arcHeight, sk, posScratch);
                double sx1 = posScratch[0], sy1 = posScratch[1], sz1 = posScratch[2];
                Outcome subOutcome = evaluateSubstep(
                        sx0, sy0, sz0, sx1, sy1, sz1, hitRadius, ground, groundProbe, sweepProbe, hitScratch, out);
                totalMoved += out.segmentTravelled;
                if (subOutcome != Outcome.CONTINUE) {
                    out.segmentTravelled = totalMoved;
                    return;
                }
                sx0 = sx1; sy0 = sy1; sz0 = sz1;
            }
        }
        out.outcome = s1 >= 1.0 - 1.0e-9 ? Outcome.EXPIRED : Outcome.CONTINUE;
        out.x = sx0; out.y = sy0; out.z = sz0;
        out.segmentTravelled = totalMoved;
    }

    private static double arcSlope(double rise, double fall, double s) {
        return 3.0 * (rise * (1.0 - s) * (1.0 - s) - fall * s * s);
    }

    /**
     * Evaluates a linear tick displacement {@code (x,y,z)->(endX,endY,endZ)} in <= 0.25-block substeps
     * against both block/entity sweeps and stepped terrain hover ceilings.
     */
    public static void stepSubdividedSegment(
            double x, double y, double z,
            double endX, double endY, double endZ,
            double vx, double vy, double vz,
            double hitRadius,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            StepResult out
    ) {
        stepLinear(x, y, z, endX, endY, endZ, vx, vy, vz, hitRadius, Double.POSITIVE_INFINITY,
                ground, groundProbe, sweepProbe, hitScratch, out);
    }

    private static void stepLinear(
            double x, double y, double z,
            double endX, double endY, double endZ,
            double vx, double vy, double vz,
            double hitRadius, double remainingRange,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            StepResult out
    ) {
        out.reset(x, y, z, vx, vy, vz);
        if (remainingRange <= 0.0) {
            out.outcome = Outcome.EXPIRED;
            return;
        }
        double dx = endX - x, dy = endY - y, dz = endZ - z;
        double dist = Math.hypot(Math.hypot(dx, dy), dz);
        int subSteps = Math.max(1, (int) Math.ceil(dist / SUBSTEP_MAX_LENGTH));
        // Keep all earlier sweep and terrain samples at their original positions. Only shorten the last one.
        boolean bounded = Double.isFinite(remainingRange);
        boolean reachesLimit = bounded && dist >= remainingRange;
        double lastFraction = reachesLimit ? remainingRange / dist : 1.0;
        double totalMoved = 0.0;
        double sx0 = x, sy0 = y, sz0 = z;
        for (int k = 1; k <= subSteps; k++) {
            double f = Math.min((double) k / subSteps, lastFraction);
            double sx1 = x + dx * f;
            double sy1 = y + dy * f;
            double sz1 = z + dz * f;
            Outcome subOutcome = evaluateSubstep(
                    sx0, sy0, sz0, sx1, sy1, sz1, hitRadius, ground, groundProbe, sweepProbe, hitScratch, out);
            totalMoved += out.segmentTravelled;
            if (subOutcome != Outcome.CONTINUE) {
                out.segmentTravelled = totalMoved;
                return;
            }
            if (reachesLimit && f == lastFraction) {
                out.outcome = Outcome.EXPIRED;
                out.segmentTravelled = remainingRange;
                return;
            }
            sx0 = sx1; sy0 = sy1; sz0 = sz1;
        }
        out.outcome = bounded && totalMoved >= remainingRange - 1.0e-9 ? Outcome.EXPIRED : Outcome.CONTINUE;
        out.x = endX; out.y = endY; out.z = endZ;
        out.segmentTravelled = totalMoved;
    }

    private static Outcome evaluateSubstep(
            double sx0, double sy0, double sz0,
            double sx1, double sy1, double sz1,
            double hitRadius,
            GroundAlignmentSpec ground,
            GroundProbe groundProbe,
            SegmentSweepProbe sweepProbe,
            ProjectileKinematics.ProbeHit hitScratch,
            StepResult out
    ) {
        if (sweepProbe != null && (!sweepProbe.isLoaded(sx0, sy0, sz0) || !sweepProbe.isLoaded(sx1, sy1, sz1))) {
            out.outcome = Outcome.UNLOADED;
            out.x = sx0; out.y = sy0; out.z = sz0;
            out.segmentTravelled = 0.0;
            return Outcome.UNLOADED;
        }

        double subDist = Math.hypot(Math.hypot(sx1 - sx0, sy1 - sy0), sz1 - sz0);

        // 1. Check solid/entity sweep on this small substep first.
        boolean sweptHit = false;
        double hitT = 2.0;
        if (sweepProbe != null) {
            sweepProbe.sweep(sx0, sy0, sz0, sx1, sy1, sz1, hitRadius, hitScratch);
            if (hitScratch.hit) {
                sweptHit = true;
                hitT = Math.clamp(hitScratch.t, 0.0, 1.0);
            }
        }

        // 2. Check stepped-terrain hover crossing if stopAtHover is active.
        if (ground != null && ground.stopAtHover() && groundProbe != null) {
            double g1 = groundProbe.sampleSurfaceY(sx1, Math.max(sy0, sy1), sz1, ground.stepUp(), ground.maxDrop());
            if (Double.isFinite(g1)) {
                double c1 = g1 + ground.hoverHeight();
                boolean descendingThroughCeiling = sy0 >= c1 - 1.0e-9 && sy1 <= c1 + 1.0e-9 && sy1 <= sy0;
                boolean enteredRaisedStepCushion = sy0 > g1 + 1.0e-9 && sy0 < c1 - 1.0e-9 && sy1 <= c1 + 1.0e-9;

                if (descendingThroughCeiling || enteredRaisedStepCushion) {
                    double hoverT;
                    if (descendingThroughCeiling && Math.abs(sy0 - sy1) > 1.0e-12) {
                        hoverT = Math.clamp((sy0 - c1) / (sy0 - sy1), 0.0, 1.0);
                    } else if (enteredRaisedStepCushion) {
                        // Raised step cushion encountered at entry into this substep: stop cleanly without tunneling.
                        hoverT = 0.5;
                    } else {
                        hoverT = 1.0;
                    }
                    boolean earlierEntityHit = sweptHit && !hitScratch.isBlock && hitT < hoverT;
                    boolean earlierHighWallHit = sweptHit && hitScratch.isBlock
                            && hitScratch.y > c1 + 1.0e-6 && hitT < hoverT;
                    if (!earlierEntityHit && !earlierHighWallHit) {
                        double stopX = sx0 + (sx1 - sx0) * hoverT;
                        double stopZ = sz0 + (sz1 - sz0) * hoverT;
                        out.outcome = Outcome.HOVER_LANDED;
                        out.stoppedAtHover = true;
                        out.x = stopX;
                        out.y = c1;
                        out.z = stopZ;
                        out.vx = 0.0;
                        out.vy = 0.0;
                        out.vz = 0.0;
                        out.segmentTravelled = Math.hypot(Math.hypot(stopX - sx0, c1 - sy0), stopZ - sz0);
                        return Outcome.HOVER_LANDED;
                    }
                }
            }
        }

        if (sweptHit) {
            out.outcome = hitScratch.isBlock ? Outcome.BLOCK_HIT : Outcome.ENTITY_HIT;
            out.stoppedAtHover = false;
            out.x = hitScratch.x;
            out.y = hitScratch.y;
            out.z = hitScratch.z;
            out.hitNx = hitScratch.nx;
            out.hitNy = hitScratch.ny;
            out.hitNz = hitScratch.nz;
            out.targetEntityId = hitScratch.isBlock ? -1 : hitScratch.entityId;
            out.segmentTravelled = subDist * hitT;
            return out.outcome;
        }

        out.x = sx1; out.y = sy1; out.z = sz1;
        out.segmentTravelled = subDist;
        return Outcome.CONTINUE;
    }
}
