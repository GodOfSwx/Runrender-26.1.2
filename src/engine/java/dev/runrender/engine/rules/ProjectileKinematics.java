package dev.runrender.engine.rules;

import dev.runrender.engine.model.SkillMotionSpec;
import java.util.Arrays;

/**
 * Pure swept-segment projectile flight stepper and radial AOE falloff/knockback math.
 * Allocation-free per step on non-piercing flights.
 */
public final class ProjectileKinematics {
    public enum Terminal { NONE, BLOCK, ENTITY, EXPIRED, UNLOADED }

    public record Event(Terminal kind, long step, double x, double y, double z, int targetEntityId) {}

    public static final class ProbeHit {
        public boolean hit;
        public boolean isBlock;
        public boolean insideBlock;
        public int entityId;
        public double t;
        public double x, y, z;
        public double nx, ny, nz;
        private ProjectileKinematics piercingFlight;
        private HitProbe probe;

        /** Without endpoint geometry, adjacent reports are treated as continuous contact. */
        public boolean pierceEntity(int id, double hitX, double hitY, double hitZ) {
            return pierceEntity(id, hitX, hitY, hitZ, true, true);
        }

        public boolean tracksReentry() {
            return piercingFlight != null && piercingFlight.spec.rehitOnReentry();
        }

        /** Report each contact before the nearest blocking hit, using the same expanded bounds for both endpoints. */
        public boolean pierceEntity(int id, double hitX, double hitY, double hitZ, boolean startsInside, boolean endsInside) {
            if (piercingFlight == null) return false;
            piercingFlight.contact(probe, id, hitX, hitY, hitZ, startsInside, endsInside);
            return true;
        }

        public void clear() {
            hit = false;
            isBlock = false;
            insideBlock = false;
            entityId = -1;
            t = 1.0;
            x = y = z = 0.0;
            nx = nz = 0.0;
            ny = 1.0;
        }
    }

    public interface HitProbe {
        boolean isLoaded(double x, double y, double z);
        void sweepSegment(double x0, double y0, double z0, double x1, double y1, double z1,
                          double hitRadius, ProbeHit out);
        default void onPierce(int entityId, double x, double y, double z) {}
        default void onBounce(ProjectileKinematics flight) {}
        default void onReentry(int entityId, double x, double y, double z) { onPierce(entityId, x, y, z); }
    }

    private final SkillMotionSpec.Straight spec;
    private double x, y, z;
    private double dirX, dirY, dirZ;
    private int bounces;
    private double travelled;
    private long steps;
    private Event terminal;
    private int[] piercedIds;
    private int piercedCount;
    private long sweepNumber;
    private long[] lastContactSweep;
    private boolean[] insideAtEnd;

    private ProjectileKinematics(SkillMotionSpec.Straight spec,
                                 double originX, double originY, double originZ,
                                 double dirX, double dirY, double dirZ) {
        this.spec = spec;
        this.x = originX;
        this.y = originY;
        this.z = originZ;
        this.dirX = dirX;
        this.dirY = dirY;
        this.dirZ = dirZ;
    }

    public static ProjectileKinematics launch(double originX, double originY, double originZ,
                                              double dirX, double dirY, double dirZ,
                                              SkillMotionSpec.Straight spec) {
        double lenSq = dirX * dirX + dirY * dirY + dirZ * dirZ;
        if (!(lenSq > 1.0e-18)) {
            throw new IllegalArgumentException("Direction must be non-zero");
        }
        double inv = 1.0 / Math.sqrt(lenSq);
        return new ProjectileKinematics(spec, originX, originY, originZ,
                dirX * inv, dirY * inv, dirZ * inv);
    }

    /** Snapshot a live flight at its current range/velocity. Prior contacts carry over, future contacts are independent. */
    public ProjectileKinematics fork() {
        if (isTerminal()) throw new IllegalStateException("Cannot fork a terminal flight");
        ProjectileKinematics copy = new ProjectileKinematics(spec, x, y, z, dirX, dirY, dirZ);
        copy.steps = steps;
        copy.bounces = bounces;
        copy.travelled = travelled;
        copy.sweepNumber = sweepNumber;
        copy.piercedCount = piercedCount;
        copy.piercedIds = piercedIds == null ? null : piercedIds.clone();
        copy.lastContactSweep = lastContactSweep == null ? null : lastContactSweep.clone();
        copy.insideAtEnd = insideAtEnd == null ? null : insideAtEnd.clone();
        return copy;
    }

    public void steerDirection(double newDirX, double newDirY, double newDirZ) {
        double lenSq = newDirX * newDirX + newDirY * newDirY + newDirZ * newDirZ;
        if (!(lenSq > 1.0e-12)) return;
        double inv = 1.0 / Math.sqrt(lenSq);
        this.dirX = newDirX * inv;
        this.dirY = newDirY * inv;
        this.dirZ = newDirZ * inv;
    }

    public void redirect(double newX, double newY, double newZ, double newDirX, double newDirY, double newDirZ) {
        this.x = newX;
        this.y = newY;
        this.z = newZ;
        steerDirection(newDirX, newDirY, newDirZ);
        this.terminal = null;
    }

    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public double dirX() { return dirX; }
    public double dirY() { return dirY; }
    public double dirZ() { return dirZ; }
    public double travelled() { return travelled; }
    public long steps() { return steps; }
    public Event terminal() { return terminal; }
    public boolean isTerminal() { return terminal != null; }

    private void contact(HitProbe probe, int id, double x, double y, double z, boolean startsInside, boolean endsInside) {
        int slot = 0;
        while (slot < piercedCount && piercedIds[slot] != id) slot++;
        boolean first = slot == piercedCount;
        if (first) {
            if (piercedIds == null || slot == piercedIds.length) growContactArrays();
            piercedIds[piercedCount++] = id;
        }
        if (spec.rehitOnReentry()) {
            if (lastContactSweep[slot] == sweepNumber) return;
            boolean continuous = lastContactSweep[slot] == sweepNumber - 1 && insideAtEnd[slot] && startsInside;
            lastContactSweep[slot] = sweepNumber;
            insideAtEnd[slot] = endsInside;
            if (!first && !continuous) probe.onReentry(id, x, y, z);
        }
        if (first) probe.onPierce(id, x, y, z);
    }

    private void growContactArrays() {
        int capacity = piercedCount == 0 ? 8 : piercedCount * 2;
        piercedIds = piercedCount == 0 ? new int[capacity] : Arrays.copyOf(piercedIds, capacity);
        if (spec.rehitOnReentry()) {
            lastContactSweep = piercedCount == 0 ? new long[capacity] : Arrays.copyOf(lastContactSweep, capacity);
            insideAtEnd = piercedCount == 0 ? new boolean[capacity] : Arrays.copyOf(insideAtEnd, capacity);
        }
    }

    /** Shares piercing history between the launch clearance sweep and subsequent flight steps. */
    public void sweep(HitProbe probe, ProbeHit out, double x0, double y0, double z0,
                      double x1, double y1, double z1, double radius) {
        out.clear();
        sweepNumber++;
        out.piercingFlight = spec.pierceEntities() ? this : null;
        out.probe = probe;
        try {
            probe.sweepSegment(x0, y0, z0, x1, y1, z1, radius, out);
            if (out.hit && !out.isBlock && out.pierceEntity(out.entityId, out.x, out.y, out.z)) out.clear();
        } finally {
            out.piercingFlight = null;
            out.probe = null;
        }
    }

    /** Normal multiplier added to the unit incident direction, or zero for a non-reflecting contact. */
    public static double reflectionScale(double dirX, double dirY, double dirZ, ProbeHit hit) {
        if (!hit.hit || !hit.isBlock || hit.insideBlock) return 0;
        double dot = dirX * hit.nx + dirY * hit.ny + dirZ * hit.nz;
        double normalSq = hit.nx * hit.nx + hit.ny * hit.ny + hit.nz * hit.nz;
        return dot < 0 && normalSq > 0 && Double.isFinite(normalSq) ? -2.0 * dot / normalSq : 0;
    }

    /** Starts a reflected leg at the actual block contact, including an obstructed muzzle. */
    public boolean tryBounce(ProbeHit hit) {
        if (bounces >= spec.maxBounces()) return false;
        double scale = reflectionScale(dirX, dirY, dirZ, hit);
        if (!(scale > 0.0)) return false;
        dirX += scale * hit.nx;
        dirY += scale * hit.ny;
        dirZ += scale * hit.nz;
        x = hit.x;
        y = hit.y;
        z = hit.z;
        bounces++;
        return true;
    }

    public Event step(HitProbe probe, ProbeHit scratch) {
        return step(probe, scratch, 1.0);
    }

    public Event step(HitProbe probe, ProbeHit scratch, double speedMultiplier) {
        if (terminal != null) return terminal;
        steps++;
        double speedScale = Double.isFinite(speedMultiplier) ? Math.clamp(speedMultiplier, 0.1, 8.0) : 1.0;
        double remaining = Math.min(spec.speedPerTick() * speedScale, spec.maxRange() - travelled);
        while (remaining > 0.0) {
            double endX = x + dirX * remaining, endY = y + dirY * remaining, endZ = z + dirZ * remaining;
            if (!probe.isLoaded(x, y, z) || !probe.isLoaded(endX, endY, endZ)) {
                terminal = new Event(Terminal.UNLOADED, steps, x, y, z, -1);
                return terminal;
            }
            sweep(probe, scratch, x, y, z, endX, endY, endZ, spec.hitRadius());
            if (!scratch.hit) {
                x = endX; y = endY; z = endZ;
                travelled += remaining;
                break;
            }
            double distance = remaining * Math.clamp(scratch.t, 0.0, 1.0);
            travelled += distance;
            x = scratch.x; y = scratch.y; z = scratch.z;
            if (!tryBounce(scratch)) {
                terminal = new Event(scratch.isBlock ? Terminal.BLOCK : Terminal.ENTITY, steps, x, y, z,
                        scratch.isBlock ? -1 : scratch.entityId);
                return terminal;
            }
            probe.onBounce(this);
            remaining -= distance;
        }
        if (travelled >= spec.maxRange() - 1.0e-9) {
            terminal = new Event(Terminal.EXPIRED, steps, x, y, z, -1);
        }
        return terminal;
    }

    /** Linear distance falloff from 1.0 at center to 0.25 at radius edge; 0 outside radius. */
    public static double aoeDamageAtDistance(double baseDamage, double distance, double radius) {
        if (!(radius > 0.0) || !(baseDamage > 0.0) || distance > radius) return 0.0;
        return Math.max(0.0, baseDamage * SkillArchetypeMath.radialLinearFalloff(
                distance, radius, SkillArchetypeMath.AOE_DAMAGE_EDGE_FACTOR));
    }

    public static void knockbackVector(double hitX, double hitZ, double targetX, double targetZ,
                                       double fallbackDirX, double fallbackDirZ,
                                       double horizontalStrength, double verticalLift,
                                       double distance, double radius, double[] outVec) {
        double dx = targetX - hitX;
        double dz = targetZ - hitZ;
        double horizSq = dx * dx + dz * dz;
        double nx, nz;
        if (horizSq > 1.0e-6) {
            double inv = 1.0 / Math.sqrt(horizSq);
            nx = dx * inv;
            nz = dz * inv;
        } else {
            double flSq = fallbackDirX * fallbackDirX + fallbackDirZ * fallbackDirZ;
            if (flSq > 1.0e-6) {
                double inv = 1.0 / Math.sqrt(flSq);
                nx = fallbackDirX * inv;
                nz = fallbackDirZ * inv;
            } else {
                nx = 0.0;
                nz = 0.0;
            }
        }
        double falloff = SkillArchetypeMath.radialLinearFalloff(
                distance, radius, SkillArchetypeMath.KNOCKBACK_EDGE_FACTOR);
        outVec[0] = nx * horizontalStrength * falloff;
        outVec[1] = verticalLift * falloff;
        outVec[2] = nz * horizontalStrength * falloff;
    }
}
