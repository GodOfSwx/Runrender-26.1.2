package dev.runrender.simulation;

import dev.runrender.model.CoordSpace;
import dev.runrender.model.Vec3;

/** Resolves LOCAL or WORLD effect coordinates, direction vectors, and bases into world space without allocation. */
public interface SpaceTransform {
    SpaceTransform IDENTITY = new SpaceTransform() {
        @Override public void resolvePoint(CoordSpace space, double[] posInOut, int offset) {}
        @Override public void resolveVector(CoordSpace space, double[] vecInOut, int offset) {}
        @Override public void resolveBasis(CoordSpace space, double[] basisInOut, int offset) {}
    };

    void resolvePoint(CoordSpace space, double[] posInOut, int offset);
    void resolveVector(CoordSpace space, double[] vecInOut, int offset);
    void resolveBasis(CoordSpace space, double[] basisInOut, int offset);

    default void anchorToWorld(double x, double y, double z) {}

    default void anchorToWorld(double x, double y, double z, Vec3 worldForward) {
        anchorToWorld(x, y, z);
    }

    /** A timed turn can hand subsequent positions to an external motion source. */
    default void beginWorldMotion(Vec3 origin, Vec3 forward) {
        anchorToWorld(origin.x(), origin.y(), origin.z(), forward);
    }

    default void resetForReplay() {}

    default boolean sweepBlocks(double x, double y, double z, double endX, double endY, double endZ,
                                SurfaceContact out) {
        return false;
    }

    /** Probes solid terrain around reference world height; returns false when no surface lies within search bounds. */
    default boolean sampleTerrain(double worldX, double refY, double worldZ,
                                  double stepUp, double maxDrop, TerrainSample out) {
        out.reset();
        return false;
    }

    /** Reusable mutable origin + yaw transform suitable for anchored casters and phase handoffs. */
    final class MutableOrigin implements SpaceTransform {
        private double ox, oy, oz;
        private double initialX, initialY, initialZ;
        private double cosYaw = 1.0, sinYaw = 0.0;

        public void set(double x, double y, double z, double yawRad) {
            this.initialX = x;
            this.initialY = y;
            this.initialZ = z;
            setOriginOnly(x, y, z);
            this.cosYaw = Math.cos(yawRad);
            this.sinYaw = Math.sin(yawRad);
        }

        public void setOriginOnly(double x, double y, double z) {
            this.ox = x;
            this.oy = y;
            this.oz = z;
        }

        @Override
        public void anchorToWorld(double x, double y, double z) {
            setOriginOnly(x, y, z);
        }

        @Override
        public void resetForReplay() {
            setOriginOnly(initialX, initialY, initialZ);
        }

        public double originX() { return ox; }
        public double originY() { return oy; }
        public double originZ() { return oz; }

        @Override
        public void resolvePoint(CoordSpace space, double[] p, int o) {
            double lx = p[o], ly = p[o + 1], lz = p[o + 2];
            if (space == CoordSpace.LOCAL) {
                double rx = lx * cosYaw - lz * sinYaw;
                double rz = lx * sinYaw + lz * cosYaw;
                p[o]     = ox + rx;
                p[o + 1] = oy + ly;
                p[o + 2] = oz + rz;
            } else {
                p[o]     = ox + lx;
                p[o + 1] = oy + ly;
                p[o + 2] = oz + lz;
            }
        }

        @Override
        public void resolveVector(CoordSpace space, double[] v, int o) {
            if (space != CoordSpace.LOCAL) return;
            double lx = v[o], lz = v[o + 2];
            v[o]     = lx * cosYaw - lz * sinYaw;
            v[o + 2] = lx * sinYaw + lz * cosYaw;
        }

        @Override
        public void resolveBasis(CoordSpace space, double[] b, int o) {
            if (space != CoordSpace.LOCAL) return;
            for (int col = 0; col < 3; col++) {
                int c = o + col * 3;
                double bx = b[c];
                double bz = b[c + 2];
                b[c]     = bx * cosYaw - bz * sinYaw;
                b[c + 2] = bx * sinYaw + bz * cosYaw;
            }
        }
    }
}
