package dev.runrender.simulation;

import dev.runrender.model.BlendMode;
import dev.runrender.model.VdfLimits;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.presentation.RibbonSpline;

/** Zero-allocation phase-isolated ribbon trail state machine supporting clean cross-phase fadeout. */
public final class RibbonSimulator {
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

        RibbonSlot(int maxPoints) {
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
    private final float[] rgbaTmp = new float[4];

    public RibbonSimulator(int maxStrips, int maxPointsPerStrip) {
        var pool = VdfLimits.checkedRibbonPool(maxStrips, maxPointsPerStrip);
        this.maxPoints = pool.pointsPerStrip();
        this.slots = new RibbonSlot[pool.strips()];
        for (int i = 0; i < slots.length; i++) {
            this.slots[i] = new RibbonSlot(this.maxPoints);
        }
    }

    public void resetAll() {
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
        if (dt <= 0.0) return;
        float fdt = (float) dt;
        for (RibbonSlot s : slots) {
            if (!s.active || s.count == 0) continue;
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
                s.active = false;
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
            if (s.active && s.elementSlot == elementSlot && s.phaseVisit == phaseVisit && s.count > 0) {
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
        RibbonSlot slot = findOrAcquire(elementSlot, phaseVisit);
        if (!slot.active) {
            slot.active = true;
            slot.elementSlot = elementSlot;
            slot.phaseVisit = phaseVisit;
            slot.head = 0;
            slot.count = 0;
            slot.nextRunSeq = 0;
            slot.nextSampleSeq = 0;
            slot.pendingBreak = false;
        }
        slot.spec = spec;
        slot.material = material;
        slot.baseR = r;
        slot.baseG = g;
        slot.baseB = b;
        slot.baseA = a;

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

        int cap = Math.min(maxPoints, spec.maxPoints());
        int writeIdx = (slot.head + slot.count) % maxPoints;
        if (slot.count == cap) {
            slot.head = (slot.head + 1) % maxPoints;
        } else {
            slot.count++;
        }
        slot.x[writeIdx] = px;
        slot.y[writeIdx] = py;
        slot.z[writeIdx] = pz;
        slot.arcDist[writeIdx] = prevDist + segDist;
        slot.nx[writeIdx] = normalX;
        slot.ny[writeIdx] = normalY;
        slot.nz[writeIdx] = normalZ;
        slot.age[writeIdx] = 0.0f;
        slot.runSeq[writeIdx] = slot.nextRunSeq;
        slot.sampleSeq[writeIdx] = slot.nextSampleSeq++;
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

            int activeSeq = Integer.MIN_VALUE;
            int strip = -1;
            for (int k = 0; k < s.count; k++) {
                int idx = (s.head + k) % maxPoints;
                int seq = s.runSeq[idx];
                if (strip < 0 || seq != activeSeq) {
                    if (strip >= 0) {
                        out.discardStripIfSinglePoint(strip);
                    }
                    activeSeq = seq;
                    strip = out.beginStrip(s.elementSlot, s.phaseVisit, seq, additive, s.material.texture(),
                            facingMode, tubeSides, (float) s.spec.tileLength());
                    if (enhanced) {
                        out.configureStyle(strip, s.spec.style(), subdivisions, styled ? (float) s.spec.edgeSoftness() : 0f,
                                (float) s.spec.uvScroll(), (float) s.spec.twistRate());
                    }
                }
                double frac = Math.clamp(s.age[idx] / maxLife, 0.0, 1.0);
                float width = (float) Math.max(0.002, s.spec.widthOverLife().sample(frac));
                s.spec.colorOverLife().sample(frac, rgbaTmp, 0);
                float rr = (float) Math.clamp(rgbaTmp[0] * s.baseR, 0.0, 1.0);
                float gg = (float) Math.clamp(rgbaTmp[1] * s.baseG, 0.0, 1.0);
                float bb = (float) Math.clamp(rgbaTmp[2] * s.baseB, 0.0, 1.0);
                float aa = (float) Math.clamp(rgbaTmp[3] * s.baseA, 0.0, 1.0);
                out.appendPoint(strip, s.x[idx], s.y[idx], s.z[idx], width, rr, gg, bb, aa,
                        s.nx[idx], s.ny[idx], s.nz[idx], (float) s.arcDist[idx], s.sampleSeq[idx]);
                if (styled) out.setLastPointAge((float) frac);
            }
            if (strip >= 0) {
                out.discardStripIfSinglePoint(strip);
            }
        }
    }
}
