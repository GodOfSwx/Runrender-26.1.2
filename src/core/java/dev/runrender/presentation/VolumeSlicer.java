package dev.runrender.presentation;

import dev.runrender.model.Vec3;
import dev.runrender.model.VisualSpec;

import java.util.Arrays;

/**
 * Pure-JVM 3D volumetric smoke slicer rendering rigid world-space (local-axis) back-to-front
 * translucent quads with 3-octave value FBM noise, turbulence domain warp, Beer-Powder directional
 * absorption, and incandescent core/vein emission. Zero heap allocation on steady-state slice calls.
 */
public final class VolumeSlicer {
    private static final int MAX_GRID = 17;
    private static final float MIN_QUAD_ALPHA = 0.002f;
    private static final double MIN_SHAPE_WEIGHT = 1e-4;

    /** Reusable quad output holding quadCount * 4 vertices laid out in quad corner order (0, 1, 2, 3). */
    public static final class QuadOutput {
        private final boolean cameraRelative;
        private int quadCap;
        private int quadCount;
        private float[] x, y, z, r, g, b, a;

        /** World-space float positions for callers inspecting the slice lattice. */
        public QuadOutput(int initialQuads) {
            this(initialQuads, false);
        }

        /** Positions relative to the camera passed to sliceInto or sliceOverflow. Do not subtract it again. */
        public static QuadOutput cameraRelative(int initialQuads) {
            return new QuadOutput(initialQuads, true);
        }

        private QuadOutput(int initialQuads, boolean cameraRelative) {
            this.cameraRelative = cameraRelative;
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

    // MAX_GRID fits in one row mask. Index 0 and grid + 1 are empty sentinels.
    private final int[] active = new int[MAX_GRID + 2];
    private final double[] localX = new double[MAX_GRID * MAX_GRID];
    private final double[] localY = new double[MAX_GRID * MAX_GRID];
    private final double[] localZ = new double[MAX_GRID * MAX_GRID];
    private final double[] densities = new double[MAX_GRID * MAX_GRID];

    public void sliceInto(VolumeBuffer volumes, double camX, double camY, double camZ, QuadOutput out) {
        sliceInto(volumes, camX, camY, camZ, out, Integer.MAX_VALUE);
    }

    /** Bound scratch growth and stop evaluating subsequent slices once the caller's output is full. */
    public void sliceInto(VolumeBuffer volumes, double camX, double camY, double camZ, QuadOutput out, int maxQuads) {
        sliceRange(volumes, 0, camX, camY, camZ, out, maxQuads, false);
    }

    /** Cheap bounded fallback for the suffix not admitted by the raymarch pass. */
    public void sliceOverflow(VolumeBuffer volumes, int first, double camX, double camY, double camZ,
                              QuadOutput out, int maxQuads) {
        sliceRange(volumes, Math.clamp(first, 0, volumes.count()), camX, camY, camZ, out, maxQuads, true);
    }

    private void sliceRange(VolumeBuffer volumes, int first, double camX, double camY, double camZ,
                            QuadOutput out, int maxQuads, boolean lowDetail) {
        out.clear();
        int count = volumes.count() - first;
        if (count == 0 || maxQuads <= 0) return;

        if (count > sortOrder.length) {
            int newCap = Math.max(count, sortOrder.length * 2);
            sortOrder = new int[newCap];
            sortDistSq = new double[newCap];
        }
        for (int i = 0; i < count; i++) {
            int index = first + i;
            sortOrder[i] = index;
            double dx = volumes.x(index) - camX;
            double dy = volumes.y(index) - camY;
            double dz = volumes.z(index) - camZ;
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

        for (int s = 0; s < count && out.quadCount() < maxQuads; s++) {
            sliceSingle(volumes, sortOrder[s], camX, camY, camZ, out, maxQuads, lowDetail);
        }
    }

    private void sliceSingle(VolumeBuffer volumes, int i, double camX, double camY, double camZ, QuadOutput out, int maxQuads, boolean lowDetail) {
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
        // Translate the center in double precision before adding lattice offsets and
        // narrowing to float. At the world border a world-space float spans two blocks.
        if (out.cameraRelative) {
            cx = fwdX;
            cy = fwdY;
            cz = fwdZ;
        }
        double dist = Math.hypot(Math.hypot(fwdX, fwdY), fwdZ);
        if (dist < 1e-5) {
            fwdX = 0.0; fwdY = 0.0; fwdZ = 1.0;
        } else {
            fwdX /= dist; fwdY /= dist; fwdZ /= dist;
        }

        double rad = spec.radius();
        double halfH = spec.height() * 0.5;
        double localHalfY = (spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE
                || spec.shape() == VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL) ? rad : halfH;

        double[] rawBasis = volumes.rawBasis();
        int bo = i * 9;
        double b00 = rawBasis[bo],     b01 = rawBasis[bo + 1], b02 = rawBasis[bo + 2];
        double b10 = rawBasis[bo + 3], b11 = rawBasis[bo + 4], b12 = rawBasis[bo + 5];
        double b20 = rawBasis[bo + 6], b21 = rawBasis[bo + 7], b22 = rawBasis[bo + 8];

        // Choose primary & runner-up fixed local axes (X, Y, or Z):
        // slices stay rigidly locked in world/local space and cross-fade smoothly across 45-degree
        // diagonals so vanilla/Iris CPU fallback never exhibits a sudden 90-degree snap.
        double fwdLocalX = fwdX * b00 + fwdY * b01 + fwdZ * b02;
        double fwdLocalY = fwdX * b10 + fwdY * b11 + fwdZ * b12;
        double fwdLocalZ = fwdX * b20 + fwdY * b21 + fwdZ * b22;
        double absFx = Math.abs(fwdLocalX);
        double absFy = Math.abs(fwdLocalY);
        double absFz = Math.abs(fwdLocalZ);

        int axis1, axis2;
        double abs1, abs2, sign1, sign2;
        if (absFy >= absFx && absFy >= absFz) {
            axis1 = 1; abs1 = absFy; sign1 = fwdLocalY >= 0.0 ? 1.0 : -1.0;
            if (absFx >= absFz) { axis2 = 0; abs2 = absFx; sign2 = fwdLocalX >= 0.0 ? 1.0 : -1.0; }
            else { axis2 = 2; abs2 = absFz; sign2 = fwdLocalZ >= 0.0 ? 1.0 : -1.0; }
        } else if (absFx >= absFz) {
            axis1 = 0; abs1 = absFx; sign1 = fwdLocalX >= 0.0 ? 1.0 : -1.0;
            if (absFy >= absFz) { axis2 = 1; abs2 = absFy; sign2 = fwdLocalY >= 0.0 ? 1.0 : -1.0; }
            else { axis2 = 2; abs2 = absFz; sign2 = fwdLocalZ >= 0.0 ? 1.0 : -1.0; }
        } else {
            axis1 = 2; abs1 = absFz; sign1 = fwdLocalZ >= 0.0 ? 1.0 : -1.0;
            if (absFx >= absFy) { axis2 = 0; abs2 = absFx; sign2 = fwdLocalX >= 0.0 ? 1.0 : -1.0; }
            else { axis2 = 1; abs2 = absFy; sign2 = fwdLocalY >= 0.0 ? 1.0 : -1.0; }
        }

        double ratio = abs1 > 1e-6 ? abs2 / abs1 : 0.0;
        double crossBlend = ratio > 0.78 ? smooth((ratio - 0.78) / 0.22) * 0.5 : 0.0;

        int slices = lowDetail ? Math.min(5, spec.slices()) : spec.slices();
        int grid = Math.min(lowDetail ? 4 : MAX_GRID, spec.gridResolution());
        double t = volumes.time(i);
        double densityGain = (spec.density() * lifeDensity) / Math.max(1.0, slices * 0.34);

        int subSlices = crossBlend > 0.01 ? Math.max(4, (slices * 2) / 3) : slices;
        boolean sampleRing = grid <= 4 && spec.shape() == VisualSpec.VolumeSmoke.Shape.TORUS
                && missesTorus(rad, halfH, axis1, subSlices, grid)
                && (crossBlend <= 0.01 || missesTorus(rad, halfH, axis2, subSlices, grid));
        if (crossBlend > 0.01) {
            emitAxisStack(spec, rad, halfH, localHalfY, cx, cy, cz, sx, sy, sz,
                    b00, b01, b02, b10, b11, b12, b20, b21, b22,
                    axis2, sign2, subSlices, grid, sampleRing, t, densityGain * crossBlend * (slices / (double) subSlices), out, maxQuads);
            if (out.quadCount() == maxQuads) return;
            emitAxisStack(spec, rad, halfH, localHalfY, cx, cy, cz, sx, sy, sz,
                    b00, b01, b02, b10, b11, b12, b20, b21, b22,
                    axis1, sign1, subSlices, grid, sampleRing, t, densityGain * (1.0 - crossBlend) * (slices / (double) subSlices), out, maxQuads);
        } else {
            emitAxisStack(spec, rad, halfH, localHalfY, cx, cy, cz, sx, sy, sz,
                    b00, b01, b02, b10, b11, b12, b20, b21, b22,
                    axis1, sign1, slices, grid, sampleRing, t, densityGain, out, maxQuads);
        }
    }

    // Geometry only: a fade, low density or noise must never switch sampling modes.
    // Coarse grids have just two absolute coordinates per axis: the outer edge and 0 or 1/3.
    private static boolean missesTorus(double rad, double halfH, int axis, int slices, int grid) {
        double inner = grid == 3 ? 0 : rad / 3;
        if (axis == 1) {
            // Closest to the .64r centerline: (0,r) for grid3, (r/3,r/3) for grid4.
            double y = (slices & 1) != 0 ? 0 : .94 * halfH / (slices - 1);
            return shapeField(VisualSpec.VolumeSmoke.Shape.TORUS, rad, halfH, inner, y, grid == 3 ? rad : inner)
                    <= MIN_SHAPE_WEIGHT;
        }
        double y = grid == 3 ? 0 : halfH / 3;
        for (int sl = 0; sl < (slices + 1) / 2; sl++) {
            double w = (1 - 2.0 * sl / (slices - 1)) * .94 * rad;
            if (shapeField(VisualSpec.VolumeSmoke.Shape.TORUS, rad, halfH, inner, y, w) > MIN_SHAPE_WEIGHT
                    || shapeField(VisualSpec.VolumeSmoke.Shape.TORUS, rad, halfH, rad, y, w) > MIN_SHAPE_WEIGHT) return false;
        }
        return true;
    }

    private void emitAxisStack(
            VisualSpec.VolumeSmoke spec, double rad, double halfH, double localHalfY,
            double cx, double cy, double cz, double sx, double sy, double sz,
            double b00, double b01, double b02, double b10, double b11, double b12, double b20, double b21, double b22,
            int sliceAxis, double axisSign, int slices, int grid, boolean sampleRing, double t, double densityGain, QuadOutput out, int maxQuads
    ) {
        Vec3 drift = spec.drift();
        double noiseScale = spec.noiseScale();
        double turbulence = spec.turbulence();
        double absorption = spec.absorption();
        Vec3 coreColor = spec.coreColor();
        Vec3 smokeColor = spec.smokeColor();
        double emission = spec.emission();
        // Only defer expensive heat samples on sparse shapes. Dense stacks keep eager shading.
        boolean defer = spec.shape() == VisualSpec.VolumeSmoke.Shape.TORUS
                || spec.shape() == VisualSpec.VolumeSmoke.Shape.GALAXY
                || spec.shape() == VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL;

        double uExtent = rad;
        double vExtent = sliceAxis == 1 ? rad : localHalfY;
        double wExtent = (sliceAxis == 1 ? localHalfY : rad) * 0.94;
        boolean sphericalSpan = spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE
                || spec.shape() == VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL;

        double ringHalfWidth = 0;
        if (sampleRing) {
            // Reuse one 3x3 patch per slice at most, in opposite pairs from far to near.
            // Columns sample both tube edges and its center, never bridging the hole.
            grid = 3;
            slices &= ~1;
            double tube = Math.min(rad * .36, Math.max(.1, halfH));
            ringHalfWidth = sliceAxis == 1 ? tube : Math.min(halfH, tube);
        }
        for (int sl = 0; sl < slices; sl++) {
            double sliceFrac = slices == 1 ? 0.0 : (sl / (double) (slices - 1)) * 2.0 - 1.0;
            // Farthest (+axisSign * wExtent) -> closest (-axisSign * wExtent) in fixed local space
            double wCoord = slices == 1 ? 0.0 : -sliceFrac * axisSign * wExtent;
            double spanMul = sphericalSpan
                    ? Math.sqrt(Math.max(0.22, 1.0 - sliceFrac * sliceFrac * 0.78))
                    : 1.0;
            double sliceU = uExtent * spanMul;
            double sliceV = vExtent * spanMul;

            for (int gy = 0; gy < grid; gy++) {
                int deferredMask = 0;
                double vCoord = ((gy / (double) (grid - 1)) * 2.0 - 1.0) * sliceV;
                double ringU = 0, ringW = 0;
                if (sampleRing) {
                    double angle = ((sl & ~1) + gy) * Math.PI / slices;
                    ringU = (sl % 2 == 0 ? 1 : -1) * Math.sin(angle);
                    ringW = axisSign * Math.cos(angle);
                }
                for (int gx = 0; gx < grid; gx++) {
                    double uCoord = ((gx / (double) (grid - 1)) * 2.0 - 1.0) * sliceU;
                    int idx = gy * grid + gx;

                    double lx, ly, lz;
                    if (sampleRing) {
                        double offset = (gx - 1) * ringHalfWidth;
                        double radius = rad * .64 + (sliceAxis == 1 ? offset : 0);
                        lx = (sliceAxis == 0 ? ringW : ringU) * radius;
                        ly = sliceAxis == 1 ? 0 : offset;
                        lz = (sliceAxis == 0 ? ringU : ringW) * radius;
                    } else if (sliceAxis == 1) {
                        lx = uCoord;
                        ly = wCoord;
                        lz = vCoord;
                    } else if (sliceAxis == 0) {
                        lx = wCoord;
                        ly = vCoord;
                        lz = uCoord;
                    } else {
                        lx = uCoord;
                        ly = vCoord;
                        lz = wCoord;
                    }

                    double wsx = lx * sx, wsy = ly * sy, wsz = lz * sz;
                    double wx = cx + b00 * wsx + b10 * wsy + b20 * wsz;
                    double wy = cy + b01 * wsx + b11 * wsy + b21 * wsz;
                    double wz = cz + b02 * wsx + b12 * wsy + b22 * wsz;

                    double sampleDensity = evaluateDensity(
                            spec.shape(), rad, halfH, noiseScale, turbulence, spec.swirl(), drift, t, lx, ly, lz);
                    float alpha = (float) Math.clamp(sampleDensity * densityGain, 0.0, 0.92);

                    double lit = 1.0;
                    if (alpha > 0.01f && absorption > 0.0) {
                        double sunD = evaluateDensity(
                                spec.shape(), rad, halfH, noiseScale, turbulence, spec.swirl(), drift, t,
                                lx + rad * 0.26, ly + halfH * 0.34, lz + rad * 0.20);
                        double beer = Math.exp(-absorption * sunD * 1.55);
                        double powder = 1.0 - Math.exp(-sampleDensity * 2.4);
                        lit = beer * (0.48 + 0.52 * powder);
                    }

                    latX[idx] = (float) wx;
                    latY[idx] = (float) wy;
                    latZ[idx] = (float) wz;
                    latA[idx] = alpha;
                    if (defer && alpha < MIN_QUAD_ALPHA) {
                        deferredMask |= 1 << gx;
                        localX[idx] = lx;
                        localY[idx] = ly;
                        localZ[idx] = lz;
                        densities[idx] = sampleDensity;
                    } else {
                        shadePoint(idx, spec, rad, halfH, t, lx, ly, lz, sampleDensity, lit,
                                coreColor, smokeColor, emission);
                    }
                }
                if (defer) active[gy + 1] = ((1 << grid) - 1) & ~deferredMask;
            }

            // A cell survives when any corner is visible. Its other corners still contribute
            // RGB even at zero alpha. A one-row/column halo includes precisely the missing
            // vertices touched by emitted cells, and their alpha never triggers sun sampling.
            if (defer) {
                active[grid + 1] = 0;
                for (int gy = 0; gy < grid; gy++) {
                    int rows = active[gy] | active[gy + 1] | active[gy + 2];
                    int halo = (rows | rows << 1 | rows >>> 1) & ((1 << grid) - 1) & ~active[gy + 1];
                    for (; halo != 0; halo &= halo - 1) {
                        int idx = gy * grid + Integer.numberOfTrailingZeros(halo);
                        shadePoint(idx, spec, rad, halfH, t, localX[idx], localY[idx], localZ[idx], densities[idx],
                                1.0, coreColor, smokeColor, emission);
                    }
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
                    if (latA[i0] < MIN_QUAD_ALPHA && latA[i1] < MIN_QUAD_ALPHA
                            && latA[i2] < MIN_QUAD_ALPHA && latA[i3] < MIN_QUAD_ALPHA) {
                        continue;
                    }
                    out.appendQuad(
                            latX[i0], latY[i0], latZ[i0], latR[i0], latG[i0], latB[i0], latA[i0],
                            latX[i1], latY[i1], latZ[i1], latR[i1], latG[i1], latB[i1], latA[i1],
                            latX[i2], latY[i2], latZ[i2], latR[i2], latG[i2], latB[i2], latA[i2],
                            latX[i3], latY[i3], latZ[i3], latR[i3], latG[i3], latB[i3], latA[i3]
                    );
                    if (out.quadCount() == maxQuads) return;
                }
            }
        }
    }

    private void shadePoint(int idx, VisualSpec.VolumeSmoke spec, double rad, double halfH, double t,
                            double lx, double ly, double lz, double sampleDensity, double lit,
                            Vec3 coreColor, Vec3 smokeColor, double emission) {
        double hotFactor = evaluateHeatFactor(spec.shape(), rad, halfH, spec.swirl(), t, lx, ly, lz, sampleDensity);
        double emitBlend = Math.clamp(hotFactor * (emission / (1.0 + emission * 0.55)), 0.0, 1.0);
        double shade = 0.24 + 0.76 * lit;

        // 3-stop shading: shadowed dark folds -> mid translucent tint -> incandescent hot core/veins
        double midR = smokeColor.x() * shade;
        double midG = smokeColor.y() * shade;
        double midB = smokeColor.z() * shade;
        double hotBoost = emitBlend * emitBlend * Math.min(0.45, Math.max(0.0, emission - 0.7) * 0.35);
        double cr = midR * (1.0 - emitBlend) + coreColor.x() * emitBlend + hotBoost;
        double cg = midG * (1.0 - emitBlend) + coreColor.y() * emitBlend + hotBoost;
        double cb = midB * (1.0 - emitBlend) + coreColor.z() * emitBlend + hotBoost;

        latR[idx] = (float) Math.clamp(cr, 0.0, 1.0);
        latG[idx] = (float) Math.clamp(cg, 0.0, 1.0);
        latB[idx] = (float) Math.clamp(cb, 0.0, 1.0);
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
        if (shapeWeight <= MIN_SHAPE_WEIGHT) return 0.0;

        double sx = lx, sy = ly, sz = lz;
        if (shape == VisualSpec.VolumeSmoke.Shape.TORUS) {
            // Poloidal rolling coordinates around the torus tube cross-section (true smoke-ring fluid roll)
            double majorR = rad * 0.64;
            double rXZ = Math.hypot(lx, lz);
            double theta = Math.atan2(lz, lx);
            double dr = rXZ - majorR;
            double roll = -swirl * t;
            double cr = Math.cos(roll), sr = Math.sin(roll);
            double rolledR = dr * cr - ly * sr;
            double rolledY = dr * sr + ly * cr;
            double newR = Math.max(0.01, majorR + rolledR);
            sx = Math.cos(theta) * newR;
            sy = rolledY;
            sz = Math.sin(theta) * newR;
        } else if (shape == VisualSpec.VolumeSmoke.Shape.GALAXY) {
            double rNorm = Math.hypot(lx, lz) / Math.max(0.05, rad);
            double twist = swirl * t - Math.log(1.0 + rNorm * 3.8) * 2.4;
            double ct = Math.cos(twist), st = Math.sin(twist);
            sx = lx * ct - lz * st;
            sz = lx * st + lz * ct;
        } else if (shape == VisualSpec.VolumeSmoke.Shape.AURA) {
            double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
            double twist = swirl * t - yFrac * (Math.PI * 1.15);
            double ct = Math.cos(twist), st = Math.sin(twist);
            sx = lx * ct - lz * st;
            sz = lx * st + lz * ct;
        } else if (Math.abs(swirl) > 1e-5 || shape == VisualSpec.VolumeSmoke.Shape.FUNNEL) {
            double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
            double twist = swirl * t - yFrac * (Math.PI * 2.4);
            double ct = Math.cos(twist), st = Math.sin(twist);
            sx = lx * ct - lz * st;
            sz = lx * st + lz * ct;
        }

        // Vertically stretch noise for rising plasma flame tongues on AURA
        double yNoiseMul = shape == VisualSpec.VolumeSmoke.Shape.AURA ? 0.42 : 1.0;
        double xzNoiseMul = shape == VisualSpec.VolumeSmoke.Shape.AURA ? 1.15 : 1.0;
        double nx = sx * noiseScale * xzNoiseMul - drift.x() * t;
        double ny = sy * noiseScale * yNoiseMul - drift.y() * t;
        double nz = sz * noiseScale * xzNoiseMul - drift.z() * t;

        int octaves = turbulence < 0.5 ? 2 : 3;
        if (turbulence > 1e-4) {
            double warpX = fbm(nx * 0.8 + 11.3, ny * 0.8 + 5.7, nz * 0.8 - 3.1, octaves) * 2.0 - 1.0;
            double warpY = fbm(nx * 0.8 + 3.9, ny * 0.8 - 9.2, nz * 0.8 + 13.7, octaves) * 2.0 - 1.0;
            double warpZ = fbm(nx * 0.8 - 7.1, ny * 0.8 + 19.4, nz * 0.8 + 2.3, octaves) * 2.0 - 1.0;
            nx += warpX * turbulence;
            ny += warpY * turbulence * 0.65;
            nz += warpZ * turbulence;
        }

        double noise = fbm(nx, ny, nz, octaves);
        double sculpted = Math.clamp((noise - 0.16) / 0.84, 0.0, 1.0);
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
        if (shape == VisualSpec.VolumeSmoke.Shape.TORUS) {
            double majorR = rad * 0.64;
            double rXZ = Math.hypot(lx, lz);
            double phi = Math.atan2(ly, rXZ - majorR);
            double theta = Math.atan2(lz, lx);
            double billow = 0.35 + 0.65 * (0.5 + 0.5 * Math.sin(phi * 3.0 + theta * 5.0 - swirl * t * 1.4 + noise * 4.2));
            return shapeWeight * billow * (0.24 + 0.76 * sculpted);
        }
        if (shape == VisualSpec.VolumeSmoke.Shape.GALAXY) {
            double rXZ = Math.hypot(lx, lz);
            double rNorm = rXZ / Math.max(0.05, rad);
            double theta = Math.atan2(lz, lx);
            double bulge = Math.exp(-(rNorm * rNorm * 11.0 + (ly * ly) / Math.max(0.04, halfH * halfH * 0.42)));
            double armPhase = 3.0 * theta - 5.2 * Math.log(1.0 + rNorm * 3.8) + swirl * t * 1.2 + (noise - 0.5) * 1.9;
            double armWave = 0.5 + 0.5 * Math.cos(armPhase);
            double armMask = Math.pow(armWave, 2.3) * Math.exp(-rNorm * 0.85) * Math.clamp(rNorm * 3.5, 0.0, 1.0);
            double discHeight = Math.exp(-(ly * ly) / Math.max(0.02, halfH * halfH * (0.22 + 0.25 * (1.0 - rNorm))));
            double field = Math.clamp(bulge * 1.15 + armMask * discHeight * 1.15, 0.0, 1.0);
            return shapeWeight * field * (0.32 + 0.68 * sculpted);
        }
        if (shape == VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL) {
            double rNorm = Math.hypot(Math.hypot(lx, ly), lz) / Math.max(0.05, rad);
            // Rayleigh-Taylor outward fingers warping the thin hollow shockfront shell
            double targetR = 0.74 + (noise - 0.5) * 0.24;
            double shellDist = Math.abs(rNorm - targetR) / 0.22;
            if (shellDist >= 1.0) return 0.0;
            double shellProfile = (1.0 - shellDist);
            shellProfile = shellProfile * shellProfile * (3.0 - 2.0 * shellProfile);
            double ridge = 1.0 - Math.abs(noise * 2.0 - 1.0);
            return shellProfile * (0.30 + 0.70 * Math.pow(ridge, 1.6));
        }
        if (shape == VisualSpec.VolumeSmoke.Shape.AURA) {
            double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
            double outerRad = auraOuterRadius(rad, yFrac);
            double rFrac = Math.min(1.2, Math.hypot(lx, lz) / Math.max(0.05, outerRad));
            // Hollow eye around character body so entity/camera stays clearly visible inside
            double eyeFactor = 1.0 - Math.clamp((yFrac - 0.68) / 0.28, 0.0, 1.0);
            double innerWall = Math.clamp((rFrac - 0.26 * eyeFactor) / Math.max(0.16, 0.28), 0.0, 1.0);
            innerWall = innerWall * innerWall * (3.0 - 2.0 * innerWall);
            double innerMask = 1.0 - eyeFactor * (1.0 - innerWall);
            double theta = Math.atan2(lz, lx);
            double flutes = 0.36 + 0.64 * (0.5 + 0.5 * Math.sin(
                    6.0 * theta - yFrac * 5.2 - swirl * t * 1.3 + (noise - 0.5) * 4.2));
            double tipErode = Math.clamp((noise - 0.16 - yFrac * 0.32) * 1.85, 0.0, 1.0);
            return shapeWeight * innerMask * flutes * (0.22 + 0.78 * tipErode);
        }
        return shapeWeight * (0.28 + 0.72 * sculpted);
    }

    private static double evaluateHeatFactor(
            VisualSpec.VolumeSmoke.Shape shape, double rad, double halfH,
            double swirl, double t, double lx, double ly, double lz, double sampleDensity
    ) {
        return switch (shape) {
            case TORUS -> {
                double majorR = rad * 0.64;
                double tubeR = Math.min(rad * 0.36, Math.max(0.1, halfH));
                double tubeDist = Math.hypot(Math.hypot(lx, lz) - majorR, ly) / Math.max(0.05, tubeR);
                double innerCore = Math.max(0.0, 1.0 - tubeDist * 1.28);
                double vein = Math.pow(Math.clamp(1.0 - Math.abs(sampleDensity * 1.8 - 0.65), 0.0, 1.0), 3.0) * 0.65;
                yield Math.clamp(innerCore + vein * innerCore, 0.0, 1.0);
            }
            case GALAXY -> {
                double rNorm = Math.hypot(lx, lz) / Math.max(0.05, rad);
                double core = Math.exp(-(rNorm * rNorm * 14.0 + (ly * ly) / Math.max(0.03, halfH * halfH * 0.35)));
                double theta = Math.atan2(lz, lx);
                double armRidge = Math.pow(0.5 + 0.5 * Math.cos(3.0 * theta - 5.2 * Math.log(1.0 + rNorm * 3.8) + swirl * t * 1.2), 5.0);
                yield Math.clamp(core * 1.25 + armRidge * (1.0 - rNorm * 0.65) * 0.58, 0.0, 1.0);
            }
            case SHOCK_SHELL -> {
                double rNorm = Math.hypot(Math.hypot(lx, ly), lz) / Math.max(0.05, rad);
                double shockRim = Math.exp(-Math.pow((rNorm - 0.74) / 0.14, 2.0));
                yield Math.clamp(shockRim * (0.45 + 0.55 * sampleDensity), 0.0, 1.0);
            }
            case AURA -> {
                double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
                double outerRad = auraOuterRadius(rad, yFrac);
                double rFrac = Math.hypot(lx, lz) / Math.max(0.05, outerRad);
                double innerSheath = Math.exp(-Math.pow((rFrac - 0.44) / 0.22, 2.0));
                double footSurge = Math.exp(-yFrac * 5.2) * (1.0 - Math.min(1.0, rFrac * 0.85));
                yield Math.clamp(innerSheath * (0.55 + 0.55 * sampleDensity) + footSurge * 0.85, 0.0, 1.0);
            }
            default -> {
                double radialNorm = Math.hypot(Math.hypot(lx / rad, ly / Math.max(0.1, halfH)), lz / rad);
                double hot = Math.max(0.0, 1.0 - radialNorm * 1.25);
                if (shape == VisualSpec.VolumeSmoke.Shape.PLUME || shape == VisualSpec.VolumeSmoke.Shape.FUNNEL) {
                    double baseHeat = Math.clamp(1.0 - (ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
                    hot = Math.max(hot, baseHeat * (1.0 - Math.min(1.0, Math.hypot(lx, lz) / rad)));
                }
                yield hot;
            }
        };
    }

    private static double funnelRadius(double rad, double yFrac) {
        return rad * (0.11 + 0.91 * Math.pow(yFrac, 1.85));
    }

    private static double auraOuterRadius(double rad, double yFrac) {
        double y = Math.clamp(yFrac, 0.0, 1.0);
        return rad * (0.84 * (1.0 - 0.56 * y * y) + 0.20 * Math.exp(-y * 7.0));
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
            case TORUS -> {
                double majorR = rad * 0.64;
                double tubeR = Math.min(rad * 0.36, Math.max(0.1, halfH));
                double dr = Math.hypot(lx, lz) - majorR;
                yield Math.hypot(dr, ly) / Math.max(0.05, tubeR);
            }
            case GALAXY -> {
                double rNorm = Math.hypot(lx, lz) / rad;
                double hNorm = Math.abs(ly) / Math.max(0.05, halfH);
                yield Math.hypot(rNorm, hNorm * 0.85);
            }
            case SHOCK_SHELL -> {
                double rNorm = Math.hypot(Math.hypot(lx, ly), lz) / rad;
                yield rNorm > 1.02 ? 1.0 : Math.abs(rNorm - 0.74) / 0.34;
            }
            case AURA -> {
                double yFrac = Math.clamp((ly + halfH) / Math.max(0.1, halfH * 2.0), 0.0, 1.0);
                double localRad = auraOuterRadius(rad, yFrac);
                double rNorm = Math.hypot(lx, lz) / Math.max(0.05, localRad);
                double botCap = yFrac < 0.08 ? (1.0 - yFrac / 0.08) : 0.0;
                double topCap = yFrac > 0.74 ? ((yFrac - 0.74) / 0.26) : 0.0;
                yield Math.max(rNorm, Math.max(botCap, topCap));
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
