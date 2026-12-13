package dev.runrender.presentation;

import dev.runrender.model.VisualSpec.Ribbon.Style;

import java.util.Arrays;

/** Reusable SoA buffer holding phase-isolated ribbon strips built from element trajectories. */
public final class RibbonBuffer {
    public static final byte FACING_CAMERA = 0;
    public static final byte FACING_SURFACE = 1;
    public static final byte FACING_TUBE = 2;
    public static final byte FACING_CROSS = 3;

    private int stripCap;
    private int stripCount;
    private int[] elementSlot;
    private int[] phaseVisit;
    private int[] stripSeq;
    private byte[] facingMode;
    private int[] tubeSides;
    private boolean[] additive, distanceSampled;
    private float[] tileLength;
    // Zero subdivisions means the untouched legacy branch.
    private byte[] subdivisions;
    private Style[] style;
    private float[] edgeSoftness, uvScroll, twistRate;
    private String[] texture;
    private int[] stripStart;
    private int[] stripLength;

    private int pointCap;
    private int pointCount;
    private double[] x, y, z;
    private float[] width, r, g, b, a;
    private float[] nx, ny, nz;
    private float[] dist, ageFraction;
    private int[] pointSampleSeq;
    private int autoSampleSeq;
    private int[] stripLookup;
    private int lookupLoad;
    private int lastInsertBucket = -1;

    public RibbonBuffer(int initialStrips, int initialPoints) {
        this.stripCap = Math.max(8, initialStrips);
        this.elementSlot = new int[stripCap];
        this.phaseVisit = new int[stripCap];
        this.stripSeq = new int[stripCap];
        this.facingMode = new byte[stripCap];
        this.tubeSides = new int[stripCap];
        this.additive = new boolean[stripCap];
        this.distanceSampled = new boolean[stripCap];
        this.tileLength = new float[stripCap];
        this.subdivisions = new byte[stripCap];
        this.style = new Style[stripCap];
        this.edgeSoftness = new float[stripCap];
        this.uvScroll = new float[stripCap];
        this.twistRate = new float[stripCap];
        this.texture = new String[stripCap];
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
        this.nx = new float[pointCap];
        this.ny = new float[pointCap];
        this.nz = new float[pointCap];
        this.dist = new float[pointCap];
        this.ageFraction = new float[pointCap];
        this.pointSampleSeq = new int[pointCap];
        this.stripLookup = new int[Math.max(32, Integer.highestOneBit(stripCap * 4 - 1) << 1)];
        Arrays.fill(this.stripLookup, -1);
    }

    public void clear() {
        stripCount = 0;
        pointCount = 0;
        autoSampleSeq = 0;
        lastInsertBucket = -1;
        if (lookupLoad > 0) {
            Arrays.fill(stripLookup, -1);
            lookupLoad = 0;
        }
    }

    private static int hashKey(int elSlot, int visit, int seq) {
        int h = elSlot * 0x9E3779B9 ^ visit * 0x85EBCA6B ^ seq * 0xC2B2AE35;
        return h ^ (h >>> 16);
    }

    private void indexStrip(int s) {
        if ((lookupLoad + 1) * 2 >= stripLookup.length) {
            rehashStripLookup(stripLookup.length * 2);
        }
        int mask = stripLookup.length - 1;
        int bucket = hashKey(elementSlot[s], phaseVisit[s], stripSeq[s]) & mask;
        while (stripLookup[bucket] >= 0) {
            bucket = (bucket + 1) & mask;
        }
        if (stripLookup[bucket] == -1) {
            lookupLoad++;
        }
        stripLookup[bucket] = s;
        lastInsertBucket = bucket;
    }

    private void rehashStripLookup(int newSize) {
        stripLookup = new int[newSize];
        Arrays.fill(stripLookup, -1);
        lookupLoad = 0;
        int mask = newSize - 1;
        for (int s = 0; s < stripCount; s++) {
            int bucket = hashKey(elementSlot[s], phaseVisit[s], stripSeq[s]) & mask;
            while (stripLookup[bucket] != -1) {
                bucket = (bucket + 1) & mask;
            }
            stripLookup[bucket] = s;
            lookupLoad++;
        }
    }

    private void ensureStripCapacity(int needed) {
        if (needed <= stripCap) return;
        int n = Math.max(needed, stripCap * 2);
        elementSlot = Arrays.copyOf(elementSlot, n);
        phaseVisit = Arrays.copyOf(phaseVisit, n);
        stripSeq = Arrays.copyOf(stripSeq, n);
        facingMode = Arrays.copyOf(facingMode, n);
        tubeSides = Arrays.copyOf(tubeSides, n);
        additive = Arrays.copyOf(additive, n);
        distanceSampled = Arrays.copyOf(distanceSampled, n);
        tileLength = Arrays.copyOf(tileLength, n);
        subdivisions = Arrays.copyOf(subdivisions, n);
        style = Arrays.copyOf(style, n);
        edgeSoftness = Arrays.copyOf(edgeSoftness, n);
        uvScroll = Arrays.copyOf(uvScroll, n);
        twistRate = Arrays.copyOf(twistRate, n);
        texture = Arrays.copyOf(texture, n);
        stripStart = Arrays.copyOf(stripStart, n);
        stripLength = Arrays.copyOf(stripLength, n);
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
        nx = Arrays.copyOf(nx, n);
        ny = Arrays.copyOf(ny, n);
        nz = Arrays.copyOf(nz, n);
        dist = Arrays.copyOf(dist, n);
        ageFraction = Arrays.copyOf(ageFraction, n);
        pointSampleSeq = Arrays.copyOf(pointSampleSeq, n);
        pointCap = n;
    }

    public int beginStrip(int elSlot, int visit, boolean isAdditive, String tex) {
        return beginStrip(elSlot, visit, 0, isAdditive, tex, FACING_CAMERA, 8, 0.0f);
    }

    public int beginStrip(int elSlot, int visit, int seq, boolean isAdditive, String tex, boolean isSurfaceAligned) {
        return beginStrip(elSlot, visit, seq, isAdditive, tex, isSurfaceAligned ? FACING_SURFACE : FACING_CAMERA, 8, 0.0f);
    }

    public int beginStrip(
            int elSlot, int visit, int seq, boolean isAdditive, String tex,
            boolean isSurfaceAligned, float stripTileLength
    ) {
        return beginStrip(elSlot, visit, seq, isAdditive, tex,
                isSurfaceAligned ? FACING_SURFACE : FACING_CAMERA, 8, stripTileLength);
    }

    public int beginStrip(
            int elSlot, int visit, int seq, boolean isAdditive, String tex,
            byte mode, int sides, float stripTileLength
    ) {
        int s = stripCount;
        ensureStripCapacity(s + 1);
        elementSlot[s] = elSlot;
        phaseVisit[s] = visit;
        stripSeq[s] = seq;
        facingMode[s] = mode;
        tubeSides[s] = sides;
        additive[s] = isAdditive;
        distanceSampled[s] = false;
        tileLength[s] = stripTileLength;
        subdivisions[s] = 0;
        style[s] = Style.AUTO;
        edgeSoftness[s] = 0;
        uvScroll[s] = 0;
        twistRate[s] = 0;
        texture[s] = tex;
        stripStart[s] = pointCount;
        stripLength[s] = 0;
        // A growth rehash visits [0, stripCount). Do not include the pending strip twice.
        indexStrip(s);
        stripCount = s + 1;
        return s;
    }

    public void appendPoint(int stripIndex, double px, double py, double pz, float w, float red, float green, float blue, float alpha) {
        appendPoint(stripIndex, px, py, pz, w, red, green, blue, alpha, 0.0f, 1.0f, 0.0f, 0.0f);
    }

    public void appendPoint(
            int stripIndex, double px, double py, double pz,
            float w, float red, float green, float blue, float alpha,
            float normalX, float normalY, float normalZ
    ) {
        appendPoint(stripIndex, px, py, pz, w, red, green, blue, alpha, normalX, normalY, normalZ, 0.0f);
    }

    public void appendPoint(
            int stripIndex, double px, double py, double pz,
            float w, float red, float green, float blue, float alpha,
            float normalX, float normalY, float normalZ, float arcDist
    ) {
        appendPoint(stripIndex, px, py, pz, w, red, green, blue, alpha, normalX, normalY, normalZ, arcDist, autoSampleSeq++);
    }

    public void appendPoint(
            int stripIndex, double px, double py, double pz,
            float w, float red, float green, float blue, float alpha,
            float normalX, float normalY, float normalZ, float arcDist, int sampleSeq
    ) {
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
        nx[p] = normalX;
        ny[p] = normalY;
        nz[p] = normalZ;
        dist[p] = arcDist;
        ageFraction[p] = 0;
        pointSampleSeq[p] = sampleSeq;
        stripLength[stripIndex]++;
    }

    public void markDistanceSampled(int strip) { distanceSampled[strip] = true; }
    boolean distanceSampled(int strip) { return distanceSampled[strip]; }

    public void configureSlash(int strip, int subdivisions, float softness) {
        configureStyle(strip, Style.SLASH, subdivisions, softness, 0, 0);
    }

    public void configureStyle(int strip, Style appearance, int divisions, float softness, float scroll, float twist) {
        subdivisions[strip] = (byte) divisions;
        style[strip] = appearance;
        edgeSoftness[strip] = softness;
        uvScroll[strip] = scroll;
        twistRate[strip] = twist;
    }

    /** Age travels with the real sample so expiration never retapers surviving points. */
    public void setLastPointAge(float fraction) {
        ageFraction[pointCount - 1] = fraction;
    }

    public void discardStripIfSinglePoint(int stripIndex) {
        if (stripLength[stripIndex] < 2) {
            if (lastInsertBucket >= 0 && stripLookup[lastInsertBucket] == stripIndex) {
                stripLookup[lastInsertBucket] = -2;
                lastInsertBucket = -1;
            }
            pointCount -= stripLength[stripIndex];
            stripCount = stripIndex;
        }
    }

    public void copyFrom(RibbonBuffer src) {
        clear();
        if (src.stripCount == 0 || src.pointCount == 0) return;
        ensureStripCapacity(src.stripCount);
        ensurePointCapacity(src.pointCount);
        this.stripCount = src.stripCount;
        this.pointCount = src.pointCount;
        this.autoSampleSeq = src.autoSampleSeq;
        System.arraycopy(src.elementSlot, 0, elementSlot, 0, stripCount);
        System.arraycopy(src.phaseVisit, 0, phaseVisit, 0, stripCount);
        System.arraycopy(src.stripSeq, 0, stripSeq, 0, stripCount);
        System.arraycopy(src.facingMode, 0, facingMode, 0, stripCount);
        System.arraycopy(src.tubeSides, 0, tubeSides, 0, stripCount);
        System.arraycopy(src.additive, 0, additive, 0, stripCount);
        System.arraycopy(src.distanceSampled, 0, distanceSampled, 0, stripCount);
        System.arraycopy(src.tileLength, 0, tileLength, 0, stripCount);
        System.arraycopy(src.subdivisions, 0, subdivisions, 0, stripCount);
        System.arraycopy(src.style, 0, style, 0, stripCount);
        System.arraycopy(src.edgeSoftness, 0, edgeSoftness, 0, stripCount);
        System.arraycopy(src.uvScroll, 0, uvScroll, 0, stripCount);
        System.arraycopy(src.twistRate, 0, twistRate, 0, stripCount);
        System.arraycopy(src.texture, 0, texture, 0, stripCount);
        System.arraycopy(src.stripStart, 0, stripStart, 0, stripCount);
        System.arraycopy(src.stripLength, 0, stripLength, 0, stripCount);

        System.arraycopy(src.x, 0, x, 0, pointCount);
        System.arraycopy(src.y, 0, y, 0, pointCount);
        System.arraycopy(src.z, 0, z, 0, pointCount);
        System.arraycopy(src.width, 0, width, 0, pointCount);
        System.arraycopy(src.r, 0, r, 0, pointCount);
        System.arraycopy(src.g, 0, g, 0, pointCount);
        System.arraycopy(src.b, 0, b, 0, pointCount);
        System.arraycopy(src.a, 0, a, 0, pointCount);
        System.arraycopy(src.nx, 0, nx, 0, pointCount);
        System.arraycopy(src.ny, 0, ny, 0, pointCount);
        System.arraycopy(src.nz, 0, nz, 0, pointCount);
        System.arraycopy(src.dist, 0, dist, 0, pointCount);
        System.arraycopy(src.ageFraction, 0, ageFraction, 0, pointCount);
        System.arraycopy(src.pointSampleSeq, 0, pointSampleSeq, 0, pointCount);
        if (stripCount * 2 >= stripLookup.length) {
            rehashStripLookup(Math.max(32, Integer.highestOneBit(stripCount * 4 - 1) << 1));
        } else {
            for (int s = 0; s < stripCount; s++) {
                indexStrip(s);
            }
        }
    }

    public int findMatchingStrip(int elSlot, int visit) {
        return findMatchingStrip(elSlot, visit, 0);
    }

    public int findMatchingStrip(int elSlot, int visit, int seq) {
        int mask = stripLookup.length - 1;
        int bucket = hashKey(elSlot, visit, seq) & mask;
        while (true) {
            int s = stripLookup[bucket];
            if (s == -1) return -1;
            if (s >= 0 && s < stripCount
                    && elementSlot[s] == elSlot && phaseVisit[s] == visit && stripSeq[s] == seq) {
                return s;
            }
            bucket = (bucket + 1) & mask;
        }
    }

    public int stripCount() { return stripCount; }
    public int pointCount() { return pointCount; }
    public int elementSlot(int s) { return elementSlot[s]; }
    public int phaseVisit(int s) { return phaseVisit[s]; }
    public int stripSeq(int s) { return stripSeq[s]; }
    public byte facingMode(int s) { return facingMode[s]; }
    public int tubeSides(int s) { return tubeSides[s]; }
    public boolean surfaceAligned(int s) { return facingMode[s] == FACING_SURFACE; }
    public boolean additive(int s) { return additive[s]; }
    public float tileLength(int s) { return tileLength[s]; }
    public String texture(int s) { return texture[s]; }
    public int slashSubdivisions(int s) { return style[s] == Style.SLASH ? subdivisions[s] : 0; }
    public int subdivisions(int s) { return subdivisions[s]; }
    public Style style(int s) { return style[s]; }
    public float edgeSoftness(int s) { return edgeSoftness[s]; }
    public float uvScroll(int s) { return uvScroll[s]; }
    public float twistRate(int s) { return twistRate[s]; }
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
    public float nx(int p) { return nx[p]; }
    public float ny(int p) { return ny[p]; }
    public float nz(int p) { return nz[p]; }
    public float dist(int p) { return dist[p]; }
    public int pointSampleSeq(int p) { return pointSampleSeq[p]; }
    public float ageFraction(int p) { return ageFraction[p]; }
}
