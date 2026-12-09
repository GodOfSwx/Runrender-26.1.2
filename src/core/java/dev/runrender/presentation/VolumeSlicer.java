package dev.runrender.presentation;

import dev.runrender.model.Vec3;
import dev.runrender.model.VisualSpec;

import java.util.Arrays;

/**
 * Pure-JVM 3D volumetric smoke slicer rendering camera-aligned back-to-front translucent quads
 * with 3-octave value FBM noise, turbulence domain warp, directional absorption, and hot inner emission.
 * Zero heap allocation on steady-state slice calls.
 */
public final class VolumeSlicer {
    private static final int MAX_GRID = 17;

    /** Reusable quad output holding quadCount * 4 vertices laid out in quad corner order (0, 1, 2, 3). */
    public static final class QuadOutput {
        private int quadCap;
        private int quadCount;
        private float[] x, y, z, r, g, b, a;

        public QuadOutput(int initialQuads) {
            allocate(Math.max(256, initialQuads));
        }

        private void allocate(int cap) {
            this.quadCap = cap;
            int verts = cap * 4;
            this.x = new float[verts];
            this.y = new float[verts];
            this.z = new float[verts];
            this.r = new float[verts];
            this.g = new float[verts];
            this.b = new float[verts];
            this.a = new float[verts];
        }

        public void ensureQuadCapacity(int needed) {
            if (needed <= quadCap) return;
            int newCap = Math.max(needed, quadCap * 2);
            int verts = newCap * 4;
            x = Arrays.copyOf(x, verts);
            y = Arrays.copyOf(y, verts);
            z = Arrays.copyOf(z, verts);
            r = Arrays.copyOf(r, verts);
            g = Arrays.copyOf(g, verts);
            b = Arrays.copyOf(b, verts);
            a = Arrays.copyOf(a, verts);
            quadCap = newCap;
        }

        public void clear() { quadCount = 0; }

        void appendQuad(
                float x0, float y0, float z0, float r0, float g0, float b0, float a0,
                float x1, float y1, float z1, float r1, float g1, float b1, float a1,
                float x2, float y2, float z2, float r2, float g2, float b2, float a2,
                float x3, float y3, float z3, float r3, float g3, float b3, float a3
        ) {
            int q = quadCount;
            ensureQuadCapacity(q + 1);
            quadCount = q + 1;
            int v = q * 4;
            x[v]     = x0; y[v]     = y0; z[v]     = z0; r[v]     = r0; g[v]     = g0; b[v]     = b0; a[v]     = a0;
            x[v + 1] = x1; y[v + 1] = y1; z[v + 1] = z1; r[v + 1] = r1; g[v + 1] = g1; b[v + 1] = b1; a[v + 1] = a1;
            x[v + 2] = x2; y[v + 2] = y2; z[v + 2] = z2; r[v + 2] = r2; g[v + 2] = g2; b[v + 2] = b2; a[v + 2] = a2;
            x[v + 3] = x3; y[v + 3] = y3; z[v + 3] = z3; r[v + 3] = r3; g[v + 3] = g3; b[v + 3] = b3; a[v + 3] = a3;
        }

        public int quadCount() { return quadCount; }
        public float vx(int vertIndex) { return x[vertIndex]; }
        public float vy(int vertIndex) { return y[vertIndex]; }
        public float vz(int vertIndex) { return z[vertIndex]; }
        public float vr(int vertIndex) { return r[vertIndex]; }
        public float vg(int vertIndex) { return g[vertIndex]; }
        public float vb(int vertIndex) { return b[vertIndex]; }
        public float va(int vertIndex) { return a[vertIndex]; }
    }

    private int[] sortOrder = new int[16];
    private double[] sortDistSq = new double[16];

    private final float[] latX = new float[MAX_GRID * MAX_GRID];
    private final float[] latY = new float[MAX_GRID * MAX_GRID];
    private final float[] latZ = new float[MAX_GRID * MAX_GRID];
    private final float[] latR = new float[MAX_GRID * MAX_GRID];
    private final float[] latG = new float[MAX_GRID * MAX_GRID];
    private final float[] latB = new float[MAX_GRID * MAX_GRID];
    private final float[] latA = new float[MAX_GRID * MAX_GRID];

    public void sliceInto(VolumeBuffer volumes, double camX, double camY, double camZ, QuadOutput out) {
        out.clear();
        int count = volumes.count();
        if (count == 0) return;

        if (count > sortOrder.length) {
            int newCap = Math.max(count, sortOrder.length * 2);
            sortOrder = new int[newCap];
            sortDistSq = new double[newCap];
        }
        for (int i = 0; i < count; i++) {
            sortOrder[i] = i;
            double dx = volumes.x(i) - camX;
            double dy = volumes.y(i) - camY;
            double dz = volumes.z(i) - camZ;
            sortDistSq[i] = dx * dx + dy * dy + dz * dz;
        }
        for (int i = 1; i < count; i++) {
            int keyIdx = sortOrder[i];
            double keyDist = sortDistSq[i];
            int j = i - 1;
            while (j >= 0 && sortDistSq[j] < keyDist) {
                sortOrder[j + 1] = sortOrder[j];
                sortDistSq[j + 1] = sortDistSq[j];
                j--;
            }
            sortOrder[j + 1] = keyIdx;
            sortDistSq[j + 1] = keyDist;
        }

        for (int s = 0; s < count; s++) {
            sliceSingle(volumes, sortOrder[s], camX, camY, camZ, out);
        }
    }

    private void sliceSingle(VolumeBuffer volumes, int i, double camX, double camY, double camZ, QuadOutput out) {
        VisualSpec.VolumeSmoke spec = volumes.spec(i);
        double progress = volumes.lifeProgress(i);
        double lifeDensity = spec.densityOverLife().sample(progress);
        double lifeScale = Math.max(0.01, spec.scaleOverLife().sample(progress));
        if (lifeDensity <= 1e-4) return;

        double cx = volumes.x(i);
        double cy = volumes.y(i);
        double cz = volumes.z(i);
        double sx = Math.max(0.05, Math.abs(volumes.scaleX(i)) * lifeScale);
        double sy = Math.max(0.05, Math.abs(volumes.scaleY(i)) * lifeScale);
        double sz = Math.max(0.05, Math.abs(volumes.scaleZ(i)) * lifeScale);

        double fwdX = cx - camX;
        double fwdY = cy - camY;
        double fwdZ = cz - camZ;
        double dist = Math.hypot(Math.hypot(fwdX, fwdY), fwdZ);
        if (dist < 1e-5) {
            fwdX = 0.0; fwdY = 0.0; fwdZ = 1.0;
        } else {
            fwdX /= dist; fwdY /= dist; fwdZ /= dist;
        }

        double refX = Math.abs(fwdY) > 0.96 ? 1.0 : 0.0;
        double refY = Math.abs(fwdY) > 0.96 ? 0.0 : 1.0;
        double refZ = 0.0;
        double rightX = refY * fwdZ - refZ * fwdY;
        double rightY = refZ * fwdX - refX * fwdZ;
        double rightZ = refX * fwdY - refY * fwdX;
        double rLen = Math.hypot(Math.hypot(rightX, rightY), rightZ);
        rightX /= rLen; rightY /= rLen; rightZ /= rLen;

        double upX = fwdY * rightZ - fwdZ * rightY;
        double upY = fwdZ * rightX - fwdX * rightZ;
        double upZ = fwdX * rightY - fwdY * rightX;

        double rad = spec.radius();
        double halfH = spec.height() * 0.5;
        double maxHalfX = rad * sx;
        double maxHalfY = (spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE ? rad : halfH) * sy;
        double maxHalfZ = rad * sz;

        double[] rawBasis = volumes.rawBasis();
        int bo = i * 9;
        double b00 = rawBasis[bo],     b01 = rawBasis[bo + 1], b02 = rawBasis[bo + 2];
        double b10 = rawBasis[bo + 3], b11 = rawBasis[bo + 4], b12 = rawBasis[bo + 5];
        double b20 = rawBasis[bo + 6], b21 = rawBasis[bo + 7], b22 = rawBasis[bo + 8];

        double fwdLocalX = fwdX * b00 + fwdY * b01 + fwdZ * b02;
        double fwdLocalY = fwdX * b10 + fwdY * b11 + fwdZ * b12;
        double fwdLocalZ = fwdX * b20 + fwdY * b21 + fwdZ * b22;
        double depthExtent = spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE
                ? Math.max(maxHalfX, Math.max(maxHalfY, maxHalfZ)) * 0.92
                : Math.min(Math.max(maxHalfX, Math.max(maxHalfY, maxHalfZ)),
                        Math.abs(fwdLocalX) * maxHalfX + Math.abs(fwdLocalY) * maxHalfY + Math.abs(fwdLocalZ) * maxHalfZ) * 0.90;
        double lateralMax = Math.max(maxHalfX, Math.max(maxHalfY, maxHalfZ)) * 1.05;

        int slices = spec.slices();
        int grid = Math.min(MAX_GRID, spec.gridResolution());
        double t = volumes.time(i);
        Vec3 drift = spec.drift();
        Vec3 coreColor = spec.coreColor();
        Vec3 smokeColor = spec.smokeColor();
        double noiseScale = spec.noiseScale();
        double turbulence = spec.turbulence();
        double absorption = spec.absorption();
        double emission = spec.emission();
        double densityGain = (spec.density() * lifeDensity) / Math.max(1.0, slices * 0.34);
        double invSx = 1.0 / sx, invSy = 1.0 / sy, invSz = 1.0 / sz;
        double lb00 = b00 * invSx, lb01 = b01 * invSx, lb02 = b02 * invSx;
        double lb10 = b10 * invSy, lb11 = b11 * invSy, lb12 = b12 * invSy;
        double lb20 = b20 * invSz, lb21 = b21 * invSz, lb22 = b22 * invSz;
        double rightLx = rightX * lb00 + rightY * lb01 + rightZ * lb02;
        double rightLy = rightX * lb10 + rightY * lb11 + rightZ * lb12;
        double rightLz = rightX * lb20 + rightY * lb21 + rightZ * lb22;
        double upLx = upX * lb00 + upY * lb01 + upZ * lb02;
        double upLy = upX * lb10 + upY * lb11 + upZ * lb12;
        double upLz = upX * lb20 + upY * lb21 + upZ * lb22;
        double fwdLx = fwdX * lb00 + fwdY * lb01 + fwdZ * lb02;
        double fwdLy = fwdX * lb10 + fwdY * lb11 + fwdZ * lb12;
        double fwdLz = fwdX * lb20 + fwdY * lb21 + fwdZ * lb22;

        for (int sl = 0; sl < slices; sl++) {
            double sliceFrac = slices == 1 ? 0.0 : (sl / (double) (slices - 1)) * 2.0 - 1.0;
            // Farthest (+depthExtent * fwd) -> closest (-depthExtent * fwd)
            double depth = slices == 1 ? 0.0 : -sliceFrac * depthExtent;
            double sliceSpan = spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE
                    ? lateralMax * Math.sqrt(Math.max(0.2, 1.0 - sliceFrac * sliceFrac * 0.75))
                    : lateralMax * Math.sqrt(Math.max(0.35, 1.0 - sliceFrac * sliceFrac * 0.35));

            for (int gy = 0; gy < grid; gy++) {
                double v = ((gy / (double) (grid - 1)) * 2.0 - 1.0) * sliceSpan;
                for (int gx = 0; gx < grid; gx++) {
                    double u = ((gx / (double) (grid - 1)) * 2.0 - 1.0) * sliceSpan;
                    int idx = gy * grid + gx;

                    double relX = rightX * u + upX * v + fwdX * depth;
                    double relY = rightY * u + upY * v + fwdY * depth;
                    double relZ = rightZ * u + upZ * v + fwdZ * depth;
                    double wx = cx + relX;
                    double wy = cy + relY;
                    double wz = cz + relZ;

                    double lx = rightLx * u + upLx * v + fwdLx * depth;
                    double ly = rightLy * u + upLy * v + fwdLy * depth;
                    double lz = rightLz * u + upLz * v + fwdLz * depth;

                    double sampleDensity = evaluateDensity(
                            spec.shape(), rad, halfH, noiseScale, turbulence, spec.swirl(), drift, t, lx, ly, lz);
                    float alpha = (float) Math.clamp(sampleDensity * densityGain, 0.0, 0.92);

                    double lit = 1.0;
                    if (alpha > 0.01f && absorption > 0.0) {
                        double sunD = evaluateDensity(
                                spec.shape(), rad, halfH, noiseScale, turbulence, spec.swirl(), drift, t,
                                lx + rad * 0.28, ly + halfH * 0.35, lz + rad * 0.22);
                        lit = Math.exp(-absorption * sunD * 1.45);
                    }

                    double radialNorm = Math.hypot(Math.hypot(lx / rad, ly / Math.max(0.1, halfH)), lz / rad);
                    double hotFactor = Math.max(0.0, 1.0 - radialNorm * 1.25);
                    if (spec.shape() == VisualSpec.VolumeSmoke.Shape.PLUME
                            || spec.shape() == VisualSpec.VolumeSmoke.Shape.FUNNEL) {
                        double baseHeat = Math.clamp(1.0 - (ly + halfH) / Math.max(0.1, spec.height()), 0.0, 1.0);
                        hotFactor = Math.max(hotFactor, baseHeat * (1.0 - Math.min(1.0, Math.hypot(lx, lz) / rad)));
                    }
                    double emitBlend = Math.clamp(hotFactor * (emission / (1.0 + emission * 0.65)), 0.0, 1.0);
                    double shade = 0.32 + 0.68 * lit;

                    double cr = smokeColor.x() * shade * (1.0 - emitBlend) + coreColor.x() * emitBlend;
                    double cg = smokeColor.y() * shade * (1.0 - emitBlend) + coreColor.y() * emitBlend;
                    double cb = smokeColor.z() * shade * (1.0 - emitBlend) + coreColor.z() * emitBlend;

                    latX[idx] = (float) wx;
                    latY[idx] = (float) wy;
                    latZ[idx] = (float) wz;
                    latR[idx] = (float) Math.clamp(cr, 0.0, 1.0);
                    latG[idx] = (float) Math.clamp(cg, 0.0, 1.0);
                    latB[idx] = (float) Math.clamp(cb, 0.0, 1.0);
                    latA[idx] = alpha;
                }
            }

            for (int gy = 0; gy < grid - 1; gy++) {
                int row0 = gy * grid;
                int row1 = (gy + 1) * grid;
                for (int gx = 0; gx < grid - 1; gx++) {
                    int i0 = row0 + gx;
                    int i1 = row0 + gx + 1;
                    int i2 = row1 + gx + 1;
                    int i3 = row1 + gx;
                    if (latA[i0] < 0.002f && latA[i1] < 0.002f && latA[i2] < 0.002f && latA[i3] < 0.002f) {
                        continue;
                    }
                    out.appendQuad(
                            latX[i0], latY[i0], latZ[i0], latR[i0], latG[i0], latB[i0], latA[i0],
                            latX[i1], latY[i1], latZ[i1], latR[i1], latG[i1], latB[i1], latA[i1],
                            latX[i2], latY[i2], latZ[i2], latR[i2], latG[i2], latB[i2], latA[i2],
                            latX[i3], latY[i3], latZ[i3], latR[i3], latG[i3], latB[i3], latA[i3]
                    );
                }
            }
        }
    }

    static double evaluateDensity(
            VisualSpec.VolumeSmoke.Shape shape, double rad, double halfH,
            double noiseScale, double turbulence, Vec3 drift, double t,
            double lx, double ly, double lz
    ) {
        return evaluateDensity(shape, rad, halfH, noiseScale, turbulence, 0.0, drift, t, lx, ly, lz);
    }

    static double evaluateDensity(
            VisualSpec.VolumeSmoke.Shape shape, double rad, double halfH,
            double noiseScale, double turbulence, double swirl, Vec3 drift, double t,
            double lx, double ly, double lz
    ) {
        double shapeWeight = shapeField(shape, rad, halfH, lx, ly, lz);
        if (shapeWeight <= 1e-4) return 0.0;

        double sx = lx, sz = lz;
        if (Math.abs(swirl) > 1e-5 || shape == VisualSpec.VolumeSmoke.Shape.FUNNEL) {
            double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
            double twist = swirl * t - yFrac * (Math.PI * 2.4);
            double ct = Math.cos(twist), st = Math.sin(twist);
            sx = lx * ct - lz * st;
            sz = lx * st + lz * ct;
        }

        double nx = sx * noiseScale - drift.x() * t;
        double ny = ly * noiseScale - drift.y() * t;
        double nz = sz * noiseScale - drift.z() * t;

        int octaves = turbulence < 0.5 ? 2 : 3;
        if (turbulence > 1e-4) {
            double warpX = fbm(nx * 0.8 + 11.3, ny * 0.8 + 5.7, nz * 0.8 - 3.1, octaves) * 2.0 - 1.0;
            double warpZ = fbm(nx * 0.8 - 7.1, ny * 0.8 + 19.4, nz * 0.8 + 2.3, octaves) * 2.0 - 1.0;
            nx += warpX * turbulence;
            nz += warpZ * turbulence;
        }

        double noise = fbm(nx, ny, nz, octaves);
        double sculpted = Math.clamp((noise - 0.18) / 0.82, 0.0, 1.0);
        if (shape == VisualSpec.VolumeSmoke.Shape.FUNNEL) {
            double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
            double funnelRad = funnelRadius(rad, yFrac);
            double rFrac = Math.min(1.0, Math.hypot(lx, lz) / Math.max(0.05, funnelRad));
            double eyeOpening = Math.min(1.0, yFrac / 0.35);
            double innerWall = Math.clamp(
                    (rFrac - 0.18 * eyeOpening) / Math.max(0.16, 0.36 - 0.08 * eyeOpening),
                    0.15 * (1.0 - eyeOpening), 1.0);
            double eyewall = innerWall * (1.0 - 0.20 * rFrac * rFrac);
            double theta = Math.atan2(lz, lx);
            double spiralRib = 0.42 + 0.58 * (0.5 + 0.5 * Math.sin(2.0 * theta - yFrac * 11.5 - swirl * t * 0.85 + noise * 3.8));
            double tierMask = 0.58 + 0.42 * (0.5 + 0.5 * Math.sin(yFrac * 16.0 + theta - swirl * t * 0.45 + (sculpted - 0.5) * 3.2));
            return shapeWeight * eyewall * spiralRib * tierMask * (0.30 + 0.70 * sculpted);
        }
        return shapeWeight * (0.28 + 0.72 * sculpted);
    }

    private static double funnelRadius(double rad, double yFrac) {
        return rad * (0.11 + 0.91 * Math.pow(yFrac, 1.85));
    }

    private static double shapeField(VisualSpec.VolumeSmoke.Shape shape, double rad, double halfH,
                                     double lx, double ly, double lz) {
        double dNorm = switch (shape) {
            case SPHERE -> Math.hypot(Math.hypot(lx, ly), lz) / rad;
            case CYLINDER -> {
                double rNorm = Math.hypot(lx, lz) / rad;
                double hNorm = Math.abs(ly) / Math.max(0.05, halfH);
                yield Math.max(rNorm, hNorm);
            }
            case BOX -> {
                double ax = Math.abs(lx) / rad;
                double ay = Math.abs(ly) / Math.max(0.05, halfH);
                double az = Math.abs(lz) / rad;
                yield Math.max(ax, Math.max(ay, az));
            }
            case PLUME -> {
                double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
                double localRad = rad * (0.38 + 0.72 * yFrac);
                double rNorm = Math.hypot(lx, lz) / localRad;
                double endCap = Math.pow(Math.abs(ly) / Math.max(0.05, halfH), 2.2);
                yield Math.max(rNorm, endCap);
            }
            case FUNNEL -> {
                double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
                double localRad = funnelRadius(rad, yFrac);
                double rNorm = Math.hypot(lx, lz) / Math.max(0.05, localRad);
                double endCap = Math.pow(Math.abs(ly) / Math.max(0.05, halfH), 2.5);
                yield Math.max(rNorm, endCap);
            }
        };
        if (dNorm >= 1.0) return 0.0;
        double inv = 1.0 - dNorm;
        return inv * inv * (3.0 - 2.0 * inv);
    }

    private static double fbm(double x, double y, double z, int octaves) {
        double sum = 0.0;
        double amp = 0.54;
        double freq = 1.0;
        for (int o = 0; o < octaves; o++) {
            sum += valueNoise3(x * freq, y * freq, z * freq) * amp;
            freq *= 2.03;
            amp *= 0.48;
        }
        return sum;
    }

    private static double valueNoise3(double x, double y, double z) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        int iz = (int) Math.floor(z);
        double fx = smooth(x - ix);
        double fy = smooth(y - iy);
        double fz = smooth(z - iz);

        double c000 = hash01(ix, iy, iz);
        double c100 = hash01(ix + 1, iy, iz);
        double c010 = hash01(ix, iy + 1, iz);
        double c110 = hash01(ix + 1, iy + 1, iz);
        double c001 = hash01(ix, iy, iz + 1);
        double c101 = hash01(ix + 1, iy, iz + 1);
        double c011 = hash01(ix, iy + 1, iz + 1);
        double c111 = hash01(ix + 1, iy + 1, iz + 1);

        double x00 = c000 + (c100 - c000) * fx;
        double x10 = c010 + (c110 - c010) * fx;
        double x01 = c001 + (c101 - c001) * fx;
        double x11 = c011 + (c111 - c011) * fx;
        double y0 = x00 + (x10 - x00) * fy;
        double y1 = x01 + (x11 - x01) * fy;
        return y0 + (y1 - y0) * fz;
    }

    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double hash01(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 2147483647;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= (h >>> 16);
        return (h & 0x00FFFFFF) / (double) 0x01000000;
    }
}
