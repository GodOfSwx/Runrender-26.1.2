package dev.runrender.simulation;

import dev.runrender.model.BlendMode;
import dev.runrender.model.VdfLimits;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.RibbonSpline;

import java.util.Arrays;

/** Zero-allocation phase-isolated ribbon trail state machine supporting clean cross-phase fadeout. */
public final class RibbonSimulator {
    private static final int MAX_CROSSINGS = 16;
    private static final int SAMPLE_STRIDE = 7; // age, fraction, width, RGBA
    private static final int MAX_CACHED_SAMPLES = 4096;
    private static final int MAX_SAMPLES_PER_STRIP = 128;

    private static final class RibbonSlot {
        boolean active;
        int elementSlot;
        int phaseVisit;
        VisualSpec.Ribbon spec;
        VisualSpec.MaterialSpec material;
        float baseR, baseG, baseB, baseA;
        final double[] x, y, z, arcDist;
        final float[] nx, ny, nz;
        final float[] age;
        final int[] runSeq;
        final int[] sampleSeq;
        int head, count;
        int nextRunSeq;
        int nextSampleSeq;
        boolean pendingBreak;
        // DISTANCE integrates observations, not chords from the last emitted sample.
        double rawX, rawY, rawZ, rawAge, remainder, arc;
        float rawNx, rawNy, rawNz;

        // Cache only immutable curve results. Material tint and per-point data stay live.
        final float[] samples;
        final int sampleMask;

        RibbonSlot(int maxPoints, int buckets) {
            samples = buckets == 0 ? null : new float[buckets * SAMPLE_STRIDE];
            sampleMask = buckets - 1;
            this.x = new double[maxPoints];
            this.y = new double[maxPoints];
            this.z = new double[maxPoints];
            this.arcDist = new double[maxPoints];
            this.nx = new float[maxPoints];
            this.ny = new float[maxPoints];
            this.nz = new float[maxPoints];
            this.age = new float[maxPoints];
            this.runSeq = new int[maxPoints];
            this.sampleSeq = new int[maxPoints];
        }
    }

    private final RibbonSlot[] slots;
    private final int maxPoints;
    // Independent of slot reuse: an expired strip must never match a new run in the prior snapshot.
    private int nextDistanceRun;
    private final float[] directSample = new float[SAMPLE_STRIDE];

    public RibbonSimulator(int maxStrips, int maxPointsPerStrip) {
        var pool = VdfLimits.checkedRibbonPool(maxStrips, maxPointsPerStrip);
        this.maxPoints = pool.pointsPerStrip();
        this.slots = new RibbonSlot[pool.strips()];
        // At most 4096 entries across this simulator. Tiny rings use direct sampling.
        int buckets = Integer.highestOneBit(Math.min(Math.min(MAX_SAMPLES_PER_STRIP, maxPoints * 2),
                MAX_CACHED_SAMPLES / slots.length));
        for (int i = 0; i < slots.length; i++) {
            this.slots[i] = new RibbonSlot(maxPoints, maxPoints >= 16 && buckets >= 16 ? buckets : 0);
        }
    }

    public void resetAll() {
        nextDistanceRun = 0;
        for (RibbonSlot s : slots) {
            s.active = false;
            s.count = 0;
            s.head = 0;
            s.nextRunSeq = 0;
            s.nextSampleSeq = 0;
            s.pendingBreak = false;
        }
    }

    public void advanceAges(double dt) {
        advanceAges(dt, -1);
    }

    void advanceAges(double dt, int samplingVisit) {
        if (dt <= 0.0) return;
        float fdt = (float) dt;
        for (RibbonSlot s : slots) {
            if (!s.active) continue;
            boolean distance = s.spec.sampling() == VisualSpec.Ribbon.Sampling.DISTANCE;
            boolean continuous = distance && s.phaseVisit == samplingVisit && !s.pendingBreak && s.rawAge == 0.0;
            if (distance) s.rawAge += dt;
            float maxAge = (float) s.spec.lifetime();
            for (int k = 0; k < s.count; k++) {
                int idx = (s.head + k) % maxPoints;
                s.age[idx] += fdt;
            }
            while (s.count > 0 && s.age[s.head] > maxAge) {
                s.head = (s.head + 1) % maxPoints;
                s.count--;
            }
            if (s.count == 0) {
                // Even a lifetime shorter than dt can contain several new crossings. Only
                // the current visit may carry its last observation into this step.
                s.active = continuous;
                if (continuous) s.nextRunSeq = nextDistanceRun++;
                s.pendingBreak = false;
            }
        }
    }

    public boolean hasActivePoints() {
        for (RibbonSlot s : slots) {
            if (s.active && s.count >= 2) return true;
        }
        return false;
    }

    public void markBreak(int elementSlot, int phaseVisit) {
        for (RibbonSlot s : slots) {
            if (s.active && s.elementSlot == elementSlot && s.phaseVisit == phaseVisit) {
                s.pendingBreak = true;
                return;
            }
        }
    }

    public void pushSample(
            int elementSlot, int phaseVisit, VisualSpec.Ribbon spec, VisualSpec.MaterialSpec material,
            double px, double py, double pz, float r, float g, float b, float a
    ) {
        pushSample(elementSlot, phaseVisit, spec, material, px, py, pz, r, g, b, a, 0.0f, 1.0f, 0.0f);
    }

    public void pushSample(
            int elementSlot, int phaseVisit, VisualSpec.Ribbon spec, VisualSpec.MaterialSpec material,
            double px, double py, double pz, float r, float g, float b, float a,
            float normalX, float normalY, float normalZ
    ) {
        pushSample(elementSlot, phaseVisit, spec, material, px, py, pz, r, g, b, a, normalX, normalY, normalZ, 0.0);
    }

    void pushSample(
            int elementSlot, int phaseVisit, VisualSpec.Ribbon spec, VisualSpec.MaterialSpec material,
            double px, double py, double pz, float r, float g, float b, float a,
            float normalX, float normalY, float normalZ, double observationAge
    ) {
        boolean byDistance = spec.sampling() == VisualSpec.Ribbon.Sampling.DISTANCE;
        if (byDistance && (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz))) {
            markBreak(elementSlot, phaseVisit);
            return;
        }
        RibbonSlot slot = findOrAcquire(elementSlot, phaseVisit);
        if (!slot.active) {
            slot.active = true;
            slot.elementSlot = elementSlot;
            slot.phaseVisit = phaseVisit;
            slot.head = 0;
            slot.count = 0;
            slot.nextRunSeq = 0;
            slot.nextSampleSeq = 0;
            slot.pendingBreak = byDistance;
        }
        if (slot.spec != spec && slot.samples != null) Arrays.fill(slot.samples, Float.NaN);
        slot.spec = spec;
        slot.material = material;
        slot.baseR = r;
        slot.baseG = g;
        slot.baseB = b;
        slot.baseA = a;

        if (byDistance) {
            sampleDistance(slot, px, py, pz, normalX, normalY, normalZ, Math.max(0.0, observationAge));
            return;
        }

        double prevDist = 0.0;
        double segDist = 0.0;
        if (slot.pendingBreak) {
            slot.pendingBreak = false;
            if (slot.count > 0) {
                slot.nextRunSeq++;
            }
        } else if (slot.count > 0) {
            int newest = (slot.head + slot.count - 1) % maxPoints;
            double dx = px - slot.x[newest];
            double dy = py - slot.y[newest];
            double dz = pz - slot.z[newest];
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq < spec.pointSpacing() * spec.pointSpacing()) {
                return;
            }
            prevDist = slot.arcDist[newest];
            segDist = Math.sqrt(distSq);
        }

        append(slot, px, py, pz, normalX, normalY, normalZ, prevDist + segDist, 0f);
    }

    private void sampleDistance(RibbonSlot slot, double px, double py, double pz,
                                float nx, float ny, float nz, double age) {
        double dx = px - slot.rawX, dy = py - slot.rawY, dz = pz - slot.rawZ;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double spacing = slot.spec.pointSpacing();
        double total = length + slot.remainder;
        // Subtraction near a world border loses more precision than the local spacing.
        // Bound the correction to 0.001% of an interval, including for very small spacing.
        double ulp = Math.max(positionUlp(px, slot.rawX),
                Math.max(positionUlp(py, slot.rawY), positionUlp(pz, slot.rawZ)));
        double epsilon = Math.clamp(4.0 * ulp / spacing, 1e-12, 1e-5);
        int crossings = (int) (total / spacing + epsilon);
        if (slot.pendingBreak || crossings > MAX_CROSSINGS
                || !Double.isFinite(length) || slot.arc + total > Float.MAX_VALUE) {
            // No unbounded catch-up, long connector or leftover distance across a discontinuity.
            slot.pendingBreak = false;
            slot.remainder = 0.0;
            slot.arc = 0.0;
            slot.nextRunSeq = nextDistanceRun++;
            append(slot, px, py, pz, nx, ny, nz, 0.0, (float) age);
        } else if (length > 0.0) {
            for (int i = 1; i <= crossings; i++) {
                double t = Math.clamp((i * spacing - slot.remainder) / length, 0.0, 1.0);
                double x = slot.rawNx + t * (nx - slot.rawNx);
                double y = slot.rawNy + t * (ny - slot.rawNy);
                double z = slot.rawNz + t * (nz - slot.rawNz);
                double norm = Math.sqrt(x * x + y * y + z * z);
                if (!(norm > 1e-6)) {
                    x = 0.0; y = 1.0; z = 0.0; norm = 1.0;
                }
                double sampleAge = age + Math.max(0.0, slot.rawAge - age) * (1.0 - t);
                append(slot, slot.rawX + t * dx, slot.rawY + t * dy, slot.rawZ + t * dz,
                        (float) (x / norm), (float) (y / norm), (float) (z / norm),
                        slot.arc + i * spacing, (float) sampleAge);
            }
            slot.arc += crossings * spacing;
            double rest = total - crossings * spacing;
            slot.remainder = crossings > 0 && rest <= epsilon * spacing ? 0.0 : rest;
        }
        slot.rawX = px;
        slot.rawY = py;
        slot.rawZ = pz;
        slot.rawNx = nx;
        slot.rawNy = ny;
        slot.rawNz = nz;
        slot.rawAge = age;
    }

    private static double positionUlp(double a, double b) {
        return a == b ? 0.0 : Math.ulp(Math.max(Math.abs(a), Math.abs(b)));
    }

    private void append(RibbonSlot slot, double px, double py, double pz,
                        float normalX, float normalY, float normalZ, double arc, float age) {
        // Expired subsamples still contribute path distance and identity, not visible points.
        int seq = slot.nextSampleSeq++;
        if (age > (float) slot.spec.lifetime()) return;
        int cap = Math.min(maxPoints, slot.spec.maxPoints());
        int writeIdx = (slot.head + slot.count) % maxPoints;
        if (slot.count == cap) {
            slot.head = (slot.head + 1) % maxPoints;
        } else {
            slot.count++;
        }
        slot.x[writeIdx] = px;
        slot.y[writeIdx] = py;
        slot.z[writeIdx] = pz;
        slot.arcDist[writeIdx] = arc;
        slot.nx[writeIdx] = normalX;
        slot.ny[writeIdx] = normalY;
        slot.nz[writeIdx] = normalZ;
        slot.age[writeIdx] = age;
        slot.runSeq[writeIdx] = slot.nextRunSeq;
        slot.sampleSeq[writeIdx] = seq;
    }

    private RibbonSlot findOrAcquire(int elementSlot, int phaseVisit) {
        RibbonSlot free = null;
        RibbonSlot oldest = slots[0];
        for (RibbonSlot s : slots) {
            if (s.active && s.elementSlot == elementSlot && s.phaseVisit == phaseVisit) {
                return s;
            }
            if (!s.active && free == null) {
                free = s;
            }
            if (s.phaseVisit < oldest.phaseVisit) {
                oldest = s;
            }
        }
        if (free != null) return free;
        oldest.active = false;
        oldest.count = 0;
        oldest.nextRunSeq = 0;
        oldest.nextSampleSeq = 0;
        oldest.pendingBreak = false;
        return oldest;
    }

    public void exportTo(RibbonBuffer out) {
        out.clear();
        for (RibbonSlot s : slots) {
            if (!s.active || s.count < 2) continue;
            boolean additive = s.material.blend() == BlendMode.ADDITIVE;
            byte facingMode = switch (s.spec.facing()) {
                case CAMERA -> RibbonBuffer.FACING_CAMERA;
                case SURFACE -> RibbonBuffer.FACING_SURFACE;
                case TUBE -> RibbonBuffer.FACING_TUBE;
                case CROSS -> RibbonBuffer.FACING_CROSS;
            };
            int tubeSides = s.spec.tubeSides();
            boolean styled = s.spec.style() != VisualSpec.Ribbon.Style.AUTO;
            boolean enhanced = s.spec.usesEnhancedRender();
            int subdivisions = enhanced ? RibbonSpline.subdivisionsFor(s.spec.maxPoints(), s.spec.subdivisions()) : 0;
            double maxLife = s.spec.lifetime();
            float[] samples = s.spec.sampling() == VisualSpec.Ribbon.Sampling.THRESHOLD ? s.samples : null;

            int activeSeq = Integer.MIN_VALUE;
            int strip = -1;
            int idx = s.head;
            for (int k = 0; k < s.count; k++) {
                int seq = s.runSeq[idx];
                if (strip < 0 || seq != activeSeq) {
                    if (strip >= 0) {
                        out.discardStripIfSinglePoint(strip);
                    }
                    activeSeq = seq;
                    strip = out.beginStrip(s.elementSlot, s.phaseVisit, seq, additive, s.material.texture(),
                            facingMode, tubeSides, (float) s.spec.tileLength());
                    if (s.spec.sampling() == VisualSpec.Ribbon.Sampling.DISTANCE) out.markDistanceSampled(strip);
                    if (enhanced) {
                        out.configureStyle(strip, s.spec.style(), subdivisions, styled ? (float) s.spec.edgeSoftness() : 0f,
                                (float) s.spec.uvScroll(), (float) s.spec.twistRate());
                    }
                }
                float age = s.age[idx];
                float[] rgba = samples == null ? directSample : samples;
                // The bucket is approximate. Only an exact age match can reuse the sample.
                int bucket = (int) (age * (float) VdfLimits.REFERENCE_SUBSTEP_HZ + 0.5f) & s.sampleMask;
                int p = samples == null ? 0 : bucket * SAMPLE_STRIDE;
                if (samples == null || rgba[p] != age) {
                    double frac = Math.clamp(age / maxLife, 0.0, 1.0);
                    rgba[p] = age;
                    rgba[p + 1] = (float) frac;
                    rgba[p + 2] = (float) Math.max(0.002, s.spec.widthOverLife().sample(frac));
                    s.spec.colorOverLife().sample(frac, rgba, p + 3);
                }
                float fraction = rgba[p + 1];
                float width = rgba[p + 2];
                int color = p + 3;
                float rr = (float) Math.clamp(rgba[color] * s.baseR, 0.0, 1.0);
                float gg = (float) Math.clamp(rgba[color + 1] * s.baseG, 0.0, 1.0);
                float bb = (float) Math.clamp(rgba[color + 2] * s.baseB, 0.0, 1.0);
                float aa = (float) Math.clamp(rgba[color + 3] * s.baseA, 0.0, 1.0);
                out.appendPoint(strip, s.x[idx], s.y[idx], s.z[idx], width, rr, gg, bb, aa,
                        s.nx[idx], s.ny[idx], s.nz[idx], (float) s.arcDist[idx], s.sampleSeq[idx]);
                if (styled) out.setLastPointAge(fraction);
                if (++idx == maxPoints) idx = 0;
            }
            if (strip >= 0) {
                out.discardStripIfSinglePoint(strip);
            }
        }
    }
}
