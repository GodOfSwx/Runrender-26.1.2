package dev.runrender.presentation;

import java.util.Arrays;

/** Reusable SoA buffer holding particle trail strips ordered oldest -> newest per particle. */
public final class TrailBuffer {
    private int stripCap;
    private int stripCount;
    private int[] stripPoolIndex;
    private int[] stripEpoch;
    private int[] stripPhaseVisit;
    private boolean[] stripAdditive;
    private String[] stripTexture;
    private int[] stripStart;
    private int[] stripLength;

    private int pointCap;
    private int pointCount;
    private double[] x, y, z;
    private float[] width, r, g, b, a;
    private int[] lookupByPoolIndex;
    // Only simulator snapshots need timing. Untimed/manual and presentation buffers stay lean.
    private double snapshotTime = Double.NaN;
    private double[] born, expiredThrough;

    public TrailBuffer(int initialStrips, int initialPoints) {
        this.stripCap = Math.max(16, initialStrips);
        this.stripPoolIndex = new int[stripCap];
        this.stripEpoch = new int[stripCap];
        this.stripPhaseVisit = new int[stripCap];
        this.stripAdditive = new boolean[stripCap];
        this.stripTexture = new String[stripCap];
        this.stripStart = new int[stripCap];
        this.stripLength = new int[stripCap];

        this.pointCap = Math.max(64, initialPoints);
        this.x = new double[pointCap];
        this.y = new double[pointCap];
        this.z = new double[pointCap];
        this.width = new float[pointCap];
        this.r = new float[pointCap];
        this.g = new float[pointCap];
        this.b = new float[pointCap];
        this.a = new float[pointCap];
        this.lookupByPoolIndex = new int[Math.max(32, initialStrips * 2)];
        Arrays.fill(this.lookupByPoolIndex, -1);
    }

    public void beginSnapshot(double time) {
        clear();
        snapshotTime = time;
    }

    private void ensureTiming() {
        if (born == null) {
            born = new double[pointCap];
            expiredThrough = new double[stripCap];
        }
    }

    public void clear() {
        snapshotTime = Double.NaN;
        for (int i = 0; i < stripCount; i++) {
            int p = stripPoolIndex[i];
            if (p >= 0 && p < lookupByPoolIndex.length) {
                lookupByPoolIndex[p] = -1;
            }
        }
        stripCount = 0;
        pointCount = 0;
    }

    private void ensurePoolLookup(int poolIndex) {
        if (poolIndex < lookupByPoolIndex.length) return;
        int oldLen = lookupByPoolIndex.length;
        int newLen = Math.max(poolIndex + 1, oldLen * 2);
        lookupByPoolIndex = Arrays.copyOf(lookupByPoolIndex, newLen);
        Arrays.fill(lookupByPoolIndex, oldLen, newLen, -1);
    }

    private void ensureStripCapacity(int needed) {
        if (needed <= stripCap) return;
        int n = Math.max(needed, stripCap * 2);
        stripPoolIndex = Arrays.copyOf(stripPoolIndex, n);
        stripEpoch = Arrays.copyOf(stripEpoch, n);
        stripPhaseVisit = Arrays.copyOf(stripPhaseVisit, n);
        stripAdditive = Arrays.copyOf(stripAdditive, n);
        stripTexture = Arrays.copyOf(stripTexture, n);
        stripStart = Arrays.copyOf(stripStart, n);
        stripLength = Arrays.copyOf(stripLength, n);
        if (expiredThrough != null) expiredThrough = Arrays.copyOf(expiredThrough, n);
        stripCap = n;
    }

    private void ensurePointCapacity(int needed) {
        if (needed <= pointCap) return;
        int n = Math.max(needed, pointCap * 2);
        x = Arrays.copyOf(x, n);
        y = Arrays.copyOf(y, n);
        z = Arrays.copyOf(z, n);
        width = Arrays.copyOf(width, n);
        r = Arrays.copyOf(r, n);
        g = Arrays.copyOf(g, n);
        b = Arrays.copyOf(b, n);
        a = Arrays.copyOf(a, n);
        if (born != null) born = Arrays.copyOf(born, n);
        pointCap = n;
    }

    public int beginStrip(int poolIndex, int epoch, int phaseVisit, boolean additive, String texture) {
        return beginStrip(poolIndex, epoch, phaseVisit, additive, texture, Double.NEGATIVE_INFINITY);
    }

    public int beginStrip(int poolIndex, int epoch, int phaseVisit, boolean additive, String texture,
                          double expiredAt) {
        int s = stripCount;
        ensureStripCapacity(s + 1);
        stripCount = s + 1;
        stripPoolIndex[s] = poolIndex;
        stripEpoch[s] = epoch;
        stripPhaseVisit[s] = phaseVisit;
        stripAdditive[s] = additive;
        stripTexture[s] = texture;
        stripStart[s] = pointCount;
        stripLength[s] = 0;
        if (!Double.isNaN(snapshotTime)) {
            ensureTiming();
            expiredThrough[s] = expiredAt;
        }
        if (poolIndex >= 0) {
            ensurePoolLookup(poolIndex);
            lookupByPoolIndex[poolIndex] = s;
        }
        return s;
    }

    public void appendPoint(int stripIndex, double px, double py, double pz, float w, float red, float green, float blue, float alpha) {
        appendPoint(stripIndex, px, py, pz, w, red, green, blue, alpha, snapshotTime);
    }

    public void appendPoint(int stripIndex, double px, double py, double pz, float w, float red, float green,
                            float blue, float alpha, double at) {
        int p = pointCount;
        ensurePointCapacity(p + 1);
        pointCount = p + 1;
        x[p] = px;
        y[p] = py;
        z[p] = pz;
        width[p] = w;
        r[p] = red;
        g[p] = green;
        b[p] = blue;
        a[p] = alpha;
        if (born != null) born[p] = at;
        stripLength[stripIndex]++;
    }

    /** Append [first, end) to the current presentation strip, without importing simulator times. */
    void appendUntimedPoints(int strip, TrailBuffer src, int first, int end) {
        if (first >= end) return;
        int length = end - first;
        int dst = pointCount;
        ensurePointCapacity(dst + length);
        copyPointData(src, first, dst, length);
        // An output buffer may previously have held a timed snapshot.
        if (born != null) Arrays.fill(born, dst, dst + length, Double.NaN);
        stripLength[strip] += length;
        pointCount = dst + length;
    }

    private void copyPointData(TrailBuffer src, int first, int dst, int length) {
        System.arraycopy(src.x, first, x, dst, length);
        System.arraycopy(src.y, first, y, dst, length);
        System.arraycopy(src.z, first, z, dst, length);
        System.arraycopy(src.width, first, width, dst, length);
        System.arraycopy(src.r, first, r, dst, length);
        System.arraycopy(src.g, first, g, dst, length);
        System.arraycopy(src.b, first, b, dst, length);
        System.arraycopy(src.a, first, a, dst, length);
    }

    public void discardStripIfSinglePoint(int stripIndex) {
        if (stripLength[stripIndex] < 2) {
            int p = stripPoolIndex[stripIndex];
            if (p >= 0 && p < lookupByPoolIndex.length && lookupByPoolIndex[p] == stripIndex) {
                lookupByPoolIndex[p] = -1;
            }
            pointCount -= stripLength[stripIndex];
            stripCount = stripIndex;
        }
    }

    public void copyFrom(TrailBuffer src) {
        beginSnapshot(src.snapshotTime);
        if (src.stripCount == 0 || src.pointCount == 0) return;
        ensureStripCapacity(src.stripCount);
        ensurePointCapacity(src.pointCount);
        this.stripCount = src.stripCount;
        this.pointCount = src.pointCount;
        if (!Double.isNaN(snapshotTime)) {
            ensureTiming();
            System.arraycopy(src.born, 0, born, 0, pointCount);
            System.arraycopy(src.expiredThrough, 0, expiredThrough, 0, stripCount);
        }
        System.arraycopy(src.stripPoolIndex, 0, stripPoolIndex, 0, stripCount);
        System.arraycopy(src.stripEpoch, 0, stripEpoch, 0, stripCount);
        System.arraycopy(src.stripPhaseVisit, 0, stripPhaseVisit, 0, stripCount);
        System.arraycopy(src.stripAdditive, 0, stripAdditive, 0, stripCount);
        System.arraycopy(src.stripTexture, 0, stripTexture, 0, stripCount);
        System.arraycopy(src.stripStart, 0, stripStart, 0, stripCount);
        System.arraycopy(src.stripLength, 0, stripLength, 0, stripCount);

        copyPointData(src, 0, 0, pointCount);
        for (int s = 0; s < stripCount; s++) {
            int p = stripPoolIndex[s];
            if (p >= 0) {
                ensurePoolLookup(p);
                lookupByPoolIndex[p] = s;
            }
        }
    }

    public int findMatchingStrip(int poolIndex, int epoch, int phaseVisit) {
        if (poolIndex >= 0 && poolIndex < lookupByPoolIndex.length) {
            int idx = lookupByPoolIndex[poolIndex];
            if (idx >= 0 && idx < stripCount
                    && stripPoolIndex[idx] == poolIndex
                    && stripEpoch[idx] == epoch
                    && stripPhaseVisit[idx] == phaseVisit) {
                return idx;
            }
            return -1;
        }
        for (int i = 0; i < stripCount; i++) {
            if (stripPoolIndex[i] == poolIndex && stripEpoch[i] == epoch && stripPhaseVisit[i] == phaseVisit) {
                return i;
            }
        }
        return -1;
    }

    double snapshotTime() { return snapshotTime; }
    double born(int p) { return born[p]; }
    double expiredThrough(int strip) { return expiredThrough[strip]; }

    public int stripCount() { return stripCount; }
    public int pointCount() { return pointCount; }
    public int stripPoolIndex(int s) { return stripPoolIndex[s]; }
    public int stripEpoch(int s) { return stripEpoch[s]; }
    public int stripPhaseVisit(int s) { return stripPhaseVisit[s]; }
    public boolean stripAdditive(int s) { return stripAdditive[s]; }
    public String stripTexture(int s) { return stripTexture[s]; }
    public int stripStart(int s) { return stripStart[s]; }
    public int stripLength(int s) { return stripLength[s]; }

    public double x(int p) { return x[p]; }
    public double y(int p) { return y[p]; }
    public double z(int p) { return z[p]; }
    public float width(int p) { return width[p]; }
    public float r(int p) { return r[p]; }
    public float g(int p) { return g[p]; }
    public float b(int p) { return b[p]; }
    public float a(int p) { return a[p]; }
}
