package dev.runrender.presentation;

import java.util.Arrays;

/** Reusable SoA buffer holding segmented branching electric arc strips and nodes. */
public final class ArcBuffer {
    private int stripCap;
    private int stripCount;
    private int[] elementSlot;
    private int[] phaseVisit;
    private int[] arcId;
    private int[] pulseIndex;
    private boolean[] additive;
    private boolean[] fork;
    private String[] texture;
    private float[] coreRatio;
    private float[] glowRatio;
    private byte[] branchDepth;
    private int[] nodeStart;
    private int[] nodeCount;

    private int nodeCap;
    private int totalNodeCount;
    private double[] x, y, z;
    private float[] width, r, g, b, a, heat;
    private int[] stripLookup;
    private int lookupLoad;
    private int lastInsertBucket = -1;

    public ArcBuffer(int initialStrips, int initialNodes) {
        this.stripCap = Math.max(16, initialStrips);
        this.elementSlot = new int[stripCap];
        this.phaseVisit = new int[stripCap];
        this.arcId = new int[stripCap];
        this.pulseIndex = new int[stripCap];
        this.additive = new boolean[stripCap];
        this.fork = new boolean[stripCap];
        this.texture = new String[stripCap];
        this.coreRatio = new float[stripCap];
        this.glowRatio = new float[stripCap];
        this.branchDepth = new byte[stripCap];
        this.nodeStart = new int[stripCap];
        this.nodeCount = new int[stripCap];

        this.nodeCap = Math.max(64, initialNodes);
        this.x = new double[nodeCap];
        this.y = new double[nodeCap];
        this.z = new double[nodeCap];
        this.width = new float[nodeCap];
        this.r = new float[nodeCap];
        this.g = new float[nodeCap];
        this.b = new float[nodeCap];
        this.a = new float[nodeCap];
        this.heat = new float[nodeCap];
        this.stripLookup = new int[Math.max(64, Integer.highestOneBit(stripCap * 4 - 1) << 1)];
        Arrays.fill(this.stripLookup, -1);
    }

    public void clear() {
        stripCount = 0;
        totalNodeCount = 0;
        lastInsertBucket = -1;
        if (lookupLoad > 0) {
            Arrays.fill(stripLookup, -1);
            lookupLoad = 0;
        }
    }

    private static int hashKey(int elSlot, int visit, int id, int pulse) {
        int h = elSlot * 0x9E3779B9 ^ visit * 0x85EBCA6B ^ id * 0xC2B2AE35 ^ pulse * 0x27D4EB2F;
        return h ^ (h >>> 16);
    }

    private void indexStrip(int s) {
        if ((lookupLoad + 1) * 2 >= stripLookup.length) {
            rehashStripLookup(stripLookup.length * 2);
        }
        int mask = stripLookup.length - 1;
        int bucket = hashKey(elementSlot[s], phaseVisit[s], arcId[s], pulseIndex[s]) & mask;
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
            int bucket = hashKey(elementSlot[s], phaseVisit[s], arcId[s], pulseIndex[s]) & mask;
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
        arcId = Arrays.copyOf(arcId, n);
        pulseIndex = Arrays.copyOf(pulseIndex, n);
        additive = Arrays.copyOf(additive, n);
        fork = Arrays.copyOf(fork, n);
        texture = Arrays.copyOf(texture, n);
        coreRatio = Arrays.copyOf(coreRatio, n);
        glowRatio = Arrays.copyOf(glowRatio, n);
        branchDepth = Arrays.copyOf(branchDepth, n);
        nodeStart = Arrays.copyOf(nodeStart, n);
        nodeCount = Arrays.copyOf(nodeCount, n);
        stripCap = n;
    }

    private void ensureNodeCapacity(int needed) {
        if (needed <= nodeCap) return;
        int n = Math.max(needed, nodeCap * 2);
        x = Arrays.copyOf(x, n);
        y = Arrays.copyOf(y, n);
        z = Arrays.copyOf(z, n);
        width = Arrays.copyOf(width, n);
        r = Arrays.copyOf(r, n);
        g = Arrays.copyOf(g, n);
        b = Arrays.copyOf(b, n);
        a = Arrays.copyOf(a, n);
        heat = Arrays.copyOf(heat, n);
        nodeCap = n;
    }

    public int beginStrip(
            int elSlot, int visit, int id, int pulse,
            boolean isAdditive, boolean isFork, String tex, float stripCoreRatio
    ) {
        return beginStrip(elSlot, visit, id, pulse, isAdditive, isFork, tex, stripCoreRatio, 3.2f, isFork ? 1 : 0);
    }

    public int beginStrip(
            int elSlot, int visit, int id, int pulse,
            boolean isAdditive, boolean isFork, String tex, float stripCoreRatio,
            float stripGlowRatio, int stripBranchDepth
    ) {
        int s = stripCount;
        ensureStripCapacity(s + 1);
        elementSlot[s] = elSlot;
        phaseVisit[s] = visit;
        arcId[s] = id;
        pulseIndex[s] = pulse;
        additive[s] = isAdditive;
        fork[s] = isFork;
        texture[s] = tex;
        coreRatio[s] = stripCoreRatio;
        glowRatio[s] = Math.max(1.0f, stripGlowRatio);
        branchDepth[s] = (byte) Math.clamp(stripBranchDepth, 0, 7);
        nodeStart[s] = totalNodeCount;
        nodeCount[s] = 0;
        // A growth rehash visits [0, stripCount). Do not include the pending strip twice.
        indexStrip(s);
        stripCount = s + 1;
        return s;
    }

    public void appendNode(
            int stripIndex, double px, double py, double pz,
            float w, float red, float green, float blue, float alpha
    ) {
        appendNode(stripIndex, px, py, pz, w, red, green, blue, alpha, 0.85f);
    }

    public void appendNode(
            int stripIndex, double px, double py, double pz,
            float w, float red, float green, float blue, float alpha, float nodeHeat
    ) {
        int p = totalNodeCount;
        ensureNodeCapacity(p + 1);
        totalNodeCount = p + 1;
        x[p] = px;
        y[p] = py;
        z[p] = pz;
        width[p] = w;
        r[p] = red;
        g[p] = green;
        b[p] = blue;
        a[p] = alpha;
        heat[p] = Math.clamp(nodeHeat, 0.0f, 1.0f);
        nodeCount[stripIndex]++;
    }

    public void discardStripIfShort(int stripIndex) {
        if (nodeCount[stripIndex] < 2) {
            if (lastInsertBucket >= 0 && stripLookup[lastInsertBucket] == stripIndex) {
                stripLookup[lastInsertBucket] = -2;
                lastInsertBucket = -1;
            }
            totalNodeCount -= nodeCount[stripIndex];
            stripCount = stripIndex;
        }
    }

    public void copyFrom(ArcBuffer src) {
        clear();
        if (src.stripCount == 0 || src.totalNodeCount == 0) return;
        ensureStripCapacity(src.stripCount);
        ensureNodeCapacity(src.totalNodeCount);
        this.stripCount = src.stripCount;
        this.totalNodeCount = src.totalNodeCount;

        System.arraycopy(src.elementSlot, 0, elementSlot, 0, stripCount);
        System.arraycopy(src.phaseVisit, 0, phaseVisit, 0, stripCount);
        System.arraycopy(src.arcId, 0, arcId, 0, stripCount);
        System.arraycopy(src.pulseIndex, 0, pulseIndex, 0, stripCount);
        System.arraycopy(src.additive, 0, additive, 0, stripCount);
        System.arraycopy(src.fork, 0, fork, 0, stripCount);
        System.arraycopy(src.texture, 0, texture, 0, stripCount);
        System.arraycopy(src.coreRatio, 0, coreRatio, 0, stripCount);
        System.arraycopy(src.glowRatio, 0, glowRatio, 0, stripCount);
        System.arraycopy(src.branchDepth, 0, branchDepth, 0, stripCount);
        System.arraycopy(src.nodeStart, 0, nodeStart, 0, stripCount);
        System.arraycopy(src.nodeCount, 0, nodeCount, 0, stripCount);

        System.arraycopy(src.x, 0, x, 0, totalNodeCount);
        System.arraycopy(src.y, 0, y, 0, totalNodeCount);
        System.arraycopy(src.z, 0, z, 0, totalNodeCount);
        System.arraycopy(src.width, 0, width, 0, totalNodeCount);
        System.arraycopy(src.r, 0, r, 0, totalNodeCount);
        System.arraycopy(src.g, 0, g, 0, totalNodeCount);
        System.arraycopy(src.b, 0, b, 0, totalNodeCount);
        System.arraycopy(src.a, 0, a, 0, totalNodeCount);
        System.arraycopy(src.heat, 0, heat, 0, totalNodeCount);
        if (stripCount * 2 >= stripLookup.length) {
            rehashStripLookup(Math.max(64, Integer.highestOneBit(stripCount * 4 - 1) << 1));
        } else {
            for (int s = 0; s < stripCount; s++) {
                indexStrip(s);
            }
        }
    }

    public int findMatchingStrip(int elSlot, int visit, int id, int pulse) {
        int mask = stripLookup.length - 1;
        int bucket = hashKey(elSlot, visit, id, pulse) & mask;
        while (true) {
            int s = stripLookup[bucket];
            if (s == -1) return -1;
            if (s >= 0 && s < stripCount
                    && elementSlot[s] == elSlot && phaseVisit[s] == visit
                    && arcId[s] == id && pulseIndex[s] == pulse) {
                return s;
            }
            bucket = (bucket + 1) & mask;
        }
    }

    public int stripCount() { return stripCount; }
    public int totalNodeCount() { return totalNodeCount; }
    public int elementSlot(int s) { return elementSlot[s]; }
    public int phaseVisit(int s) { return phaseVisit[s]; }
    public int arcId(int s) { return arcId[s]; }
    public int pulseIndex(int s) { return pulseIndex[s]; }
    public boolean additive(int s) { return additive[s]; }
    public boolean fork(int s) { return fork[s]; }
    public String texture(int s) { return texture[s]; }
    public float coreRatio(int s) { return coreRatio[s]; }
    public float glowRatio(int s) { return glowRatio[s]; }
    public int branchDepth(int s) { return branchDepth[s]; }
    public int nodeStart(int s) { return nodeStart[s]; }
    public int nodeCount(int s) { return nodeCount[s]; }

    public double x(int p) { return x[p]; }
    public double y(int p) { return y[p]; }
    public double z(int p) { return z[p]; }
    public float width(int p) { return width[p]; }
    public float r(int p) { return r[p]; }
    public float g(int p) { return g[p]; }
    public float b(int p) { return b[p]; }
    public float a(int p) { return a[p]; }
    public float heat(int p) { return heat[p]; }
}
