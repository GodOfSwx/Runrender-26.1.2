package dev.runrender.presentation;

import dev.runrender.model.Orientation;
import dev.runrender.model.VisualSpec;

import java.util.Arrays;

/** Reusable SoA buffer holding active 3D volumetric smoke emitters for slicing and interpolation. */
public final class VolumeBuffer {
    private int capacity;
    private int count;

    private int[] elementSlot;
    private int[] phaseVisit;
    private VisualSpec.VolumeSmoke[] specs;
    private double[] x, y, z;
    private double[] scaleX, scaleY, scaleZ;
    private double[] basis;
    private double[] time;
    private double[] lifeProgress;
    private int[] lookupByElementSlot;

    public VolumeBuffer(int initialCapacity) {
        allocate(Math.max(4, initialCapacity));
    }

    private void allocate(int cap) {
        this.capacity = cap;
        this.elementSlot = new int[cap];
        this.phaseVisit = new int[cap];
        this.specs = new VisualSpec.VolumeSmoke[cap];
        this.x = new double[cap];
        this.y = new double[cap];
        this.z = new double[cap];
        this.scaleX = new double[cap];
        this.scaleY = new double[cap];
        this.scaleZ = new double[cap];
        this.basis = new double[cap * 9];
        this.time = new double[cap];
        this.lifeProgress = new double[cap];
        this.lookupByElementSlot = new int[Math.max(16, cap * 2)];
        Arrays.fill(this.lookupByElementSlot, -1);
    }

    private void ensureSlotLookup(int elSlot) {
        if (elSlot < lookupByElementSlot.length) return;
        int oldLen = lookupByElementSlot.length;
        int newLen = Math.max(elSlot + 1, oldLen * 2);
        lookupByElementSlot = Arrays.copyOf(lookupByElementSlot, newLen);
        Arrays.fill(lookupByElementSlot, oldLen, newLen, -1);
    }

    public void ensureCapacity(int needed) {
        if (needed <= capacity) return;
        int n = Math.max(needed, capacity * 2);
        elementSlot = Arrays.copyOf(elementSlot, n);
        phaseVisit = Arrays.copyOf(phaseVisit, n);
        specs = Arrays.copyOf(specs, n);
        x = Arrays.copyOf(x, n);
        y = Arrays.copyOf(y, n);
        z = Arrays.copyOf(z, n);
        scaleX = Arrays.copyOf(scaleX, n);
        scaleY = Arrays.copyOf(scaleY, n);
        scaleZ = Arrays.copyOf(scaleZ, n);
        basis = Arrays.copyOf(basis, n * 9);
        time = Arrays.copyOf(time, n);
        lifeProgress = Arrays.copyOf(lifeProgress, n);
        capacity = n;
    }

    public void clear() {
        for (int i = 0; i < count; i++) {
            int s = elementSlot[i];
            if (s >= 0 && s < lookupByElementSlot.length) {
                lookupByElementSlot[s] = -1;
            }
        }
        count = 0;
    }

    public void add(
            int elSlot, int visit, VisualSpec.VolumeSmoke spec,
            double px, double py, double pz,
            double sx, double sy, double sz,
            double[] mat3, int matOffset,
            double clockTime, double progress
    ) {
        int i = count;
        ensureCapacity(i + 1);
        count = i + 1;
        elementSlot[i] = elSlot;
        phaseVisit[i] = visit;
        specs[i] = spec;
        x[i] = px;
        y[i] = py;
        z[i] = pz;
        scaleX[i] = sx;
        scaleY[i] = sy;
        scaleZ[i] = sz;
        if (mat3 != null) {
            System.arraycopy(mat3, matOffset, basis, i * 9, 9);
        } else {
            Orientation.setIdentity(basis, i * 9);
        }
        time[i] = clockTime;
        lifeProgress[i] = Math.clamp(progress, 0.0, 1.0);
        if (elSlot >= 0) {
            ensureSlotLookup(elSlot);
            lookupByElementSlot[elSlot] = i;
        }
    }

    public void copyFrom(VolumeBuffer src) {
        clear();
        if (src.count == 0) return;
        ensureCapacity(src.count);
        this.count = src.count;
        System.arraycopy(src.elementSlot, 0, elementSlot, 0, count);
        System.arraycopy(src.phaseVisit, 0, phaseVisit, 0, count);
        System.arraycopy(src.specs, 0, specs, 0, count);
        System.arraycopy(src.x, 0, x, 0, count);
        System.arraycopy(src.y, 0, y, 0, count);
        System.arraycopy(src.z, 0, z, 0, count);
        System.arraycopy(src.scaleX, 0, scaleX, 0, count);
        System.arraycopy(src.scaleY, 0, scaleY, 0, count);
        System.arraycopy(src.scaleZ, 0, scaleZ, 0, count);
        System.arraycopy(src.basis, 0, basis, 0, count * 9);
        System.arraycopy(src.time, 0, time, 0, count);
        System.arraycopy(src.lifeProgress, 0, lifeProgress, 0, count);
        for (int i = 0; i < count; i++) {
            int s = elementSlot[i];
            if (s >= 0) {
                ensureSlotLookup(s);
                lookupByElementSlot[s] = i;
            }
        }
    }

    public int findMatching(int elSlot, int visit) {
        if (elSlot >= 0 && elSlot < lookupByElementSlot.length) {
            int idx = lookupByElementSlot[elSlot];
            return (idx >= 0 && idx < count && elementSlot[idx] == elSlot && phaseVisit[idx] == visit) ? idx : -1;
        }
        for (int i = 0; i < count; i++) {
            if (elementSlot[i] == elSlot && phaseVisit[i] == visit) return i;
        }
        return -1;
    }

    public int count() { return count; }
    public int elementSlot(int i) { return elementSlot[i]; }
    public int phaseVisit(int i) { return phaseVisit[i]; }
    public VisualSpec.VolumeSmoke spec(int i) { return specs[i]; }
    public double x(int i) { return x[i]; }
    public double y(int i) { return y[i]; }
    public double z(int i) { return z[i]; }
    public double scaleX(int i) { return scaleX[i]; }
    public double scaleY(int i) { return scaleY[i]; }
    public double scaleZ(int i) { return scaleZ[i]; }
    public double basisAt(int i, int entry) { return basis[i * 9 + entry]; }
    public double[] rawBasis() { return basis; }
    public double time(int i) { return time[i]; }
    public double lifeProgress(int i) { return lifeProgress[i]; }

    /** Applies a sub-tick rigid anchor delta (translation + column-major rotation) in-place with zero allocations. */
    public void applyAnchorDelta(
            double oldX, double oldY, double oldZ,
            double newX, double newY, double newZ,
            double[] deltaRot
    ) {
        double r00 = deltaRot[0], r10 = deltaRot[1], r20 = deltaRot[2];
        double r01 = deltaRot[3], r11 = deltaRot[4], r21 = deltaRot[5];
        double r02 = deltaRot[6], r12 = deltaRot[7], r22 = deltaRot[8];
        for (int i = 0; i < count; i++) {
            double rx = x[i] - oldX, ry = y[i] - oldY, rz = z[i] - oldZ;
            x[i] = newX + r00 * rx + r01 * ry + r02 * rz;
            y[i] = newY + r10 * rx + r11 * ry + r12 * rz;
            z[i] = newZ + r20 * rx + r21 * ry + r22 * rz;

            int bOff = i * 9;
            for (int col = 0; col < 3; col++) {
                int c = bOff + col * 3;
                double bx = basis[c], by = basis[c + 1], bz = basis[c + 2];
                basis[c]     = r00 * bx + r01 * by + r02 * bz;
                basis[c + 1] = r10 * bx + r11 * by + r12 * bz;
                basis[c + 2] = r20 * bx + r21 * by + r22 * bz;
            }
        }
    }
}
