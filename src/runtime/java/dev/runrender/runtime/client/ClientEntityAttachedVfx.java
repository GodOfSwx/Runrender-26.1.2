package dev.runrender.runtime.client;

import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.simulation.ArcFractal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;

/**
 * Client-side 3D renderer for entity-attached dynamic effects (0 custom shaders, 100% Iris-safe,
 * 120 Hz substepped, zero steady-state heap allocation):
 * <ul>
 *     <li><b>Weapon Swing Trails:</b> world-space 3D blade sweep ribbons tracking an entity's live hand &amp; weapon tip.</li>
 *     <li><b>Dynamic 2-Endpoint 3D Tethers:</b> catenary, twin-helical, and multi-arc 3D tubes linking two moving
 *     entities ({@code A <-> B}) or chain-lightning hops ({@code A -> B -> C}).</li>
 * </ul>
 */
public final class ClientEntityAttachedVfx {
    private static final int MAX_TRAILS = 16;
    private static final int TRAIL_RING_SIZE = 40;
    private static final int MAX_TETHERS = 48;
    private static final int TETHER_SEGMENTS = 18;
    private static final int SUBSTEPS_PER_TICK = 6; // 120 Hz
    private static final double SUBSTEP_DT = 0.05 / SUBSTEPS_PER_TICK;

    private static final WeaponTrailSlot[] TRAILS = new WeaponTrailSlot[MAX_TRAILS];
    private static final DynamicTetherSlot[] TETHERS = new DynamicTetherSlot[MAX_TETHERS];
    private static final VfxGeometry GEOMETRY = new VfxGeometry(-102L);
    private static final double[] POSE_SCRATCH = new double[6];
    private static final double[] TETHER_PT = new double[3];
    private static final double[] TETHER_COLLAR_BASIS = {1, 0, 0, 0, 0, 1, 0, -1, 0};
    private static final double[] TETHER_ARC_X = new double[ArcFractal.MAX_SEGMENTS + 1];
    private static final double[] TETHER_ARC_Y = new double[ArcFractal.MAX_SEGMENTS + 1];
    private static final double[] TETHER_ARC_Z = new double[ArcFractal.MAX_SEGMENTS + 1];
    private static final int[] TETHER_STACK_LO = new int[ArcFractal.MAX_SEGMENTS + 2];
    private static final int[] TETHER_STACK_HI = new int[ArcFractal.MAX_SEGMENTS + 2];
    private static final double[] TETHER_STACK_AMP = new double[ArcFractal.MAX_SEGMENTS + 2];
    private static final double[] TETHER_U = new double[3];
    private static final double[] TETHER_V = new double[3];
    private static final double[] TETHER_CADENCE = new double[4];

    private static ClientLevel activeLevel;
    private static int trailCursor;
    private static int tetherCursor;

    static {
        for (int i = 0; i < MAX_TRAILS; i++) TRAILS[i] = new WeaponTrailSlot();
        for (int i = 0; i < MAX_TETHERS; i++) TETHERS[i] = new DynamicTetherSlot();
    }

    private ClientEntityAttachedVfx() {}

    public static void onWeaponTrail(EnginePayloads.WeaponTrailCue msg) {
        if (msg == null) return;
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            return;
        }
        if (mc == null || mc.level == null) return;
        if (activeLevel != mc.level) {
            clear();
            activeLevel = mc.level;
        }
        WeaponTrailSlot slot = findTrailSlot(msg.entityId(), msg.offHand());
        slot.active = true;
        slot.entityId = msg.entityId();
        slot.offHand = msg.offHand();
        slot.primaryArgb = msg.primaryArgb();
        slot.edgeArgb = msg.edgeArgb();
        slot.length = msg.length();
        slot.style = msg.style();
        slot.prevAgeSec = 0.0;
        slot.ageSec = 0.0;
        slot.durationSec = msg.durationSec();
        slot.sampleCount = 0;
        slot.sampleHead = 0;

        Entity entity = mc.level.getEntity(msg.entityId());
        if (entity != null) {
            sampleLiveWeaponPose(entity, msg.offHand(), 0.0f, 0.0, msg.length(), msg.style(), POSE_SCRATCH);
            slot.pushSample(POSE_SCRATCH[0], POSE_SCRATCH[1], POSE_SCRATCH[2],
                    POSE_SCRATCH[3], POSE_SCRATCH[4], POSE_SCRATCH[5], 0.0);
        }
    }

    public static void onDynamicTether(EnginePayloads.DynamicTetherCue msg) {
        if (msg == null) return;
        if (msg.durationSec() <= 0.0f) {
            stopTether(msg.tetherId());
            return;
        }
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            return;
        }
        if (mc != null && mc.level != null && activeLevel != mc.level) {
            clear();
            activeLevel = mc.level;
        }
        DynamicTetherSlot slot = findTetherSlot(msg.tetherId());
        slot.active = true;
        slot.tetherId = msg.tetherId();
        slot.sourceEntityId = msg.sourceEntityId();
        slot.targetEntityId = msg.targetEntityId();
        slot.sx = msg.sx(); slot.sy = msg.sy(); slot.sz = msg.sz();
        slot.tx = msg.tx(); slot.ty = msg.ty(); slot.tz = msg.tz();
        slot.primaryArgb = msg.primaryArgb();
        slot.coreArgb = msg.coreArgb();
        slot.radius = msg.radius();
        slot.sag = msg.sag();
        slot.style = msg.style();
        slot.prevAgeSec = 0.0;
        slot.ageSec = 0.0;
        slot.durationSec = msg.durationSec();
    }

    static void stopTether(long tetherId) {
        if (tetherId <= 0L) return;
        for (int i = 0; i < MAX_TETHERS; i++) {
            if (TETHERS[i].active && TETHERS[i].tetherId == tetherId) {
                TETHERS[i].active = false;
            }
        }
    }

    private static WeaponTrailSlot findTrailSlot(int entityId, boolean offHand) {
        for (int i = 0; i < MAX_TRAILS; i++) {
            WeaponTrailSlot s = TRAILS[i];
            if (s.active && s.entityId == entityId && s.offHand == offHand) {
                return s;
            }
        }
        for (int i = 0; i < MAX_TRAILS; i++) {
            int idx = (trailCursor + i) % MAX_TRAILS;
            if (!TRAILS[idx].active) {
                trailCursor = (idx + 1) % MAX_TRAILS;
                return TRAILS[idx];
            }
        }
        WeaponTrailSlot victim = TRAILS[trailCursor];
        trailCursor = (trailCursor + 1) % MAX_TRAILS;
        return victim;
    }

    private static DynamicTetherSlot findTetherSlot(long tetherId) {
        if (tetherId > 0L) {
            for (int i = 0; i < MAX_TETHERS; i++) {
                if (TETHERS[i].active && TETHERS[i].tetherId == tetherId) {
                    return TETHERS[i];
                }
            }
        }
        for (int i = 0; i < MAX_TETHERS; i++) {
            int idx = (tetherCursor + i) % MAX_TETHERS;
            if (!TETHERS[idx].active) {
                tetherCursor = (idx + 1) % MAX_TETHERS;
                return TETHERS[idx];
            }
        }
        DynamicTetherSlot victim = TETHERS[tetherCursor];
        tetherCursor = (tetherCursor + 1) % MAX_TETHERS;
        return victim;
    }

    static void tick(ClientLevel level) {
        if (level == null) {
            clear();
            return;
        }
        if (activeLevel != level) {
            clear();
            activeLevel = level;
        }

        // Step weapon trails at 120 Hz (6 substeps per tick) for smooth curved slash geometry
        for (int i = 0; i < MAX_TRAILS; i++) {
            WeaponTrailSlot slot = TRAILS[i];
            if (!slot.active) continue;
            slot.prevAgeSec = slot.ageSec;
            Entity entity = level.getEntity(slot.entityId);
            if (entity == null || !entity.isAlive()) {
                slot.ageSec += 0.05;
                if (slot.ageSec >= slot.durationSec) slot.active = false;
                continue;
            }
            for (int s = 1; s <= SUBSTEPS_PER_TICK; s++) {
                double nextAge = slot.prevAgeSec + s * SUBSTEP_DT;
                if (nextAge > slot.durationSec + 0.18) {
                    slot.active = false;
                    break;
                }
                if (nextAge <= slot.durationSec) {
                    float subFrac = (float) s / SUBSTEPS_PER_TICK;
                    double cueProgress = Math.clamp(nextAge / Math.max(0.08, slot.durationSec), 0.0, 1.0);
                    sampleLiveWeaponPose(entity, slot.offHand, subFrac, cueProgress, slot.length, slot.style, POSE_SCRATCH);
                    slot.pushSample(POSE_SCRATCH[0], POSE_SCRATCH[1], POSE_SCRATCH[2],
                            POSE_SCRATCH[3], POSE_SCRATCH[4], POSE_SCRATCH[5], nextAge);
                }
                slot.ageSec = nextAge;
            }
            if (slot.ageSec >= slot.durationSec + 0.16) {
                slot.active = false;
            }
        }

        for (int i = 0; i < MAX_TETHERS; i++) {
            DynamicTetherSlot t = TETHERS[i];
            if (!t.active) continue;
            t.prevAgeSec = t.ageSec;
            // Extraction still samples between these endpoints. Retire only after
            // the interval that contained the fade-out, not as soon as it ends.
            if (t.prevAgeSec >= t.durationSec) {
                t.active = false;
            } else {
                t.ageSec += VfxPlayback.TICK_SECONDS;
            }
        }
    }

    static VfxGeometry extract(ClientLevel level, CameraRenderState camera, float partialTick, VfxFrameBudget frame) {
        if (level == null || camera == null || camera.pos == null) return null;
        boolean any = false;
        for (int i = 0; i < MAX_TRAILS; i++) {
            if (TRAILS[i].active) { any = true; break; }
        }
        if (!any) {
            for (int i = 0; i < MAX_TETHERS; i++) {
                if (TETHERS[i].active) { any = true; break; }
            }
        }
        if (!any) return null;

        GEOMETRY.begin(camera, frame);
        double f = Math.clamp(partialTick, 0.0, 1.0);

        for (int i = 0; i < MAX_TRAILS; i++) {
            WeaponTrailSlot slot = TRAILS[i];
            if (!slot.active || slot.sampleCount < 1) continue;
            extractWeaponTrail(level, slot, (float) f);
        }

        for (int i = 0; i < MAX_TETHERS; i++) {
            DynamicTetherSlot t = TETHERS[i];
            if (!t.active) continue;
            extractDynamicTether(level, t, f);
        }

        return GEOMETRY.hasGeometry() ? GEOMETRY : null;
    }

    private static void extractWeaponTrail(ClientLevel level, WeaponTrailSlot slot, float partialTick) {
        double liveAge = slot.renderAge(partialTick);

        Entity entity = level.getEntity(slot.entityId);
        boolean hasLiveEdge = entity != null && entity.isAlive() && liveAge <= slot.durationSec;
        if (hasLiveEdge) {
            double cueProgress = Math.clamp(liveAge / Math.max(0.08, slot.durationSec), 0.0, 1.0);
            sampleLiveWeaponPose(entity, slot.offHand, partialTick, cueProgress, slot.length, slot.style, POSE_SCRATCH);
        }

        submitWeaponTrail(GEOMETRY, slot, liveAge, hasLiveEdge ? POSE_SCRATCH : null);
    }

    static void submitWeaponTrail(VfxGeometry geometry, WeaponTrailSlot slot, double liveAge, double[] livePose) {
        // Simulation already stored the full tick. Clip a read-only prefix to this frame;
        // replace the coincident sample with the live pose, but retain it during tail fade.
        // A float partial tick can round a substep boundary by a few ns.
        double cutoff = livePose == null ? liveAge + 1.0e-12 : liveAge - 1.0e-8;
        int history = slot.sampleCount;
        while (history > 0 && slot.times[slot.oldestIndex(history - 1)] > cutoff) history--;
        int totalPoints = history + (livePose != null ? 1 : 0);
        if (totalPoints < 2) return;

        double fadeWindow = Math.max(0.24, slot.durationSec * 0.72);
        var mainBatch = geometry.batch(null, false);
        var coreBatch = geometry.batch(null, true);
        int baseAlpha = Math.max(120, ARGB.alpha(slot.primaryArgb));
        int edgeAlpha = Math.max(160, ARGB.alpha(slot.edgeArgb));

        double prevHx = 0, prevHy = 0, prevHz = 0, prevTx = 0, prevTy = 0, prevTz = 0;
        double prevAlpha = 0.0;
        boolean hasPrev = false;

        for (int k = 0; k < totalPoints; k++) {
            double hx, hy, hz, tx, ty, tz, sampleAge;
            if (k < history) {
                int idx = slot.oldestIndex(k);
                hx = slot.hx[idx]; hy = slot.hy[idx]; hz = slot.hz[idx];
                tx = slot.tx[idx]; ty = slot.ty[idx]; tz = slot.tz[idx];
                sampleAge = slot.times[idx];
            } else {
                hx = livePose[0]; hy = livePose[1]; hz = livePose[2];
                tx = livePose[3]; ty = livePose[4]; tz = livePose[5];
                sampleAge = liveAge;
            }

            double ageDelta = Math.max(0.0, liveAge - sampleAge);
            double tailFade = Math.clamp(1.0 - ageDelta / fadeWindow, 0.0, 1.0);
            tailFade = tailFade * tailFade;
            if (hasPrev && (prevAlpha > 1e-3 || tailFade > 1e-3)) {
                int cHilt0 = withAlpha(slot.primaryArgb, (int) Math.round(baseAlpha * 0.25 * prevAlpha));
                int cTip0 = withAlpha(slot.edgeArgb, (int) Math.round(edgeAlpha * prevAlpha));
                int cHilt1 = withAlpha(slot.primaryArgb, (int) Math.round(baseAlpha * 0.25 * tailFade));
                int cTip1 = withAlpha(slot.edgeArgb, (int) Math.round(edgeAlpha * tailFade));

                // Main blade sweep quad (double-sided visibility via translucent untextured batch)
                geometry.texturedQuad(mainBatch,
                        prevHx, prevHy, prevHz, 0f, 0f, cHilt0,
                        prevTx, prevTy, prevTz, 1f, 0f, cTip0,
                        tx, ty, tz, 1f, 1f, cTip1,
                        hx, hy, hz, 0f, 1f, cHilt1);

                // Additive razor edge along outer 48% of the weapon blade
                double pMx = prevHx + (prevTx - prevHx) * 0.52;
                double pMy = prevHy + (prevTy - prevHy) * 0.52;
                double pMz = prevHz + (prevTz - prevHz) * 0.52;
                double cMx = hx + (tx - hx) * 0.52;
                double cMy = hy + (ty - hy) * 0.52;
                double cMz = hz + (tz - hz) * 0.52;
                int coreMid0 = withAlpha(slot.primaryArgb, (int) Math.round(140 * prevAlpha));
                int coreMid1 = withAlpha(slot.primaryArgb, (int) Math.round(140 * tailFade));
                int coreTip0 = withAlpha(0xFFFFFFFF, (int) Math.round(230 * prevAlpha));
                int coreTip1 = withAlpha(0xFFFFFFFF, (int) Math.round(230 * tailFade));
                geometry.texturedQuad(coreBatch,
                        pMx, pMy, pMz, 0f, 0f, coreMid0,
                        prevTx, prevTy, prevTz, 1f, 0f, coreTip0,
                        tx, ty, tz, 1f, 1f, coreTip1,
                        cMx, cMy, cMz, 0f, 1f, coreMid1);
            }
            prevHx = hx; prevHy = hy; prevHz = hz;
            prevTx = tx; prevTy = ty; prevTz = tz;
            prevAlpha = tailFade;
            hasPrev = true;
        }
    }

    private static void extractDynamicTether(ClientLevel level, DynamicTetherSlot t, double partialTick) {
        double age = t.prevAgeSec + (t.ageSec - t.prevAgeSec) * partialTick;
        double alphaMul = computeTetherAlpha(age, t.durationSec);
        if (alphaMul <= 1e-3) return;

        // Match Entity.getPosition(float) without a temporary Vec3 for each live endpoint.
        double fraction = (float) partialTick;
        // Resolve endpoint A live from source entity (if present) or fallback world point
        double ax = t.sx, ay = t.sy, az = t.sz;
        if (t.sourceEntityId >= 0) {
            Entity src = level.getEntity(t.sourceEntityId);
            if (src != null) {
                ax = Mth.lerp(fraction, src.xo, src.getX());
                ay = Mth.lerp(fraction, src.yo, src.getY());
                az = Mth.lerp(fraction, src.zo, src.getZ());
                ay += src.getBbHeight() * 0.62;
                t.sx = ax; t.sy = ay; t.sz = az;
            }
        }
        // Resolve endpoint B live from target entity (if present) or fallback world point
        double bx = t.tx, by = t.ty, bz = t.tz;
        if (t.targetEntityId >= 0) {
            Entity dst = level.getEntity(t.targetEntityId);
            if (dst != null) {
                bx = Mth.lerp(fraction, dst.xo, dst.getX());
                by = Mth.lerp(fraction, dst.yo, dst.getY());
                bz = Mth.lerp(fraction, dst.zo, dst.getZ());
                by += dst.getBbHeight() * 0.52;
                t.tx = bx; t.ty = by; t.tz = bz;
            }
        }

        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double dist = Math.hypot(Math.hypot(dx, dy), dz);
        if (dist < 0.08) return;

        if (t.style == EnginePayloads.TETHER_LIGHTNING) {
            extractLightningTether(t, ax, ay, az, bx, by, bz, dist, age, alphaMul);
            return;
        }

        int outerCol = withAlpha(t.primaryArgb, (int) Math.round(Math.max(150, ARGB.alpha(t.primaryArgb)) * alphaMul));
        int coreCol = withAlpha(t.coreArgb, (int) Math.round(Math.max(200, ARGB.alpha(t.coreArgb)) * alphaMul));
        var outerBatch = GEOMETRY.batch(null, false);
        var addBatch = GEOMETRY.batch(null, true);

        int strands = t.style == EnginePayloads.TETHER_CHAIN_ENERGY ? 1 : 2;
        for (int strand = 0; strand < strands; strand++) {
            // Outer 3D cylindrical tube
            GEOMETRY.beginStrip();
            for (int s = 0; s <= TETHER_SEGMENTS; s++) {
                double frac = s / (double) TETHER_SEGMENTS;
                evaluateTetherPoint(ax, ay, az, bx, by, bz, frac, t.sag, age, t.style, strand, TETHER_PT);
                double widthPulse = t.radius * 2.0 * (0.85 + 0.25 * Math.sin(frac * Math.PI * 3.0 - age * 10.0));
                GEOMETRY.stripPoint(TETHER_PT[0], TETHER_PT[1], TETHER_PT[2], widthPulse, outerCol);
            }
            GEOMETRY.ribbonQuads += GEOMETRY.finishTubeStrip(outerBatch, 6);

            // Inner glowing additive 3D core tube
            GEOMETRY.beginStrip();
            for (int s = 0; s <= TETHER_SEGMENTS; s++) {
                double frac = s / (double) TETHER_SEGMENTS;
                evaluateTetherPoint(ax, ay, az, bx, by, bz, frac, t.sag, age, t.style, strand, TETHER_PT);
                GEOMETRY.stripPoint(TETHER_PT[0], TETHER_PT[1], TETHER_PT[2], t.radius * 0.95, coreCol);
            }
            GEOMETRY.ribbonQuads += GEOMETRY.finishTubeStrip(addBatch, 5);
        }

        // For CHAIN_ENERGY, add pulsing 3D collar rings around target endpoint B
        if (t.style == EnginePayloads.TETHER_CHAIN_ENERGY) {
            double collarR = 0.55;
            Entity dst = t.targetEntityId >= 0 ? level.getEntity(t.targetEntityId) : null;
            if (dst != null) collarR = Math.max(0.45, dst.getBbWidth() * 0.72);
            GEOMETRY.radial(bx, by, bz, collarR * 2.0, collarR * 2.0, 0.80, TETHER_COLLAR_BASIS, 0, coreCol, true);
        }
    }

    private static void extractLightningTether(
            DynamicTetherSlot t,
            double ax, double ay, double az,
            double bx, double by, double bz,
            double dist, double age, double alphaMul
    ) {
        int segs = Math.clamp((int) Math.round(8.0 + dist * 1.4), 8, 28);
        double jitter = Math.clamp(0.14 + 0.06 / Math.max(0.5, dist * 0.25), 0.14, 0.28);
        long seed = (long) t.tetherId * 0x9E3779B97F4A7C15L ^ 0x517CC1B727220A95L;
        int baseAlpha = Math.max(180, ARGB.alpha(t.primaryArgb));

        for (int strand = 0; strand < 2; strand++) {
            double freq = strand == 0 ? 7.5 : 11.5;
            double phase = age * freq + strand * 0.43;
            int pulseIdx = (int) Math.floor(phase);
            double tau = phase - pulseIdx;
            long strikeHash = ArcFractal.hash(seed, strand, pulseIdx, 409);
            ArcFractal.evaluateCadence(tau, strand == 0 ? 0.14 : 0.10, 2, strikeHash, TETHER_CADENCE);
            double intensity = TETHER_CADENCE[1];
            double heat = TETHER_CADENCE[2];
            double widthMul = TETHER_CADENCE[3];
            if (intensity <= 0.03) continue;

            ArcFractal.subdivideChord(ax, ay, az, bx, by, bz,
                    segs, jitter * (strand == 0 ? 1.0 : 1.35), 0.58, tau,
                    seed, strand, pulseIdx, 0,
                    TETHER_ARC_X, TETHER_ARC_Y, TETHER_ARC_Z,
                    TETHER_STACK_LO, TETHER_STACK_HI, TETHER_STACK_AMP, TETHER_U, TETHER_V);

            double coreWidth = Math.max(0.015, t.radius * (strand == 0 ? 0.95 : 0.52) * widthMul);
            int nodeCol = withAlpha(t.primaryArgb, (int) Math.round(baseAlpha * alphaMul * intensity * (strand == 0 ? 1.0 : 0.72)));
            float nodeHeat = (float) Math.clamp(heat * (strand == 0 ? 1.0 : 0.80), 0.0, 1.0);

            GEOMETRY.beginStrip();
            for (int k = 0; k <= segs; k++) {
                double u = (double) k / segs;
                double breakup = ArcFractal.afterglowBreakup(tau, 0.64, strikeHash, k);
                int c = withAlpha(nodeCol, (int) Math.round(ARGB.alpha(nodeCol) * breakup));
                double w = coreWidth * (0.75 + 0.35 * Math.sin(u * Math.PI)) * (0.45 + 0.55 * breakup);
                GEOMETRY.stripPoint(TETHER_ARC_X[k], TETHER_ARC_Y[k], TETHER_ARC_Z[k], w, c, (float) (nodeHeat * breakup));
            }
            GEOMETRY.arcQuads += GEOMETRY.finishArcStrip(true, 0.36, strand == 0 ? 4.2 : 3.4, strand);

            // Emit 2 short crackling Lichtenberg twigs off the primary bolt
            if (strand == 0 && segs >= 8) {
                for (int f = 0; f < 2; f++) {
                    int attach = Math.clamp((int) Math.round(segs * (0.28 + 0.38 * f)), 2, segs - 2);
                    double fx = TETHER_ARC_X[attach + 1] - TETHER_ARC_X[attach];
                    double fy = TETHER_ARC_Y[attach + 1] - TETHER_ARC_Y[attach];
                    double fz = TETHER_ARC_Z[attach + 1] - TETHER_ARC_Z[attach];
                    double fLen = Math.hypot(Math.hypot(fx, fy), fz);
                    if (fLen < 1e-4) continue;
                    fx /= fLen; fy /= fLen; fz /= fLen;
                    ArcFractal.orthonormalFrame(fx, fy, fz, TETHER_U, TETHER_V);
                    long fh = ArcFractal.hash(seed, f + 10, pulseIdx, 701);
                    double ang = Math.toRadians(22.0 + 24.0 * ArcFractal.toUnit01(fh));
                    double azim = ArcFractal.toUnit01(ArcFractal.mix64(fh)) * Math.TAU;
                    double cA = Math.cos(ang), sA = Math.sin(ang);
                    double cZ = Math.cos(azim), sZ = Math.sin(azim);
                    double dirX = fx * cA + (TETHER_U[0] * cZ + TETHER_V[0] * sZ) * sA;
                    double dirY = fy * cA + (TETHER_U[1] * cZ + TETHER_V[1] * sZ) * sA;
                    double dirZ = fz * cA + (TETHER_U[2] * cZ + TETHER_V[2] * sZ) * sA;
                    double twigLen = dist * (0.20 + 0.14 * ArcFractal.toUnit01(ArcFractal.mix64(fh ^ 13L)));
                    double ox = TETHER_ARC_X[attach], oy = TETHER_ARC_Y[attach], oz = TETHER_ARC_Z[attach];
                    int twigSegs = Math.max(4, segs / 3);

                    ArcFractal.subdivideChord(ox, oy, oz, ox + dirX * twigLen, oy + dirY * twigLen, oz + dirZ * twigLen,
                            twigSegs, jitter * 1.2, 0.60, tau, seed, f + 10, pulseIdx, f + 1,
                            TETHER_ARC_X, TETHER_ARC_Y, TETHER_ARC_Z,
                            TETHER_STACK_LO, TETHER_STACK_HI, TETHER_STACK_AMP, TETHER_U, TETHER_V);

                    GEOMETRY.beginStrip();
                    for (int k = 0; k <= twigSegs; k++) {
                        double u = (double) k / twigSegs;
                        double fade = (1.0 - 0.88 * u * u) * ArcFractal.afterglowBreakup(tau, 0.64, strikeHash ^ (f + 1), k);
                        int c = withAlpha(t.primaryArgb, (int) Math.round(baseAlpha * alphaMul * intensity * 0.72 * fade));
                        GEOMETRY.stripPoint(TETHER_ARC_X[k], TETHER_ARC_Y[k], TETHER_ARC_Z[k],
                                coreWidth * 0.52 * (1.0 - 0.90 * u), c, (float) (nodeHeat * 0.82 * fade));
                    }
                    GEOMETRY.arcQuads += GEOMETRY.finishArcStrip(true, 0.30, 3.2, 1);
                }
            }
        }
    }

    /**
     * Computes live 3D weapon hilt &amp; tip world positions for any entity (also reused by {@code ANCHOR_ENTITY_HAND}).
     */
    static void sampleLiveWeaponPose(
            Entity entity, boolean offHand, float partialTick,
            double cueProgress, double bladeLength, byte style, double[] out6
    ) {
        // Same interpolation as Entity.getPosition, without a Vec3 per hand per frame.
        double x = net.minecraft.util.Mth.lerp(partialTick, entity.xo, entity.getX());
        double y = net.minecraft.util.Mth.lerp(partialTick, entity.yo, entity.getY());
        double z = net.minecraft.util.Mth.lerp(partialTick, entity.zo, entity.getZ());
        float lookYaw = entity.getViewYRot(partialTick);
        float lookPitch = entity.getViewXRot(partialTick);
        float bodyYaw = lookYaw;
        double armSign = offHand ? -1.0 : 1.0;
        double swing = cueProgress;

        if (entity instanceof LivingEntity living) {
            bodyYaw = living.yBodyRotO + (living.yBodyRot - living.yBodyRotO) * partialTick;
            boolean rightMain = living.getMainArm() == HumanoidArm.RIGHT;
            armSign = (rightMain ^ offHand) ? 1.0 : -1.0;
            float vanillaSwing = living.getAttackAnim(partialTick);
            if (vanillaSwing > 0.001f) {
                swing = Math.max(swing, vanillaSwing);
            }
        }
        computeWeaponPose(x, y, z, entity.getBbHeight(), bodyYaw, lookYaw, lookPitch,
                armSign, swing, bladeLength, style, out6);
    }

    /**
     * Pure-JVM kinematic weapon pose calculation (unit-testable without Minecraft world).
     * Writes {@code [hiltX, hiltY, hiltZ, tipX, tipY, tipZ]} into {@code out6}.
     */
    static void computeWeaponPose(
            double ex, double ey, double ez, double bbHeight,
            double bodyYawDeg, double lookYawDeg, double lookPitchDeg,
            double armSign, double swingProgress, double bladeLength, byte style, double[] out6
    ) {
        double bodyRad = Math.toRadians(bodyYawDeg);
        // Minecraft yaw=0 faces +Z; right-hand vector is (-cos(yaw), 0, -sin(yaw))
        double bodyFwdX = -Math.sin(bodyRad);
        double bodyFwdZ = Math.cos(bodyRad);
        double bodyRightX = -Math.cos(bodyRad);
        double bodyRightZ = -Math.sin(bodyRad);

        double shX = ex + bodyRightX * (0.36 * armSign) + bodyFwdX * 0.10;
        double shY = ey + Math.max(0.45, bbHeight * 0.72);
        double shZ = ez + bodyRightZ * (0.36 * armSign) + bodyFwdZ * 0.10;

        double s = Math.clamp(swingProgress, 0.0, 1.0);
        double ease = 1.0 - Math.pow(1.0 - s, 3.0);

        double yawRad = Math.toRadians(lookYawDeg);
        double pitchRad = Math.toRadians(lookPitchDeg);

        if (style == EnginePayloads.TRAIL_THRUST) {
            double thrustExt = 0.45 + 0.55 * Math.sin(s * Math.PI);
            double cp = Math.cos(pitchRad);
            double fx = -Math.sin(yawRad) * cp;
            double fy = -Math.sin(pitchRad);
            double fz = Math.cos(yawRad) * cp;
            double hx = shX + fx * thrustExt;
            double hy = shY + fy * thrustExt;
            double hz = shZ + fz * thrustExt;
            out6[0] = hx; out6[1] = hy; out6[2] = hz;
            out6[3] = hx + fx * bladeLength;
            out6[4] = hy + fy * bladeLength;
            out6[5] = hz + fz * bladeLength;
            return;
        }

        // Broad horizontal-diagonal slash arc across the caster's front (reverses cleanly on TRAIL_SLASH_REVERSE)
        boolean reverse = style == EnginePayloads.TRAIL_SLASH_REVERSE;
        double sweepSign = reverse ? -armSign : armSign;
        double sweepYaw = yawRad + sweepSign * (1.22 - 2.48 * ease);
        double sweepPitch = pitchRad + (reverse ? (0.28 - 0.62 * ease) : (-0.28 + 0.62 * ease));
        double cp = Math.cos(sweepPitch);
        double armFx = -Math.sin(sweepYaw) * cp;
        double armFy = -Math.sin(sweepPitch);
        double armFz = Math.cos(sweepYaw) * cp;

        double hx = shX + armFx * 0.54;
        double hy = shY + armFy * 0.54;
        double hz = shZ + armFz * 0.54;

        // Blade tilts slightly forward-outward from the forearm so the sweep covers a vivid 3D arc
        double tipYaw = sweepYaw - sweepSign * 0.22;
        double tipPitch = sweepPitch + 0.12;
        double tcp = Math.cos(tipPitch);
        double bFx = -Math.sin(tipYaw) * tcp;
        double bFy = -Math.sin(tipPitch);
        double bFz = Math.cos(tipYaw) * tcp;

        out6[0] = hx; out6[1] = hy; out6[2] = hz;
        out6[3] = hx + bFx * bladeLength;
        out6[4] = hy + bFy * bladeLength;
        out6[5] = hz + bFz * bladeLength;
    }

    /**
     * Pure-JVM 3D catenary / lightning / twin-helix tether evaluator (unit-testable without Minecraft world).
     */
    static void evaluateTetherPoint(
            double ax, double ay, double az,
            double bx, double by, double bz,
            double t, double sag, double timeSec, byte style, int strand, double[] out3
    ) {
        double u = Math.clamp(t, 0.0, 1.0);
        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double dist = Math.hypot(Math.hypot(dx, dy), dz);
        double px = ax + dx * u;
        double py = ay + dy * u;
        double pz = az + dz * u;

        // Catenary sag relaxes when endpoints pull taut at long range
        double tensionScale = Math.clamp(1.30 - dist / 24.0, 0.22, 1.20);
        double env = 4.0 * u * (1.0 - u);
        py -= env * sag * tensionScale;

        if (dist > 1e-5) {
            double fx = dx / dist, fy = dy / dist, fz = dz / dist;
            // Perpendicular orthonormal pair (ux,uy,uz) and (vx,vy,vz)
            double ux, uy, uz;
            if (Math.abs(fy) < 0.94) {
                ux = -fz; uy = 0.0; uz = fx;
            } else {
                ux = 1.0; uy = 0.0; uz = 0.0;
            }
            double uLen = Math.hypot(Math.hypot(ux, uy), uz);
            ux /= uLen; uy /= uLen; uz /= uLen;
            double vx = fy * uz - fz * uy;
            double vy = fz * ux - fx * uz;
            double vz = fx * uy - fy * ux;

            double sinEnv = Math.sin(u * Math.PI);
            if (style == EnginePayloads.TETHER_LIGHTNING) {
                double phase = timeSec * 22.0 + strand * 3.7;
                double amp = Math.min(0.45, 0.14 + dist * 0.032) * sinEnv;
                double j1 = Math.sin(u * 21.0 + phase) * 0.58 + Math.sin(u * 43.0 - phase * 1.4) * 0.42;
                double j2 = Math.cos(u * 19.0 - phase * 1.2) * 0.55 + Math.cos(u * 37.0 + phase * 1.7) * 0.45;
                px += (ux * j1 + vx * j2) * amp;
                py += (uy * j1 + vy * j2) * amp;
                pz += (uz * j1 + vz * j2) * amp;
            } else if (style == EnginePayloads.TETHER_ARCANE_BIND) {
                double theta = u * Math.TAU * 3.0 - timeSec * 7.5 + strand * Math.PI;
                double r = 0.22 * sinEnv;
                double c = Math.cos(theta), s = Math.sin(theta);
                px += (ux * c + vx * s) * r;
                py += (uy * c + vy * s) * r;
                pz += (uz * c + vz * s) * r;
            } else {
                // CHAIN_ENERGY: subtle harmonic sway along the taut chain
                double sway = Math.sin(u * Math.PI * 2.0 - timeSec * 6.5) * 0.07 * sinEnv;
                px += ux * sway;
                py += uy * sway;
                pz += uz * sway;
            }
        }
        out3[0] = px;
        out3[1] = py;
        out3[2] = pz;
    }

    static double computeTetherAlpha(double age, double duration) {
        if (duration <= 1e-6 || age < 0.0 || age >= duration) return 0.0;
        double fadeIn = Math.clamp(age / Math.min(0.08, duration * 0.25), 0.0, 1.0);
        double fadeOut = Math.clamp((duration - age) / Math.min(0.22, duration * 0.35), 0.0, 1.0);
        return fadeIn * fadeOut;
    }

    private static int withAlpha(int argb, int alpha) {
        return (Math.clamp(alpha, 0, 255) << 24) | (argb & 0xFFFFFF);
    }

    static void clearForLevel(ClientLevel level) {
        if (activeLevel == level) clear();
    }

    static void clear() {
        activeLevel = null;
        for (int i = 0; i < MAX_TRAILS; i++) TRAILS[i].active = false;
        for (int i = 0; i < MAX_TETHERS; i++) TETHERS[i].active = false;
    }

    static int activeTetherCountForTest() {
        int c = 0;
        for (DynamicTetherSlot t : TETHERS) if (t.active) c++;
        return c;
    }

    static final class WeaponTrailSlot {
        boolean active;
        int entityId;
        boolean offHand;
        int primaryArgb, edgeArgb;
        float length;
        byte style;
        double prevAgeSec, ageSec, durationSec;

        final double[] hx = new double[TRAIL_RING_SIZE];
        final double[] hy = new double[TRAIL_RING_SIZE];
        final double[] hz = new double[TRAIL_RING_SIZE];
        final double[] tx = new double[TRAIL_RING_SIZE];
        final double[] ty = new double[TRAIL_RING_SIZE];
        final double[] tz = new double[TRAIL_RING_SIZE];
        final double[] times = new double[TRAIL_RING_SIZE];
        int sampleHead;
        int sampleCount;

        double renderAge(float fraction) {
            return prevAgeSec + (ageSec - prevAgeSec) * fraction;
        }

        void pushSample(double hxV, double hyV, double hzV, double txV, double tyV, double tzV, double tSec) {
            int idx = sampleHead;
            hx[idx] = hxV; hy[idx] = hyV; hz[idx] = hzV;
            tx[idx] = txV; ty[idx] = tyV; tz[idx] = tzV;
            times[idx] = tSec;
            sampleHead = (sampleHead + 1) % TRAIL_RING_SIZE;
            if (sampleCount < TRAIL_RING_SIZE) sampleCount++;
        }

        int oldestIndex(int offsetFromOldest) {
            int start = (sampleHead - sampleCount + TRAIL_RING_SIZE) % TRAIL_RING_SIZE;
            return (start + offsetFromOldest) % TRAIL_RING_SIZE;
        }
    }

    private static final class DynamicTetherSlot {
        boolean active;
        long tetherId;
        int sourceEntityId, targetEntityId;
        double sx, sy, sz, tx, ty, tz;
        int primaryArgb, coreArgb;
        float radius, sag;
        byte style;
        double prevAgeSec, ageSec, durationSec;
    }
}
