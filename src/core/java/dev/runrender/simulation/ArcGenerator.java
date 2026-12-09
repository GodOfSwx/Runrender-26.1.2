package dev.runrender.simulation;

import dev.runrender.model.BlendMode;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.ArcBuffer;

/** Deterministic, zero-allocation generator emitting fractal branching electric arcs into ArcBuffer. */
final class ArcGenerator {
    private static final int MAX_SEGMENTS = 64;
    private static final double TAU = Math.PI * 2.0;
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    private final double[] startTmp = new double[3];
    private final double[] endTmp = new double[3];
    private final double[] d0Tmp = new double[3];
    private final double[] d1Tmp = new double[3];
    private final double[] uTmp = new double[3];
    private final double[] vTmp = new double[3];
    private final double[] tanTmp = new double[3];
    private final double[] binTmp = new double[3];
    private final double[] forkAttachTmp = new double[3];
    private final double[] forkDirTmp = new double[3];
    private final double[] forkEndTmp = new double[3];
    private final double[] subAttachTmp = new double[3];
    private final double[] subDirTmp = new double[3];
    private final double[] subEndTmp = new double[3];
    private final double[] walkU = new double[MAX_SEGMENTS + 1];
    private final double[] walkV = new double[MAX_SEGMENTS + 1];

    void appendArcs(
            int elementSlot, int phaseVisit,
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            double posX, double posY, double posZ,
            double sx, double sy, double sz, double[] basis,
            double age, float r, float g, float b, float a,
            ArcBuffer out
    ) {
        double uniScale = spec.distribution() == VisualSpec.Arc.Distribution.AXIAL
                ? Math.min(Math.abs(sx), Math.abs(sy))
                : (Math.abs(sx) + Math.abs(sy) + Math.abs(sz)) / 3.0;
        if (a <= 1e-4f || uniScale < 1e-6 || (Math.abs(sx) + Math.abs(sy) + Math.abs(sz)) < 1e-6) return;

        boolean additive = mat.blend() == BlendMode.ADDITIVE;
        float coreRatio = (float) spec.coreRatio();
        double baseWidth = spec.width() * spec.glowWidth() * uniScale;
        double freq = spec.pulseFrequency();
        int segs = spec.segments();
        int count = spec.arcCount();

        for (int arcIdx = 0; arcIdx < count; arcIdx++) {
            if (spec.distribution() == VisualSpec.Arc.Distribution.RADIAL) {
                emitRadialArc(spec, mat, elementSlot, phaseVisit, arcIdx, age, additive, coreRatio,
                        posX, posY, posZ, sx, sy, sz, basis, baseWidth, r, g, b, a, out);
                continue;
            }
            int pulseIdx;
            double tau;
            double strikeIntensity;
            if (freq <= 0.0) {
                pulseIdx = 0;
                tau = 0.5;
                strikeIntensity = 1.0;
            } else {
                double stagger = toUnit01(hash(spec.seed(), arcIdx, 0, 79));
                double phase = Math.max(0.0, age) * freq + stagger;
                pulseIdx = (int) Math.floor(phase);
                tau = phase - pulseIdx;
                double wave = Math.sin(Math.PI * tau);
                strikeIntensity = wave <= 0.0 ? 0.0 : Math.pow(wave, 0.42);
            }
            if (strikeIntensity <= 0.02) continue;

            float strikeAlpha = (float) Math.clamp(a * strikeIntensity, 0.0, 1.0);
            int mainArcId = arcIdx * 3;
            boolean hasFork = segs >= 2
                    && toUnit01(hash(spec.seed(), arcIdx, pulseIdx, 500)) < spec.forkChance();
            int attachNode = hasFork
                    ? Math.clamp(1 + (int) Math.floor(toUnit01(hash(spec.seed(), arcIdx, pulseIdx, 501)) * (segs - 1)),
                    1, segs - 1)
                    : -1;

            double chordLen;
            if (spec.distribution() == VisualSpec.Arc.Distribution.SPHERE && spec.surfaceFollow()) {
                chordLen = emitSurfaceArc(spec, mat, elementSlot, phaseVisit, arcIdx, mainArcId, pulseIdx,
                        additive, coreRatio, posX, posY, posZ, sx, sy, sz, basis,
                        baseWidth, r, g, b, strikeAlpha, tau, attachNode, out);
            } else {
                fillChordEndpoints(spec, arcIdx, pulseIdx);
                double dx = endTmp[0] - startTmp[0];
                double dy = endTmp[1] - startTmp[1];
                double dz = endTmp[2] - startTmp[2];
                chordLen = Math.hypot(Math.hypot(dx, dy), dz);
                if (chordLen < 1e-4) continue;
                emitChordStrip(spec.seed(), arcIdx, mainArcId, pulseIdx, elementSlot, phaseVisit,
                        additive, false, mat.texture(), coreRatio, spec.jitter(),
                        startTmp, endTmp, segs, attachNode, false,
                        posX, posY, posZ, sx, sy, sz, basis,
                        baseWidth, r, g, b, strikeAlpha, tau, out);
            }

            if (hasFork && chordLen > 1e-4) {
                emitForkHierarchy(spec, mat, elementSlot, phaseVisit, arcIdx, mainArcId, pulseIdx,
                        additive, coreRatio, chordLen, posX, posY, posZ, sx, sy, sz, basis,
                        baseWidth, r, g, b, strikeAlpha, tau, out);
            }
        }
    }

    private void emitRadialArc(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat, int elementSlot, int phaseVisit, int arcIdx, double age,
            boolean additive, float coreRatio, double posX, double posY, double posZ,
            double sx, double sy, double sz, double[] basis, double baseWidth,
            float r, float g, float b, float alpha, ArcBuffer out
    ) {
        long seed = spec.seed();
        int segments = spec.segments();
        int arcId = arcIdx * 3;
        double azimuth = arcIdx * GOLDEN_ANGLE + toUnit01(hash(seed, 0, 0, 41)) * TAU;
        double ny = 1.0 - 2.0 * (arcIdx + 0.5) / spec.arcCount();
        double lateral = Math.sqrt(1.0 - ny * ny);
        double nx = Math.cos(azimuth) * lateral;
        double nz = Math.sin(azimuth) * lateral;
        orthonormalFrame(nx, ny, nz, uTmp, vTmp);

        double time = age * spec.pulseFrequency() * TAU;
        double phase = time + toUnit01(hash(seed, arcIdx, 0, 79)) * TAU;
        double energy = 0.90 + 0.10 * Math.sin(phase);
        double span = spec.maxRadius() - spec.minRadius();
        boolean fork = segments >= 2 && toUnit01(hash(seed, arcIdx, 0, 500)) < spec.forkChance();
        int attachNode = segments / 2;
        var rim = spec.surfaceColor();
        float rimR = rim == null || !spec.surfaceFollow() ? r : (float) Math.clamp(rim.x(), 0.0, 1.0);
        float rimG = rim == null || !spec.surfaceFollow() ? g : (float) Math.clamp(rim.y(), 0.0, 1.0);
        float rimB = rim == null || !spec.surfaceFollow() ? b : (float) Math.clamp(rim.z(), 0.0, 1.0);

        // The endpoints and strip identity survive every pulse. Only the interior nodes move.
        int strip = out.beginStrip(elementSlot, phaseVisit, arcId, 0, additive, false, mat.texture(), coreRatio);
        for (int k = 0; k <= segments; k++) {
            double t = (double) k / segments;
            double radius = lerp(spec.minRadius(), spec.maxRadius(), t);
            double wiggle = k == 0 || k == segments ? 0.0 : span * spec.jitter() * Math.sin(Math.PI * t);
            double du = wiggle * (0.55 * toSigned(hash(seed, arcIdx, k, 61)) + 0.32 * Math.sin(phase * 0.48 + k));
            double dv = wiggle * (0.55 * toSigned(hash(seed, arcIdx, k, 62)) + 0.32 * Math.cos(phase * 0.56 - k));
            double maxWiggle = Math.sqrt(Math.max(0.0, spec.maxRadius() * spec.maxRadius() - radius * radius));
            double lateralLength = Math.hypot(du, dv);
            if (lateralLength > maxWiggle) {
                du *= maxWiggle / lateralLength;
                dv *= maxWiggle / lateralLength;
            }
            double x = nx * radius + du * uTmp[0] + dv * vTmp[0];
            double y = ny * radius + du * uTmp[1] + dv * vTmp[1];
            double z = nz * radius + du * uTmp[2] + dv * vTmp[2];
            if (fork && k == attachNode) {
                forkAttachTmp[0] = x;
                forkAttachTmp[1] = y;
                forkAttachTmp[2] = z;
                forkDirTmp[0] = nx;
                forkDirTmp[1] = ny;
                forkDirTmp[2] = nz;
            }
            double tint = Math.max(0.0, (t - 0.75) * 4.0);
            double brightness = 0.82 + 0.18 * Math.cos(phase - t * TAU);
            float width = (float) (baseWidth * (0.74 + 0.32 * tint) * (0.90 + brightness * 0.10));
            float opacity = (float) (alpha * (tint + (1.0 - tint) * brightness));
            emitTransformedNode(out, strip, x, y, z, posX, posY, posZ, sx, sy, sz, basis, width,
                    (float) lerp(r, rimR, tint), (float) lerp(g, rimG, tint), (float) lerp(b, rimB, tint), opacity);
        }

        if (spec.surfaceFollow()) {
            double turn = toUnit01(hash(seed, arcIdx, 0, 90)) * TAU;
            double cu = Math.cos(turn), sv = Math.sin(turn);
            double tx = cu * uTmp[0] + sv * vTmp[0];
            double ty = cu * uTmp[1] + sv * vTmp[1];
            double tz = cu * uTmp[2] + sv * vTmp[2];
            double extent = spec.surfaceSpan() * (0.84 + 0.16 * Math.sin(phase));
            int surfaceSegments = Math.max(3, segments / 2);
            double radius = spec.maxRadius();
            for (int k = 1; k <= surfaceSegments; k++) {
                double t = (double) k / surfaceSegments;
                double c = Math.cos(t * extent), s = Math.sin(t * extent);
                float width = (float) (baseWidth * (0.68 - 0.48 * t));
                float opacity = (float) (alpha * energy * (1.0 - t));
                emitTransformedNode(out, strip, radius * (nx * c + tx * s), radius * (ny * c + ty * s),
                        radius * (nz * c + tz * s), posX, posY, posZ, sx, sy, sz, basis, width, rimR, rimG, rimB, opacity);
            }
        }

        if (fork) {
            emitForkHierarchy(spec, mat, elementSlot, phaseVisit, arcIdx, arcId, 0, additive, coreRatio, span,
                    posX, posY, posZ, sx, sy, sz, basis, baseWidth, r, g, b,
                    (float) (alpha * energy), 0.50 + 0.50 * Math.sin(phase), out);
        }
    }

    private double emitSurfaceArc(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            int elementSlot, int phaseVisit, int arcIdx, int arcId, int pulseIdx,
            boolean additive, float coreRatio,
            double posX, double posY, double posZ, double sx, double sy, double sz, double[] basis,
            double baseWidth, float r, float g, float b, float strikeAlpha, double tau, int attachNode,
            ArcBuffer out
    ) {
        long seed = spec.seed();
        unitVector(seed, arcIdx, pulseIdx, 10, d0Tmp);
        orthonormalFrame(d0Tmp[0], d0Tmp[1], d0Tmp[2], uTmp, vTmp);
        double az = toUnit01(hash(seed, arcIdx, pulseIdx, 12)) * (Math.PI * 2.0);
        double caAz = Math.cos(az), saAz = Math.sin(az);
        for (int axis = 0; axis < 3; axis++) {
            tanTmp[axis] = uTmp[axis] * caAz + vTmp[axis] * saAz;
            binTmp[axis] = -uTmp[axis] * saAz + vTmp[axis] * caAz;
        }

        double theta = spec.surfaceSpan() * (0.45 + 0.55 * toUnit01(hash(seed, arcIdx, pulseIdx, 14)));
        double surfR = lerp(spec.minRadius(), spec.maxRadius(), toUnit01(hash(seed, arcIdx, pulseIdx, 15)));
        double arcLen = Math.max(0.05, theta * surfR);
        int segs = spec.segments();
        buildBrownianBridge(seed, arcIdx, pulseIdx, 100, segs, arcLen * spec.jitter());
        int stripIdx = out.beginStrip(elementSlot, phaseVisit, arcId, pulseIdx, additive, false, mat.texture(), coreRatio);

        for (int k = 0; k <= segs; k++) {
            double u = (double) k / segs;
            double ang = u * theta;
            double c = Math.cos(ang), s = Math.sin(ang);
            double gx = c * d0Tmp[0] + s * tanTmp[0];
            double gy = c * d0Tmp[1] + s * tanTmp[1];
            double gz = c * d0Tmp[2] + s * tanTmp[2];
            double jBin = bridgeOffset(walkU, k, u, segs);
            double jRad = bridgeOffset(walkV, k, u, segs) * 0.28;

            double px = gx * surfR + binTmp[0] * jBin;
            double py = gy * surfR + binTmp[1] * jBin;
            double pz = gz * surfR + binTmp[2] * jBin;
            double len = Math.hypot(Math.hypot(px, py), pz);
            double rad = Math.max(0.02, surfR + jRad);
            double inv = len > 1e-8 ? rad / len : 0.0;
            double lx = px * inv, ly = py * inv, lz = pz * inv;

            if (k == attachNode) {
                forkAttachTmp[0] = lx;
                forkAttachTmp[1] = ly;
                forkAttachTmp[2] = lz;
                forkDirTmp[0] = -s * d0Tmp[0] + c * tanTmp[0];
                forkDirTmp[1] = -s * d0Tmp[1] + c * tanTmp[1];
                forkDirTmp[2] = -s * d0Tmp[2] + c * tanTmp[2];
            }

            double arch = Math.sin(Math.PI * u);
            double surge = surgeFactor(u, tau);
            float w = (float) Math.max(0.003, baseWidth * (0.35 + 0.75 * arch) * surge);
            float na = (float) Math.clamp(strikeAlpha * (0.28 + 0.72 * arch), 0.0, 1.0);
            emitTransformedNode(out, stripIdx, lx, ly, lz, posX, posY, posZ, sx, sy, sz, basis, w, r, g, b, na);
        }
        out.discardStripIfShort(stripIdx);
        return arcLen;
    }

    private void emitChordStrip(
            long seed, int arcIdx, int arcId, int pulseIdx,
            int elementSlot, int phaseVisit, boolean additive, boolean isFork, String texture,
            float coreRatio, double jitter,
            double[] p0, double[] p1, int segs, int attachNode, boolean captureSubFork,
            double posX, double posY, double posZ, double sx, double sy, double sz, double[] basis,
            double baseWidth, float r, float g, float b, float strikeAlpha, double tau, ArcBuffer out
    ) {
        double dx = p1[0] - p0[0], dy = p1[1] - p0[1], dz = p1[2] - p0[2];
        double chordLen = Math.hypot(Math.hypot(dx, dy), dz);
        if (chordLen < 1e-5) return;
        double dirX = dx / chordLen, dirY = dy / chordLen, dirZ = dz / chordLen;
        orthonormalFrame(dirX, dirY, dirZ, uTmp, vTmp);

        int saltBase = isFork ? (captureSubFork ? 700 : 900) : 100;
        buildBrownianBridge(seed, arcIdx, pulseIdx, saltBase, segs, chordLen * jitter);

        int stripIdx = out.beginStrip(elementSlot, phaseVisit, arcId, pulseIdx, additive, isFork, texture, coreRatio);
        for (int k = 0; k <= segs; k++) {
            double u = (double) k / segs;
            double jU = bridgeOffset(walkU, k, u, segs);
            double jV = bridgeOffset(walkV, k, u, segs);
            double lx = lerp(p0[0], p1[0], u) + uTmp[0] * jU + vTmp[0] * jV;
            double ly = lerp(p0[1], p1[1], u) + uTmp[1] * jU + vTmp[1] * jV;
            double lz = lerp(p0[2], p1[2], u) + uTmp[2] * jU + vTmp[2] * jV;

            if (k == attachNode) {
                double[] targetAttach = captureSubFork ? subAttachTmp : forkAttachTmp;
                double[] targetDir = captureSubFork ? subDirTmp : forkDirTmp;
                targetAttach[0] = lx;
                targetAttach[1] = ly;
                targetAttach[2] = lz;
                targetDir[0] = dirX;
                targetDir[1] = dirY;
                targetDir[2] = dirZ;
            }

            double surge = surgeFactor(u, tau);
            double wScale = isFork ? (1.0 - 0.82 * u) : (1.15 - 0.88 * u * u);
            float aScale = isFork ? (float) (1.0 - 0.86 * u * u) : (k == segs ? 0.25f : (float) (1.0 - 0.50 * u * u));
            float w = (float) Math.max(0.003, baseWidth * Math.max(0.18, wScale) * surge);
            float na = Math.clamp(strikeAlpha * aScale, 0.0f, 1.0f);
            emitTransformedNode(out, stripIdx, lx, ly, lz, posX, posY, posZ, sx, sy, sz, basis, w, r, g, b, na);
        }
        out.discardStripIfShort(stripIdx);
    }

    private void emitForkHierarchy(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            int elementSlot, int phaseVisit, int arcIdx, int mainArcId, int pulseIdx,
            boolean additive, float coreRatio, double mainLen,
            double posX, double posY, double posZ, double sx, double sy, double sz, double[] basis,
            double baseWidth, float r, float g, float b, float strikeAlpha, double tau, ArcBuffer out
    ) {
        long seed = spec.seed();
        deflectEndpoint(seed, arcIdx, pulseIdx, 502, forkAttachTmp, forkDirTmp, mainLen * (0.38 + 0.32 * toUnit01(hash(seed, arcIdx, pulseIdx, 504))), 0.85, forkEndTmp);
        int forkSegs = Math.max(3, (spec.segments() * 2) / 3);
        boolean hasSub = spec.segments() >= 5
                && toUnit01(hash(seed, arcIdx, pulseIdx, 510)) < spec.forkChance() * 0.7;
        int subAttach = hasSub ? Math.max(1, forkSegs / 2) : -1;

        emitChordStrip(seed, arcIdx, mainArcId + 1, pulseIdx, elementSlot, phaseVisit,
                additive, true, mat.texture(), coreRatio, spec.jitter() * 1.1,
                forkAttachTmp, forkEndTmp, forkSegs, subAttach, true,
                posX, posY, posZ, sx, sy, sz, basis,
                baseWidth * 0.62, r, g, b, strikeAlpha * 0.86f, tau, out);

        if (hasSub) {
            deflectEndpoint(seed, arcIdx, pulseIdx, 512, subAttachTmp, subDirTmp, mainLen * 0.24, 0.95, subEndTmp);
            int subSegs = Math.max(2, forkSegs / 2);
            emitChordStrip(seed, arcIdx, mainArcId + 2, pulseIdx, elementSlot, phaseVisit,
                    additive, true, mat.texture(), coreRatio, spec.jitter() * 1.15,
                    subAttachTmp, subEndTmp, subSegs, -1, false,
                    posX, posY, posZ, sx, sy, sz, basis,
                    baseWidth * 0.42, r, g, b, strikeAlpha * 0.70f, tau, out);
        }
    }

    private void deflectEndpoint(
            long seed, int arcIdx, int pulseIdx, int salt,
            double[] origin, double[] dir, double len, double spread, double[] outEnd
    ) {
        orthonormalFrame(dir[0], dir[1], dir[2], uTmp, vTmp);
        double sideA = toSigned(hash(seed, arcIdx, pulseIdx, salt)) * spread;
        double sideB = toSigned(hash(seed, arcIdx, pulseIdx, salt + 1)) * spread;
        double fx = dir[0] + uTmp[0] * sideA + vTmp[0] * sideB;
        double fy = dir[1] + uTmp[1] * sideA + vTmp[1] * sideB;
        double fz = dir[2] + uTmp[2] * sideA + vTmp[2] * sideB;
        double fLen = Math.hypot(Math.hypot(fx, fy), fz);
        if (fLen < 1e-6) {
            outEnd[0] = origin[0] + dir[0] * len;
            outEnd[1] = origin[1] + dir[1] * len;
            outEnd[2] = origin[2] + dir[2] * len;
            return;
        }
        outEnd[0] = origin[0] + (fx / fLen) * len;
        outEnd[1] = origin[1] + (fy / fLen) * len;
        outEnd[2] = origin[2] + (fz / fLen) * len;
    }

    private void buildBrownianBridge(long seed, int arcIdx, int pulseIdx, int saltBase, int segs, double amplitude) {
        walkU[0] = 0.0;
        walkV[0] = 0.0;
        double stepScale = amplitude / Math.sqrt(Math.max(1, segs));
        for (int k = 1; k <= segs; k++) {
            double su = toSigned(hash(seed, arcIdx, pulseIdx, saltBase + k * 4));
            double sv = toSigned(hash(seed, arcIdx, pulseIdx, saltBase + 1 + k * 4));
            double ku = toSigned(hash(seed, arcIdx, pulseIdx, saltBase + 2 + k * 4)) * 0.35;
            double kv = toSigned(hash(seed, arcIdx, pulseIdx, saltBase + 3 + k * 4)) * 0.35;
            walkU[k] = walkU[k - 1] + (su + ku) * stepScale;
            walkV[k] = walkV[k - 1] + (sv + kv) * stepScale;
        }
    }

    private static double bridgeOffset(double[] walk, int k, double u, int segs) {
        return walk[k] - u * walk[segs];
    }

    private static double surgeFactor(double u, double tau) {
        double d = (u - (tau * 1.15 - 0.08)) / 0.24;
        return 0.88 + 0.32 * Math.exp(-d * d);
    }

    private void fillChordEndpoints(VisualSpec.Arc spec, int arcIdx, int pulseIdx) {
        long seed = spec.seed();
        switch (spec.distribution()) {
            case SPHERE -> {
                unitVector(seed, arcIdx, pulseIdx, 10, d0Tmp);
                unitVector(seed, arcIdx, pulseIdx, 20, d1Tmp);
                double ex = d0Tmp[0] + d1Tmp[0] * 0.48;
                double ey = d0Tmp[1] + d1Tmp[1] * 0.48;
                double ez = d0Tmp[2] + d1Tmp[2] * 0.48;
                double eLen = Math.hypot(Math.hypot(ex, ey), ez);
                if (eLen > 1e-6) {
                    d1Tmp[0] = ex / eLen;
                    d1Tmp[1] = ey / eLen;
                    d1Tmp[2] = ez / eLen;
                }
                double r0 = lerp(spec.minRadius(), Math.max(spec.minRadius(), spec.maxRadius() * 0.28),
                        toUnit01(hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = lerp(Math.max(spec.minRadius() * 1.15, spec.maxRadius() * 0.65), spec.maxRadius(),
                        toUnit01(hash(seed, arcIdx, pulseIdx, 22)));
                for (int i = 0; i < 3; i++) {
                    startTmp[i] = d0Tmp[i] * r0;
                    endTmp[i] = d1Tmp[i] * r1;
                }
            }
            case CYLINDER -> {
                double a0 = toUnit01(hash(seed, arcIdx, pulseIdx, 10)) * (Math.PI * 2.0);
                double a1 = a0 + toSigned(hash(seed, arcIdx, pulseIdx, 20)) * spec.surfaceSpan() * 0.85;
                double r0 = lerp(spec.minRadius(), spec.maxRadius(), toUnit01(hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = lerp(spec.minRadius(), spec.maxRadius(), toUnit01(hash(seed, arcIdx, pulseIdx, 22)));
                double z0 = toSigned(hash(seed, arcIdx, pulseIdx, 13)) * spec.maxRadius();
                double z1 = toSigned(hash(seed, arcIdx, pulseIdx, 23)) * spec.maxRadius();
                startTmp[0] = r0 * Math.cos(a0);
                startTmp[1] = r0 * Math.sin(a0);
                startTmp[2] = z0;
                endTmp[0] = r1 * Math.cos(a1);
                endTmp[1] = r1 * Math.sin(a1);
                endTmp[2] = Math.abs(z1 - z0) < 0.08 ? z0 + spec.maxRadius() * 0.5 : z1;
            }
            case CONE -> {
                double a0 = toUnit01(hash(seed, arcIdx, pulseIdx, 10)) * (Math.PI * 2.0);
                double a1 = a0 + toSigned(hash(seed, arcIdx, pulseIdx, 20)) * 0.65;
                double z1 = lerp(Math.max(0.25, spec.minRadius()), spec.maxRadius() * 1.8,
                        toUnit01(hash(seed, arcIdx, pulseIdx, 23)));
                double flare = z1 * Math.tan(Math.min(1.15, spec.surfaceSpan() * 0.45));
                double r0 = spec.minRadius() * (0.25 + 0.75 * toUnit01(hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = lerp(spec.minRadius(), Math.max(spec.minRadius(), flare),
                        toUnit01(hash(seed, arcIdx, pulseIdx, 22)));
                startTmp[0] = r0 * Math.cos(a0);
                startTmp[1] = r0 * Math.sin(a0);
                startTmp[2] = 0.0;
                endTmp[0] = r1 * Math.cos(a1);
                endTmp[1] = r1 * Math.sin(a1);
                endTmp[2] = z1;
            }
            case AXIAL -> {
                double sx0 = toSigned(hash(seed, arcIdx, pulseIdx, 10)) * spec.minRadius();
                double sy0 = toSigned(hash(seed, arcIdx, pulseIdx, 11)) * spec.minRadius();
                double ex1 = toSigned(hash(seed, arcIdx, pulseIdx, 20)) * spec.minRadius();
                double ey1 = toSigned(hash(seed, arcIdx, pulseIdx, 21)) * spec.minRadius();
                startTmp[0] = sx0;
                startTmp[1] = sy0;
                startTmp[2] = 0.0;
                endTmp[0] = ex1;
                endTmp[1] = ey1;
                endTmp[2] = 1.0;
            }
            case RADIAL -> throw new IllegalStateException("Radial arcs have their own endpoints");
        }
    }

    static void emitTransformedNode(
            ArcBuffer out, int stripIdx,
            double lx, double ly, double lz,
            double posX, double posY, double posZ,
            double sx, double sy, double sz, double[] basis,
            float w, float r, float g, float b, float a
    ) {
        double vx = lx * sx, vy = ly * sy, vz = lz * sz;
        double wx = posX + basis[0] * vx + basis[3] * vy + basis[6] * vz;
        double wy = posY + basis[1] * vx + basis[4] * vy + basis[7] * vz;
        double wz = posZ + basis[2] * vx + basis[5] * vy + basis[8] * vz;
        out.appendNode(stripIdx, wx, wy, wz, w, r, g, b, a);
    }

    private static void unitVector(long seed, int a, int b, int salt, double[] out3) {
        double z = toSigned(hash(seed, a, b, salt));
        double phi = toUnit01(hash(seed, a, b, salt + 1)) * (Math.PI * 2.0);
        double rXY = Math.sqrt(Math.max(0.0, 1.0 - z * z));
        out3[0] = rXY * Math.cos(phi);
        out3[1] = rXY * Math.sin(phi);
        out3[2] = z;
    }

    private static void orthonormalFrame(double nx, double ny, double nz, double[] u3, double[] v3) {
        double ax = Math.abs(ny) < 0.95 ? 0.0 : 1.0;
        double ay = Math.abs(ny) < 0.95 ? 1.0 : 0.0;
        double ux = ay * nz;
        double uy = -ax * nz;
        double uz = ax * ny - ay * nx;
        double uLen = Math.hypot(Math.hypot(ux, uy), uz);
        if (uLen > 1e-8) {
            ux /= uLen;
            uy /= uLen;
            uz /= uLen;
        } else {
            ux = 1.0;
            uy = 0.0;
            uz = 0.0;
        }
        u3[0] = ux; u3[1] = uy; u3[2] = uz;
        v3[0] = ny * uz - nz * uy;
        v3[1] = nz * ux - nx * uz;
        v3[2] = nx * uy - ny * ux;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static long hash(long seed, int a, int b, int c) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = mix64(h ^ a);
        h = mix64(h ^ b);
        return mix64(h ^ c);
    }

    static double toUnit01(long h) {
        return (h >>> 11) * (1.0 / (1L << 53));
    }

    static double toSigned(long h) {
        return toUnit01(h) * 2.0 - 1.0;
    }

    static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
