package dev.runrender.engine.rules;

import dev.runrender.engine.model.SpawnPatternSpec;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure deterministic geometry and timing distribution calculator for {@link SpawnPatternSpec}.
 */
public final class SpawnPatternCalculator {
    public record SpawnSlot(
            int index,
            int total,
            double offsetX,
            double offsetY,
            double offsetZ,
            double dirX,
            double dirY,
            double dirZ,
            double phaseAngleDeg,
            int delayTicks
    ) {}

    private SpawnPatternCalculator() {}

    public static List<SpawnSlot> generate(
            SpawnPatternSpec spec,
            double baseDirX, double baseDirY, double baseDirZ,
            long seed
    ) {
        List<SpawnSlot> out = new ArrayList<>(spec == null ? 1 : spec.effectiveCount());
        generateInto(spec, baseDirX, baseDirY, baseDirZ, seed, out);
        return out;
    }

    public static void generateInto(
            SpawnPatternSpec spec,
            double baseDirX, double baseDirY, double baseDirZ,
            long seed,
            List<SpawnSlot> out
    ) {
        out.clear();
        SpawnPatternSpec p = spec == null ? SpawnPatternSpec.SINGLE : spec;

        double dLen = Math.hypot(Math.hypot(baseDirX, baseDirY), baseDirZ);
        double fwdX = dLen > 1.0e-7 ? baseDirX / dLen : 0.0;
        double fwdY = dLen > 1.0e-7 ? baseDirY / dLen : 0.0;
        double fwdZ = dLen > 1.0e-7 ? baseDirZ / dLen : 1.0;

        double horizLen = Math.hypot(fwdX, fwdZ);
        double hFwdX = horizLen > 1.0e-6 ? fwdX / horizLen : 0.0;
        double hFwdZ = horizLen > 1.0e-6 ? fwdZ / horizLen : 1.0;
        // Horizontal right (+90 deg clockwise around world +Y from aim vector).
        double rightX = -hFwdZ;
        double rightZ = hFwdX;
        double baseYawRad = Math.atan2(-hFwdX, hFwdZ);

        int count = p.effectiveCount();
        long effectiveSeed = p.seed() != 0L ? p.seed() : seed;

        switch (p.mode()) {
            case SINGLE -> out.add(new SpawnSlot(0, 1, 0.0, 0.0, 0.0, fwdX, fwdY, fwdZ, 0.0, 0));
            case FAN -> {
                double spread = p.spreadAngleDeg();
                for (int i = 0; i < count; i++) {
                    double angleDeg = count <= 1 ? 0.0 : -spread * 0.5 + spread * (i / (double) (count - 1));
                    double rad = Math.toRadians(angleDeg);
                    double rotHx = hFwdX * Math.cos(rad) + rightX * Math.sin(rad);
                    double rotHz = hFwdZ * Math.cos(rad) + rightZ * Math.sin(rad);
                    double dirX = rotHx * horizLen;
                    double dirY = fwdY;
                    double dirZ = rotHz * horizLen;
                    double norm = Math.hypot(Math.hypot(dirX, dirY), dirZ);
                    if (norm > 1.0e-7) {
                        dirX /= norm;
                        dirY /= norm;
                        dirZ /= norm;
                    } else {
                        dirX = fwdX;
                        dirY = fwdY;
                        dirZ = fwdZ;
                    }
                    out.add(new SpawnSlot(i, count, 0.0, 0.0, 0.0, dirX, dirY, dirZ, angleDeg, 0));
                }
            }
            case RING -> {
                double spread = p.spreadAngleDeg();
                boolean partialArc = spread > 0.0 && spread < 360.0 - 1.0e-6;
                double radius = p.radius();
                for (int i = 0; i < count; i++) {
                    double phaseDeg = partialArc
                            ? (count <= 1 ? 0.0 : -spread * 0.5 + spread * (i / (double) (count - 1)))
                            : (360.0 * i / (double) count);
                    double worldRad = baseYawRad + Math.toRadians(phaseDeg);
                    double rx = -Math.sin(worldRad);
                    double rz = Math.cos(worldRad);
                    out.add(new SpawnSlot(
                            i, count,
                            rx * radius, 0.0, rz * radius,
                            rx, 0.0, rz,
                            phaseDeg, 0));
                }
            }
            case LINE_OFFSET -> {
                double spacing = p.spacing();
                double halfSpan = (count - 1) * 0.5 * spacing;
                for (int i = 0; i < count; i++) {
                    double lat = i * spacing - halfSpan;
                    out.add(new SpawnSlot(
                            i, count,
                            rightX * lat, 0.0, rightZ * lat,
                            fwdX, fwdY, fwdZ,
                            0.0, 0));
                }
            }
            case STAGGERED_SALVO -> {
                int step = Math.max(1, p.staggerIntervalTicks());
                for (int i = 0; i < count; i++) {
                    out.add(new SpawnSlot(i, count, 0.0, 0.0, 0.0, fwdX, fwdY, fwdZ, 0.0, i * step));
                }
            }
            case RANDOM_IN_RADIUS -> {
                double radius = p.radius();
                for (int i = 0; i < count; i++) {
                    long h1 = mix64(effectiveSeed ^ (i * 0x9E3779B97F4A7C15L));
                    long h2 = mix64(h1 ^ 0xBF58476D1CE4E5B9L);
                    double u1 = unitDouble(h1);
                    double u2 = unitDouble(h2);
                    double r = radius * Math.sqrt(u1);
                    double thetaRad = u2 * Math.PI * 2.0;
                    double ox = Math.cos(thetaRad) * r;
                    double oz = Math.sin(thetaRad) * r;
                    out.add(new SpawnSlot(
                            i, count,
                            ox, 0.0, oz,
                            fwdX, fwdY, fwdZ,
                            Math.toDegrees(thetaRad), 0));
                }
            }
        }
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static double unitDouble(long bits) {
        return ((bits >>> 11) * 0x1.0p-53);
    }
}
