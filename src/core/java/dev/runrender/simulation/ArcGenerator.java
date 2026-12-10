package dev.runrender.simulation;

import dev.runrender.model.BlendMode;
import dev.runrender.model.GroundFollowSpec;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.ArcBuffer;

/**
 * Deterministic, zero-allocation Lichtenberg fractal generator emitting multi-tier branching
 * electric arcs with 4-stage physical discharge cadence into {@link ArcBuffer}.
 */
final class ArcGenerator {
    private static final int MAX_SEGMENTS = ArcFractal.MAX_SEGMENTS;
    private static final int MAX_BRANCHES = 24;
    private static final int STRIP_ID_STRIDE = 32;
    private static final int TERRAIN_CACHE_SIZE = 128;
    private static final int TERRAIN_CACHE_MASK = TERRAIN_CACHE_SIZE - 1;
    private static final double TAU = Math.PI * 2.0;
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    // Per-append direct-mapped block-column terrain cache (zero allocation)
    private final int[] terrainCacheBx = new int[TERRAIN_CACHE_SIZE];
    private final int[] terrainCacheBy = new int[TERRAIN_CACHE_SIZE];
    private final int[] terrainCacheBz = new int[TERRAIN_CACHE_SIZE];
    private final double[] terrainCacheY = new double[TERRAIN_CACHE_SIZE];
    private final boolean[] terrainCacheFound = new boolean[TERRAIN_CACHE_SIZE];
    private final int[] terrainCacheStamp = new int[TERRAIN_CACHE_SIZE];
    private int terrainStamp = 1;

    // Per-channel midpoint displacement scratch (zero allocation)
    private final double[] chX = new double[MAX_SEGMENTS + 1];
    private final double[] chY = new double[MAX_SEGMENTS + 1];
    private final double[] chZ = new double[MAX_SEGMENTS + 1];
    private final double[] surfX = new double[MAX_SEGMENTS + 1];
    private final double[] surfY = new double[MAX_SEGMENTS + 1];
    private final double[] surfZ = new double[MAX_SEGMENTS + 1];
    private final int[] stackLo = new int[MAX_SEGMENTS + 2];
    private final int[] stackHi = new int[MAX_SEGMENTS + 2];
    private final double[] stackAmp = new double[MAX_SEGMENTS + 2];

    // Vector & cadence scratch
    private final double[] startTmp = new double[3];
    private final double[] endTmp = new double[3];
    private final double[] d0Tmp = new double[3];
    private final double[] d1Tmp = new double[3];
    private final double[] uTmp = new double[3];
    private final double[] vTmp = new double[3];
    private final double[] tanTmp = new double[3];
    private final double[] cadenceTmp = new double[4];

    // Iterative BFS multi-tier fork queue (primitive SoA, zero allocation)
    private final double[] brSx = new double[MAX_BRANCHES];
    private final double[] brSy = new double[MAX_BRANCHES];
    private final double[] brSz = new double[MAX_BRANCHES];
    private final double[] brEx = new double[MAX_BRANCHES];
    private final double[] brEy = new double[MAX_BRANCHES];
    private final double[] brEz = new double[MAX_BRANCHES];
    private final double[] brWidth = new double[MAX_BRANCHES];
    private final double[] brRevealStart = new double[MAX_BRANCHES];
    private final double[] brRevealSpan = new double[MAX_BRANCHES];
    private final int[] brDepth = new int[MAX_BRANCHES];
    private final int[] brSegs = new int[MAX_BRANCHES];
    private final int[] brId = new int[MAX_BRANCHES];

    void appendArcs(
            int elementSlot, int phaseVisit,
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            double posX, double posY, double posZ,
            double sx, double sy, double sz, double[] basis,
            double age, float r, float g, float b, float a,
            GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp,
            ArcBuffer out
    ) {
        double absSx = Math.abs(sx), absSy = Math.abs(sy), absSz = Math.abs(sz);
        double uniScale = spec.distribution() == VisualSpec.Arc.Distribution.AXIAL
                ? Math.min(absSx, absSy)
                : (absSx + absSy + absSz) / 3.0;
        if (a <= 1e-4f || uniScale < 1e-6 || (absSx + absSy + absSz) < 1e-6) return;

        boolean groundMode = spec.distribution() == VisualSpec.Arc.Distribution.GROUND;
        boolean snapTerrain = groundMode && ground != null && ground.enabled() && space != null && terrainTmp != null;
        if (snapTerrain) {
            terrainStamp++;
            if (terrainStamp == 0) {
                java.util.Arrays.fill(terrainCacheStamp, 0);
                terrainStamp = 1;
            }
        }

        boolean additive = mat.blend() == BlendMode.ADDITIVE;
        float coreRatio = (float) spec.coreRatio();
        float glowRatio = (float) spec.glowWidth();
        // Physical core width in world units (glowWidth is handled cleanly by the renderer as corona radius multiplier).
        double baseWidth = spec.width() * uniScale;
        double freq = spec.pulseFrequency();
        int segs = spec.segments();
        int count = spec.arcCount();

        for (int arcIdx = 0; arcIdx < count; arcIdx++) {
            int pulseIdx;
            double tau;
            double driftPhase;
            long strikeHash;
            double leaderProgress;
            double intensity;
            double heat;
            double widthPulse;
            double decayStart;

            if (freq <= 0.0) {
                pulseIdx = 0;
                tau = 0.35;
                driftPhase = Math.max(0.0, age) * 0.55;
                strikeHash = ArcFractal.hash(spec.seed(), arcIdx, 0, 409);
                leaderProgress = 1.0;
                intensity = 1.0;
                heat = 0.88;
                widthPulse = 1.0;
                decayStart = 1.1; // No afterglow breakup on steady non-pulsing arcs
            } else {
                double rawStagger = ArcFractal.toUnit01(ArcFractal.hash(spec.seed(), arcIdx, 0, 79));
                double stagger;
                if (count == 1) {
                    stagger = 0.0;
                } else if (groundMode || spec.distribution() == VisualSpec.Arc.Distribution.AXIAL) {
                    // Tight burst stagger so directional strikes and ground spreads launch sequentially from origin
                    stagger = rawStagger * 0.08;
                } else {
                    stagger = rawStagger;
                }
                double phase = Math.max(0.0, age) * freq + stagger;
                pulseIdx = (int) Math.floor(phase);
                tau = phase - pulseIdx;
                driftPhase = tau;
                strikeHash = ArcFractal.hash(spec.seed(), arcIdx, pulseIdx, 409);
                ArcFractal.evaluateCadence(tau, spec.leaderFraction(), spec.restrikeCount(), strikeHash, cadenceTmp);
                leaderProgress = cadenceTmp[0];
                intensity = cadenceTmp[1];
                heat = cadenceTmp[2];
                widthPulse = cadenceTmp[3];
                if (intensity <= 0.015) continue;
                double clampedLeader = Math.clamp(spec.leaderFraction(), 0.0, 0.60);
                decayStart = Math.max(clampedLeader + Math.min(0.14, (1.0 - clampedLeader) * 0.25) + 0.08, 0.64);
            }

            float strikeAlpha = (float) Math.clamp(a * intensity, 0.0, 1.0);
            float strikeHeat = (float) Math.clamp(heat, 0.0, 1.0);
            double strikeWidth = baseWidth * widthPulse;

            int baseArcId = arcIdx * STRIP_ID_STRIDE;
            if (spec.distribution() == VisualSpec.Arc.Distribution.RADIAL) {
                emitRadialArc(spec, mat, elementSlot, phaseVisit, arcIdx, baseArcId, pulseIdx, strikeHash,
                        additive, coreRatio, glowRatio, posX, posY, posZ, sx, sy, sz, basis,
                        strikeWidth, r, g, b, strikeAlpha, strikeHeat, tau, driftPhase, decayStart, leaderProgress,
                        snapTerrain, ground, space, terrainTmp, out);
                continue;
            }

            int branchCount;
            if (spec.distribution() == VisualSpec.Arc.Distribution.SPHERE && spec.surfaceFollow()) {
                branchCount = emitSurfaceSphereTrunk(spec, mat, elementSlot, phaseVisit, arcIdx, baseArcId, pulseIdx, strikeHash,
                        additive, coreRatio, glowRatio, posX, posY, posZ, sx, sy, sz, basis,
                        strikeWidth, r, g, b, strikeAlpha, strikeHeat, tau, driftPhase, decayStart, leaderProgress,
                        snapTerrain, ground, space, terrainTmp, out);
            } else {
                fillScaledChordEndpoints(spec, arcIdx, pulseIdx, sx, sy, sz);
                double chordLen = Math.hypot(Math.hypot(endTmp[0] - startTmp[0], endTmp[1] - startTmp[1]),
                        endTmp[2] - startTmp[2]);
                if (chordLen < 1e-4) continue;
                if (groundMode) {
                    ArcFractal.subdivideGroundChord(
                            startTmp[0], startTmp[1], startTmp[2],
                            endTmp[0], endTmp[1], endTmp[2],
                            segs, spec.jitter(), spec.roughness(), driftPhase,
                            spec.seed(), arcIdx, pulseIdx, 0,
                            chX, chY, chZ, stackLo, stackHi, stackAmp);
                } else {
                    ArcFractal.subdivideChord(
                            startTmp[0], startTmp[1], startTmp[2],
                            endTmp[0], endTmp[1], endTmp[2],
                            segs, spec.jitter(), spec.roughness(), driftPhase,
                            spec.seed(), arcIdx, pulseIdx, 0,
                            chX, chY, chZ, stackLo, stackHi, stackAmp, uTmp, vTmp);
                }
                int validNodes = emitChannelStrip(elementSlot, phaseVisit, baseArcId, pulseIdx, strikeHash,
                        additive, false, mat.texture(), coreRatio, glowRatio, 0,
                        segs, chX, chY, chZ,
                        posX, posY, posZ, basis,
                        strikeWidth, spec.taper(), r, g, b, r, g, b, false,
                        strikeAlpha, strikeHeat, tau, decayStart, leaderProgress,
                        snapTerrain, ground, space, terrainTmp, out);
                branchCount = validNodes >= 3
                        ? collectBranchesFromChannel(spec, arcIdx, pulseIdx, strikeHash,
                                segs, validNodes - 1, chX, chY, chZ,
                                strikeWidth, spec.taper(), 0, 0.0, 1.0, groundMode, 0)
                        : 0;
            }

            emitQueuedBranches(spec, mat, elementSlot, phaseVisit, arcIdx, baseArcId, pulseIdx, strikeHash,
                    additive, coreRatio, glowRatio, posX, posY, posZ, basis,
                    r, g, b, strikeAlpha, strikeHeat, tau, driftPhase, decayStart, leaderProgress,
                    groundMode, snapTerrain, ground, space, terrainTmp, branchCount, out);
        }
    }

    private void emitRadialArc(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            int elementSlot, int phaseVisit, int arcIdx, int baseArcId, int pulseIdx, long strikeHash,
            boolean additive, float coreRatio, float glowRatio,
            double posX, double posY, double posZ, double sx, double sy, double sz, double[] basis,
            double strikeWidth, float r, float g, float b, float strikeAlpha, float strikeHeat,
            double tau, double driftPhase, double decayStart, double leaderProgress,
            boolean snapTerrain, GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp,
            ArcBuffer out
    ) {
        long seed = spec.seed();
        int segs = spec.segments();
        // Distribute radial bolts around sphere with per-pulse deterministic variation
        double azOffset = ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 41)) * (TAU / Math.max(1, spec.arcCount()));
        double azimuth = arcIdx * GOLDEN_ANGLE + azOffset;
        double ny = Math.clamp(1.0 - 2.0 * (arcIdx + 0.5) / spec.arcCount()
                + ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 42)) * (0.35 / Math.max(1, spec.arcCount())), -0.995, 0.995);
        double lateral = Math.sqrt(Math.max(0.0, 1.0 - ny * ny));
        double nx = Math.cos(azimuth) * lateral;
        double nz = Math.sin(azimuth) * lateral;

        double rMin = spec.minRadius();
        double rMax = spec.maxRadius();
        double x0 = nx * rMin * sx, y0 = ny * rMin * sy, z0 = nz * rMin * sz;
        double x1 = nx * rMax * sx, y1 = ny * rMax * sy, z1 = nz * rMax * sz;

        var rim = spec.surfaceColor();
        boolean hasRimColor = rim != null && spec.surfaceFollow();
        float rimR = hasRimColor ? (float) Math.clamp(rim.x(), 0.0, 1.0) : r;
        float rimG = hasRimColor ? (float) Math.clamp(rim.y(), 0.0, 1.0) : g;
        float rimB = hasRimColor ? (float) Math.clamp(rim.z(), 0.0, 1.0) : b;

        ArcFractal.subdivideChord(
                x0, y0, z0, x1, y1, z1,
                segs, spec.jitter(), spec.roughness(), driftPhase,
                seed, arcIdx, pulseIdx, 0,
                chX, chY, chZ, stackLo, stackHi, stackAmp, uTmp, vTmp);

        double radialReveal = spec.surfaceFollow() ? Math.min(1.0, leaderProgress / 0.65) : leaderProgress;
        emitChannelStrip(elementSlot, phaseVisit, baseArcId, pulseIdx, strikeHash,
                additive, false, mat.texture(), coreRatio, glowRatio, 0,
                segs, chX, chY, chZ,
                posX, posY, posZ, basis,
                strikeWidth, spec.taper() * 0.65, r, g, b, rimR, rimG, rimB, hasRimColor,
                strikeAlpha, strikeHeat, tau, decayStart, radialReveal,
                snapTerrain, ground, space, terrainTmp, out);

        int branchCount = collectBranchesFromChannel(spec, arcIdx, pulseIdx, strikeHash,
                segs, segs - 1, chX, chY, chZ, strikeWidth, spec.taper() * 0.65, 0, 0.0, spec.surfaceFollow() ? 0.65 : 1.0, false, 0);

        // Fractal surface-creeping continuation on outer shell (no sine waves)
        if (spec.surfaceFollow()) {
            double surfReveal = leaderProgress <= 0.62 ? 0.0 : Math.clamp((leaderProgress - 0.62) / 0.38, 0.0, 1.0);
            ArcFractal.orthonormalFrame(nx, ny, nz, uTmp, vTmp);
            double turn = ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 90)) * TAU;
            double cu = Math.cos(turn), sv = Math.sin(turn);
            double tx = cu * uTmp[0] + sv * vTmp[0];
            double ty = cu * uTmp[1] + sv * vTmp[1];
            double tz = cu * uTmp[2] + sv * vTmp[2];
            int surfSegs = Math.max(4, Math.min(MAX_SEGMENTS, (segs * 3) / 4));
            double span = spec.surfaceSpan() * (0.68 + 0.32 * ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 91)));
            double avgScale = (Math.abs(sx) + Math.abs(sy) + Math.abs(sz)) / 3.0;

            ArcFractal.subdivideSurfaceArc(
                    nx, ny, nz, tx, ty, tz,
                    rMax * avgScale, span,
                    surfSegs, spec.jitter() * 0.90, spec.roughness(), driftPhase,
                    seed, arcIdx, pulseIdx, 29,
                    surfX, surfY, surfZ, stackLo, stackHi, stackAmp, uTmp, vTmp);
            // Snap start exactly to radial tip so there is never a gap
            surfX[0] = chX[segs];
            surfY[0] = chY[segs];
            surfZ[0] = chZ[segs];

            emitChannelStrip(elementSlot, phaseVisit, baseArcId + STRIP_ID_STRIDE - 1, pulseIdx, strikeHash ^ 0x55AA55AAL,
                    additive, true, mat.texture(), coreRatio, glowRatio, 1,
                    surfSegs, surfX, surfY, surfZ,
                    posX, posY, posZ, basis,
                    strikeWidth * 0.78, 0.85, rimR, rimG, rimB, rimR, rimG, rimB, false,
                    strikeAlpha * 0.90f, strikeHeat * 0.85f, tau, decayStart, surfReveal,
                    snapTerrain, ground, space, terrainTmp, out);
        }

        emitQueuedBranches(spec, mat, elementSlot, phaseVisit, arcIdx, baseArcId, pulseIdx, strikeHash,
                additive, coreRatio, glowRatio, posX, posY, posZ, basis,
                r, g, b, strikeAlpha, strikeHeat, tau, driftPhase, decayStart, leaderProgress,
                false, snapTerrain, ground, space, terrainTmp, branchCount, out);
    }

    private int emitSurfaceSphereTrunk(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            int elementSlot, int phaseVisit, int arcIdx, int baseArcId, int pulseIdx, long strikeHash,
            boolean additive, float coreRatio, float glowRatio,
            double posX, double posY, double posZ, double sx, double sy, double sz, double[] basis,
            double strikeWidth, float r, float g, float b, float strikeAlpha, float strikeHeat,
            double tau, double driftPhase, double decayStart, double leaderProgress,
            boolean snapTerrain, GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp,
            ArcBuffer out
    ) {
        long seed = spec.seed();
        unitVector(seed, arcIdx, pulseIdx, 10, d0Tmp);
        ArcFractal.orthonormalFrame(d0Tmp[0], d0Tmp[1], d0Tmp[2], uTmp, vTmp);
        double az = ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 12)) * TAU;
        double ca = Math.cos(az), sa = Math.sin(az);
        tanTmp[0] = uTmp[0] * ca + vTmp[0] * sa;
        tanTmp[1] = uTmp[1] * ca + vTmp[1] * sa;
        tanTmp[2] = uTmp[2] * ca + vTmp[2] * sa;

        double avgScale = (Math.abs(sx) + Math.abs(sy) + Math.abs(sz)) / 3.0;
        double theta = spec.surfaceSpan() * (0.45 + 0.55 * ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 14)));
        double surfR = ArcFractal.lerp(spec.minRadius(), spec.maxRadius(), ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 15))) * avgScale;
        int segs = spec.segments();

        ArcFractal.subdivideSurfaceArc(
                d0Tmp[0], d0Tmp[1], d0Tmp[2],
                tanTmp[0], tanTmp[1], tanTmp[2],
                surfR, theta,
                segs, spec.jitter(), spec.roughness(), driftPhase,
                seed, arcIdx, pulseIdx, 0,
                chX, chY, chZ, stackLo, stackHi, stackAmp, uTmp, vTmp);

        emitChannelStrip(elementSlot, phaseVisit, baseArcId, pulseIdx, strikeHash,
                additive, false, mat.texture(), coreRatio, glowRatio, 0,
                segs, chX, chY, chZ,
                posX, posY, posZ, basis,
                strikeWidth, spec.taper(), r, g, b, r, g, b, false,
                strikeAlpha, strikeHeat, tau, decayStart, leaderProgress,
                snapTerrain, ground, space, terrainTmp, out);

        return collectBranchesFromChannel(spec, arcIdx, pulseIdx, strikeHash,
                segs, segs - 1, chX, chY, chZ, strikeWidth, spec.taper(), 0, 0.0, 1.0, false, 0);
    }

    /**
     * Scans a subdivided channel for elbow nodes and enqueues child branches (forward-biased acute split).
     * Returns updated total branch count in the queue.
     */
    private int collectBranchesFromChannel(
            VisualSpec.Arc spec, int arcIdx, int pulseIdx, long strikeHash,
            int parentSegs, int maxNodeIdx, double[] px, double[] py, double[] pz,
            double parentBaseWidth, double parentTaper, int parentDepth,
            double parentRevealStart, double parentRevealSpan, boolean groundMode, int queueSize
    ) {
        if (parentDepth >= spec.branchDepth() || spec.forkChance() <= 1e-4 || parentSegs < 3) {
            return queueSize;
        }
        int nextDepth = parentDepth + 1;
        // Total channel direction for forward-biased leader splitting
        double odx = px[parentSegs] - px[0];
        double ody = py[parentSegs] - py[0];
        double odz = pz[parentSegs] - pz[0];
        double overallLen = Math.hypot(Math.hypot(odx, ody), odz);
        if (overallLen < 1e-4) return queueSize;
        double onx = odx / overallLen, ony = ody / overallLen, onz = odz / overallLen;

        double depthDecay = Math.pow(0.62, parentDepth);
        double perNodeProb = Math.clamp((spec.forkChance() * (parentDepth == 0 ? 1.85 : 1.15) * depthDecay)
                / Math.max(2.0, parentSegs * 0.55), 0.0, 0.65);

        int maxForThisParent = parentDepth == 0 ? Math.min(6, Math.max(2, spec.branchDepth() * 2)) : 2;
        int spawnedHere = 0;

        int nodeLimit = Math.min(parentSegs - 1, maxNodeIdx);
        for (int k = 1; k <= nodeLimit && queueSize < MAX_BRANCHES && spawnedHere < maxForThisParent; k++) {
            double u = (double) k / parentSegs;
            if (u < 0.12 || u > 0.88) continue;

            // Measure local elbow sharpness: real lightning forks preferentially at sharper bends
            double ax = px[k] - px[k - 1], ay = py[k] - py[k - 1], az = pz[k] - pz[k - 1];
            double bx = px[k + 1] - px[k], by = py[k + 1] - py[k], bz = pz[k + 1] - pz[k];
            double aLen = Math.hypot(Math.hypot(ax, ay), az);
            double bLen = Math.hypot(Math.hypot(bx, by), bz);
            double sharpnessBoost = 1.0;
            double fwdX = onx, fwdY = ony, fwdZ = onz;
            if (aLen > 1e-5 && bLen > 1e-5) {
                double anx = ax / aLen, any = ay / aLen, anz = az / aLen;
                double bnx = bx / bLen, bny = by / bLen, bnz = bz / bLen;
                double dot = Math.clamp(anx * bnx + any * bny + anz * bnz, -1.0, 1.0);
                sharpnessBoost = 0.72 + 1.25 * (1.0 - dot);
                // Blend local outgoing tangent with global discharge direction
                double mx = bnx * 0.62 + onx * 0.38;
                double my = bny * 0.62 + ony * 0.38;
                double mz = bnz * 0.62 + onz * 0.38;
                double mLen = Math.hypot(Math.hypot(mx, my), mz);
                if (mLen > 1e-5) {
                    fwdX = mx / mLen;
                    fwdY = my / mLen;
                    fwdZ = mz / mLen;
                }
            }

            long bh = ArcFractal.hash(spec.seed(), arcIdx ^ (nextDepth * 53), pulseIdx, k * 19 + queueSize * 7 + 500);
            if (ArcFractal.toUnit01(bh) >= perNodeProb * sharpnessBoost) continue;

            // Acute forward split angle (18..44 degrees); ground mode stays predominantly horizontal in XZ
            long ah = ArcFractal.mix64(bh ^ 0x517CC1B727220A95L);
            long lh = ArcFractal.mix64(ah ^ 0x9E3779B97F4A7C15L);
            double splitAngle = Math.toRadians(18.0 + 26.0 * ArcFractal.toUnit01(ah));
            double dirX, dirY, dirZ;
            if (groundMode) {
                double hLen = Math.hypot(fwdX, fwdZ);
                double hx = hLen > 1e-5 ? fwdX / hLen : 1.0;
                double hz = hLen > 1e-5 ? fwdZ / hLen : 0.0;
                double sideSign = ArcFractal.toSigned(lh) >= 0.0 ? 1.0 : -1.0;
                double ang = splitAngle * sideSign;
                double cA = Math.cos(ang), sA = Math.sin(ang);
                dirX = hx * cA - hz * sA;
                dirZ = hx * sA + hz * cA;
                dirY = 0.0;
            } else {
                double azim = ArcFractal.toUnit01(lh) * TAU;
                ArcFractal.orthonormalFrame(fwdX, fwdY, fwdZ, uTmp, vTmp);
                double cSplit = Math.cos(splitAngle), sSplit = Math.sin(splitAngle);
                double cAz = Math.cos(azim), sAz = Math.sin(azim);
                dirX = fwdX * cSplit + (uTmp[0] * cAz + vTmp[0] * sAz) * sSplit;
                dirY = fwdY * cSplit + (uTmp[1] * cAz + vTmp[1] * sAz) * sSplit;
                dirZ = fwdZ * cSplit + (uTmp[2] * cAz + vTmp[2] * sAz) * sSplit;
            }

            double remainLen = overallLen * Math.max(0.28, 1.0 - u * 0.65);
            double brLen = remainLen * (0.36 + 0.34 * ArcFractal.toUnit01(ArcFractal.mix64(lh)));
            double parentWAtK = parentBaseWidth * (1.0 - parentTaper * u);

            brSx[queueSize] = px[k];
            brSy[queueSize] = py[k];
            brSz[queueSize] = pz[k];
            brEx[queueSize] = px[k] + dirX * brLen;
            brEy[queueSize] = groundMode ? 0.0 : py[k] + dirY * brLen;
            brEz[queueSize] = pz[k] + dirZ * brLen;
            brWidth[queueSize] = parentWAtK * 0.56;
            brRevealStart[queueSize] = parentRevealStart + u * parentRevealSpan;
            brRevealSpan[queueSize] = Math.max(0.18, (1.0 - u) * parentRevealSpan * 0.85);
            brDepth[queueSize] = nextDepth;
            brSegs[queueSize] = Math.max(3, Math.min(MAX_SEGMENTS, (int) Math.round(parentSegs * (0.58 - 0.08 * parentDepth))));
            brId[queueSize] = queueSize + 1;
            queueSize++;
            spawnedHere++;
            // Space out siblings so two forks don't pile onto adjacent nodes
            k++;
        }
        return queueSize;
    }

    private void emitQueuedBranches(
            VisualSpec.Arc spec, VisualSpec.MaterialSpec mat,
            int elementSlot, int phaseVisit, int arcIdx, int baseArcId, int pulseIdx, long strikeHash,
            boolean additive, float coreRatio, float glowRatio,
            double posX, double posY, double posZ, double[] basis,
            float r, float g, float b, float strikeAlpha, float strikeHeat,
            double tau, double driftPhase, double decayStart, double leaderProgress,
            boolean groundMode, boolean snapTerrain, GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp,
            int initialQueueSize, ArcBuffer out
    ) {
        int qSize = initialQueueSize;
        for (int qi = 0; qi < qSize; qi++) {
            int depth = brDepth[qi];
            int segs = brSegs[qi];
            int branchId = brId[qi];
            double revealStart = brRevealStart[qi];
            double revealSpan = brRevealSpan[qi];
            double branchReveal = leaderProgress <= revealStart
                    ? 0.0
                    : Math.clamp((leaderProgress - revealStart) / Math.max(1e-4, revealSpan), 0.0, 1.0);

            if (groundMode) {
                ArcFractal.subdivideGroundChord(
                        brSx[qi], brSy[qi], brSz[qi],
                        brEx[qi], brEy[qi], brEz[qi],
                        segs, spec.jitter() * (1.08 + 0.08 * depth), spec.roughness(), driftPhase,
                        spec.seed(), arcIdx, pulseIdx, branchId,
                        chX, chY, chZ, stackLo, stackHi, stackAmp);
            } else {
                ArcFractal.subdivideChord(
                        brSx[qi], brSy[qi], brSz[qi],
                        brEx[qi], brEy[qi], brEz[qi],
                        segs, spec.jitter() * (1.08 + 0.08 * depth), spec.roughness(), driftPhase,
                        spec.seed(), arcIdx, pulseIdx, branchId,
                        chX, chY, chZ, stackLo, stackHi, stackAmp, uTmp, vTmp);
            }

            float depthAlpha = (float) Math.pow(0.78, depth);
            float depthHeat = (float) Math.pow(0.84, depth);
            // Branches always taper to needle-sharp tips (taper = 0.96)
            int validNodes = emitChannelStrip(elementSlot, phaseVisit, baseArcId + branchId, pulseIdx, strikeHash ^ (branchId * 0x9E3779B9L),
                    additive, true, mat.texture(), coreRatio * 0.92f, glowRatio * 0.90f, depth,
                    segs, chX, chY, chZ,
                    posX, posY, posZ, basis,
                    brWidth[qi], 0.96, r, g, b, r, g, b, false,
                    strikeAlpha * depthAlpha, strikeHeat * depthHeat, tau, decayStart, branchReveal,
                    snapTerrain, ground, space, terrainTmp, out);

            if (depth < spec.branchDepth() && qSize < MAX_BRANCHES && validNodes >= 3) {
                qSize = collectBranchesFromChannel(spec, arcIdx, pulseIdx, strikeHash,
                        segs, validNodes - 1, chX, chY, chZ, brWidth[qi], 0.96, depth,
                        revealStart, revealSpan, groundMode, qSize);
            }
        }
    }

    /**
     * Emits a fixed-node-count strip with continuous leader tip retraction so {@code FrameInterpolator}
     * smoothly interpolates the advancing leader, thermal shimmer, flash, and afterglow at 120+ Hz.
     * When {@code snapTerrain} is active with {@code whenMissing == HIDE}, stops emitting cleanly at any
     * air/ledge edge so spreading lightning never floats off a surface into mid-air.
     *
     * @return count of nodes on valid surface (used to prevent spawning child branches past a ledge)
     */
    private int emitChannelStrip(
            int elementSlot, int phaseVisit, int arcId, int pulseIdx, long strikeHash,
            boolean additive, boolean isFork, String texture, float coreRatio, float glowRatio, int branchDepth,
            int segs, double[] lxArr, double[] lyArr, double[] lzArr,
            double posX, double posY, double posZ, double[] basis,
            double baseWidth, double taper,
            float r0, float g0, float b0, float r1, float g1, float b1, boolean useRimTint,
            float strikeAlpha, float strikeHeat, double tau, double decayStart, double revealProgress,
            boolean snapTerrain, GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp,
            ArcBuffer out
    ) {
        double rev = Math.clamp(revealProgress, 0.0, 1.0);
        boolean clipOnMissing = snapTerrain && ground.whenMissing() == GroundFollowSpec.MissingBehavior.HIDE;
        int stripIdx = out.beginStrip(elementSlot, phaseVisit, arcId, pulseIdx,
                additive, isFork, texture, coreRatio, glowRatio, branchDepth);

        double floatPos = rev * segs;
        int fullSegs = Math.min(segs, (int) Math.floor(floatPos));
        double frac = floatPos - fullSegs;
        int nextIdx = Math.min(segs, fullSegs + 1);
        double tipX = ArcFractal.lerp(lxArr[fullSegs], lxArr[nextIdx], frac);
        double tipY = ArcFractal.lerp(lyArr[fullSegs], lyArr[nextIdx], frac);
        double tipZ = ArcFractal.lerp(lzArr[fullSegs], lzArr[nextIdx], frac);
        boolean advancingLeader = rev > 1e-4 && rev < 0.999;

        double refY = posY;
        boolean clipped = false;
        double lastWx = posX, lastWy = posY, lastWz = posZ;
        int validNodes = 0;

        for (int k = 0; k <= segs; k++) {
            double u = (double) k / segs;
            double lx, ly, lz;
            float w, na, nh;
            boolean activeNode = false;
            if (rev <= 1e-4) {
                lx = lxArr[0];
                ly = lyArr[0];
                lz = lzArr[0];
                w = 0.0005f;
                na = 0.0f;
                nh = 0.0f;
            } else if (k <= fullSegs) {
                lx = lxArr[k];
                ly = lyArr[k];
                lz = lzArr[k];
                double taperMul = Math.max(isFork ? 0.04 : 0.16, 1.0 - taper * Math.pow(u, isFork ? 0.85 : 1.15));
                double breakup = ArcFractal.afterglowBreakup(tau, decayStart, strikeHash, k);
                double tipFade = isFork ? (1.0 - 0.88 * u * u) : (1.0 - 0.16 * u * u);
                w = (float) Math.max(0.001, baseWidth * taperMul * (0.35 + 0.65 * breakup));
                na = (float) Math.clamp(strikeAlpha * tipFade * breakup, 0.0, 1.0);
                double headBoost = (advancingLeader && fullSegs - k <= 1) ? 0.25 : 0.0;
                nh = (float) Math.clamp(strikeHeat * (0.45 + 0.55 * breakup) + headBoost, 0.0, 1.0);
                activeNode = true;
            } else if (k == fullSegs + 1 && frac > 1e-4) {
                lx = tipX;
                ly = tipY;
                lz = tipZ;
                double tipU = rev;
                double taperMul = Math.max(0.05, 1.0 - taper * tipU);
                w = (float) Math.max(0.001, baseWidth * taperMul * 0.82);
                na = (float) Math.clamp(strikeAlpha * 0.95, 0.0, 1.0);
                nh = (float) Math.clamp(strikeHeat + 0.28, 0.0, 1.0);
                activeNode = true;
            } else {
                lx = tipX;
                ly = tipY;
                lz = tipZ;
                w = 0.0005f;
                na = 0.0f;
                nh = 0.0f;
            }

            float nr = r0, ng = g0, nb = b0;
            if (useRimTint) {
                float tint = (float) Math.max(0.0, (u - 0.72) / 0.28);
                nr = r0 + (r1 - r0) * tint;
                ng = g0 + (g1 - g0) * tint;
                nb = b0 + (b1 - b0) * tint;
            }

            double wx = posX + basis[0] * lx + basis[3] * ly + basis[6] * lz;
            double wy = posY + basis[1] * lx + basis[4] * ly + basis[7] * lz;
            double wz = posZ + basis[2] * lx + basis[5] * ly + basis[8] * lz;

            if (snapTerrain) {
                if (clipped) {
                    wx = lastWx;
                    wy = lastWy;
                    wz = lastWz;
                    w = 0.0005f;
                    na = 0.0f;
                    nh = 0.0f;
                } else {
                    double surfY = lookupCachedTerrainY(wx, refY, wz, ground, space, terrainTmp);
                    if (Double.isFinite(surfY)) {
                        wy = surfY + ground.offsetY() + Math.max(0.0, ly);
                        refY = surfY;
                        lastWx = wx;
                        lastWy = wy;
                        lastWz = wz;
                        if (activeNode) validNodes++;
                    } else if (clipOnMissing) {
                        clipped = true;
                        if (validNodes == 0) {
                            // Root itself is over empty air: abort strip completely
                            out.discardStripIfShort(stripIdx);
                            return 0;
                        }
                        wx = lastWx;
                        wy = lastWy;
                        wz = lastWz;
                        w = 0.0005f;
                        na = 0.0f;
                        nh = 0.0f;
                    }
                }
            } else if (activeNode) {
                validNodes++;
            }

            out.appendNode(stripIdx, wx, wy, wz, w, nr, ng, nb, na, nh);
        }
        out.discardStripIfShort(stripIdx);
        return validNodes;
    }

    private double lookupCachedTerrainY(
            double wx, double refY, double wz,
            GroundFollowSpec ground, SpaceTransform space, TerrainSample terrainTmp
    ) {
        // Half-block quantization captures stairs, slabs, and crisp cliff edges without redundant column probes
        int bx = (int) Math.floor(wx * 2.0);
        int by = (int) Math.floor(refY * 2.0);
        int bz = (int) Math.floor(wz * 2.0);
        int slot = ((bx * 73856093) ^ (by * 83492791) ^ (bz * 19349663)) & TERRAIN_CACHE_MASK;
        if (terrainCacheStamp[slot] == terrainStamp
                && terrainCacheBx[slot] == bx && terrainCacheBy[slot] == by && terrainCacheBz[slot] == bz) {
            return terrainCacheFound[slot] ? terrainCacheY[slot] : Double.NaN;
        }
        boolean found = space.sampleTerrain(wx, refY, wz, ground.stepUp(), ground.maxDrop(), terrainTmp);
        terrainCacheStamp[slot] = terrainStamp;
        terrainCacheBx[slot] = bx;
        terrainCacheBy[slot] = by;
        terrainCacheBz[slot] = bz;
        terrainCacheFound[slot] = found;
        terrainCacheY[slot] = found ? terrainTmp.surfaceY : Double.NaN;
        return terrainCacheY[slot];
    }

    /**
     * Computes scaled-local endpoints so midpoint displacement jitter stays isotropic in 3D
     * regardless of anisotropic element scale (crucial for long AXIAL lightning bolts).
     */
    private void fillScaledChordEndpoints(VisualSpec.Arc spec, int arcIdx, int pulseIdx, double sx, double sy, double sz) {
        long seed = spec.seed();
        switch (spec.distribution()) {
            case SPHERE -> {
                unitVector(seed, arcIdx, pulseIdx, 10, d0Tmp);
                unitVector(seed, arcIdx, pulseIdx, 20, d1Tmp);
                double ex = d0Tmp[0] + d1Tmp[0] * 0.52;
                double ey = d0Tmp[1] + d1Tmp[1] * 0.52;
                double ez = d0Tmp[2] + d1Tmp[2] * 0.52;
                double eLen = Math.hypot(Math.hypot(ex, ey), ez);
                if (eLen > 1e-6) {
                    d1Tmp[0] = ex / eLen;
                    d1Tmp[1] = ey / eLen;
                    d1Tmp[2] = ez / eLen;
                }
                double r0 = ArcFractal.lerp(spec.minRadius(), Math.max(spec.minRadius(), spec.maxRadius() * 0.28),
                        ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = ArcFractal.lerp(Math.max(spec.minRadius() * 1.15, spec.maxRadius() * 0.68), spec.maxRadius(),
                        ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 22)));
                startTmp[0] = d0Tmp[0] * r0 * sx;
                startTmp[1] = d0Tmp[1] * r0 * sy;
                startTmp[2] = d0Tmp[2] * r0 * sz;
                endTmp[0] = d1Tmp[0] * r1 * sx;
                endTmp[1] = d1Tmp[1] * r1 * sy;
                endTmp[2] = d1Tmp[2] * r1 * sz;
            }
            case CYLINDER -> {
                double a0 = ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 10)) * TAU;
                double a1 = a0 + ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 20)) * spec.surfaceSpan() * 0.85;
                double r0 = ArcFractal.lerp(spec.minRadius(), spec.maxRadius(), ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = ArcFractal.lerp(spec.minRadius(), spec.maxRadius(), ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 22)));
                double z0 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 13)) * spec.maxRadius();
                double z1 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 23)) * spec.maxRadius();
                startTmp[0] = r0 * Math.cos(a0) * sx;
                startTmp[1] = r0 * Math.sin(a0) * sy;
                startTmp[2] = z0 * sz;
                endTmp[0] = r1 * Math.cos(a1) * sx;
                endTmp[1] = r1 * Math.sin(a1) * sy;
                endTmp[2] = (Math.abs(z1 - z0) < 0.08 ? z0 + spec.maxRadius() * 0.5 : z1) * sz;
            }
            case CONE -> {
                double a0 = ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 10)) * TAU;
                double a1 = a0 + ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 20)) * 0.65;
                double z1 = ArcFractal.lerp(Math.max(0.25, spec.minRadius()), spec.maxRadius() * 1.8,
                        ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 23)));
                double flare = z1 * Math.tan(Math.min(1.15, spec.surfaceSpan() * 0.45));
                double r0 = spec.minRadius() * (0.20 + 0.80 * ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = ArcFractal.lerp(spec.minRadius(), Math.max(spec.minRadius(), flare),
                        ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 22)));
                startTmp[0] = r0 * Math.cos(a0) * sx;
                startTmp[1] = r0 * Math.sin(a0) * sy;
                startTmp[2] = 0.0;
                endTmp[0] = r1 * Math.cos(a1) * sx;
                endTmp[1] = r1 * Math.sin(a1) * sy;
                endTmp[2] = z1 * sz;
            }
            case AXIAL -> {
                double sx0 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 10)) * spec.minRadius();
                double sy0 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 11)) * spec.minRadius();
                double ex1 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 20)) * spec.minRadius();
                double ey1 = ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 21)) * spec.minRadius();
                startTmp[0] = sx0 * sx;
                startTmp[1] = sy0 * sy;
                startTmp[2] = 0.0;
                endTmp[0] = ex1 * sx;
                endTmp[1] = ey1 * sy;
                endTmp[2] = spec.maxRadius() * sz;
            }
            case GROUND -> {
                int count = Math.max(1, spec.arcCount());
                double sector = TAU / count;
                double baseAz = arcIdx * sector
                        + ArcFractal.toSigned(ArcFractal.hash(seed, arcIdx, pulseIdx, 10)) * (sector * 0.36)
                        + ArcFractal.toUnit01(ArcFractal.hash(seed, 0, pulseIdx, 11)) * TAU;
                double r0 = spec.minRadius() * (0.45 + 0.55 * ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 12)));
                double r1 = ArcFractal.lerp(Math.max(spec.minRadius() * 1.25, spec.maxRadius() * 0.62), spec.maxRadius(),
                        ArcFractal.toUnit01(ArcFractal.hash(seed, arcIdx, pulseIdx, 22)));
                double c = Math.cos(baseAz), s = Math.sin(baseAz);
                startTmp[0] = c * r0 * sx;
                startTmp[1] = 0.04;
                startTmp[2] = s * r0 * sz;
                endTmp[0] = c * r1 * sx;
                endTmp[1] = 0.04;
                endTmp[2] = s * r1 * sz;
            }
            case RADIAL -> throw new IllegalStateException("Radial arcs have their own endpoints");
        }
    }

    private static void unitVector(long seed, int a, int b, int salt, double[] out3) {
        double z = ArcFractal.toSigned(ArcFractal.hash(seed, a, b, salt));
        double phi = ArcFractal.toUnit01(ArcFractal.hash(seed, a, b, salt + 1)) * TAU;
        double rXY = Math.sqrt(Math.max(0.0, 1.0 - z * z));
        out3[0] = rXY * Math.cos(phi);
        out3[1] = rXY * Math.sin(phi);
        out3[2] = z;
    }
}
