package dev.runrender.presentation;

import java.util.Arrays;

/** Reusable SoA snapshot of active simulated particles, indexed by pool identity for O(1) interpolation. */
public final class ParticleBuffer {
    public static final byte ORIENT_EULER = 0;
    public static final byte ORIENT_VELOCITY = 1;

    private int capacity;
    private int count;
    private boolean hasVelocityOrientation;
    // Materialized style of the leading run, reusable even after clear().
    private int uniformStyleLength;

    private int[] poolIndex;
    private int[] spawnEpoch;
    private int[] phaseVisit;
    private boolean[] additive;
    private String[] textures;
    private String[] meshResources;
    private double[] x, y, z;
    private float[] size;
    private float[] r, g, b, a;
    private float[] rotX, rotY, rotZ;
    private byte[] orientMode;
    private float[] basis;
    private float[] meshShading, meshRim;
    private boolean[] meshFlipV;
    private float[] u0, v0, u1, v1;

    private int[] lookupByPoolIndex;

    public ParticleBuffer(int initialCapacity, int poolLookupSize) {
        allocate(Math.max(16, initialCapacity), Math.max(16, poolLookupSize));
    }

    private void allocate(int cap, int lookupCap) {
        this.capacity = cap;
        this.poolIndex = new int[cap];
        this.spawnEpoch = new int[cap];
        this.phaseVisit = new int[cap];
        this.additive = new boolean[cap];
        this.textures = new String[cap];
        this.meshResources = new String[cap];
        this.x = new double[cap];
        this.y = new double[cap];
        this.z = new double[cap];
        this.size = new float[cap];
        this.r = new float[cap];
        this.g = new float[cap];
        this.b = new float[cap];
        this.a = new float[cap];
        this.rotX = new float[cap];
        this.rotY = new float[cap];
        this.rotZ = new float[cap];
        this.orientMode = new byte[cap];
        this.basis = new float[cap * 9];
        this.meshShading = new float[cap];
        this.meshRim = new float[cap];
        this.meshFlipV = new boolean[cap];
        this.u0 = new float[cap];
        this.v0 = new float[cap];
        this.u1 = new float[cap];
        this.v1 = new float[cap];
        Arrays.fill(this.u1, 1.0f);
        Arrays.fill(this.v1, 1.0f);
        this.lookupByPoolIndex = new int[lookupCap];
        Arrays.fill(lookupByPoolIndex, -1);
    }

    public void ensureCapacity(int needed) {
        if (needed <= capacity) return;
        int newCap = Math.max(needed, capacity * 2);
        poolIndex = Arrays.copyOf(poolIndex, newCap);
        spawnEpoch = Arrays.copyOf(spawnEpoch, newCap);
        phaseVisit = Arrays.copyOf(phaseVisit, newCap);
        additive = Arrays.copyOf(additive, newCap);
        textures = Arrays.copyOf(textures, newCap);
        meshResources = Arrays.copyOf(meshResources, newCap);
        x = Arrays.copyOf(x, newCap);
        y = Arrays.copyOf(y, newCap);
        z = Arrays.copyOf(z, newCap);
        size = Arrays.copyOf(size, newCap);
        r = Arrays.copyOf(r, newCap);
        g = Arrays.copyOf(g, newCap);
        b = Arrays.copyOf(b, newCap);
        a = Arrays.copyOf(a, newCap);
        rotX = Arrays.copyOf(rotX, newCap);
        rotY = Arrays.copyOf(rotY, newCap);
        rotZ = Arrays.copyOf(rotZ, newCap);
        orientMode = Arrays.copyOf(orientMode, newCap);
        basis = Arrays.copyOf(basis, newCap * 9);
        meshShading = Arrays.copyOf(meshShading, newCap);
        meshRim = Arrays.copyOf(meshRim, newCap);
        meshFlipV = Arrays.copyOf(meshFlipV, newCap);
        u0 = Arrays.copyOf(u0, newCap);
        v0 = Arrays.copyOf(v0, newCap);
        u1 = Arrays.copyOf(u1, newCap);
        v1 = Arrays.copyOf(v1, newCap);
        capacity = newCap;
    }

    private void ensurePoolLookup(int poolIdx) {
        if (poolIdx < lookupByPoolIndex.length) return;
        int oldLen = lookupByPoolIndex.length;
        int newLen = Math.max(poolIdx + 1, oldLen * 2);
        lookupByPoolIndex = Arrays.copyOf(lookupByPoolIndex, newLen);
        Arrays.fill(lookupByPoolIndex, oldLen, newLen, -1);
    }

    public void clear() {
        for (int i = 0; i < count; i++) {
            int pIdx = poolIndex[i];
            if (pIdx >= 0 && pIdx < lookupByPoolIndex.length) {
                lookupByPoolIndex[pIdx] = -1;
            }
        }
        count = 0;
        hasVelocityOrientation = false;
    }

    public void add(
            int pIndex, int epoch, int visit, boolean isAdditive, String texture,
            double px, double py, double pz, float pSize,
            float red, float green, float blue, float alpha
    ) {
        add(pIndex, epoch, visit, isAdditive, texture, px, py, pz, pSize, red, green, blue, alpha,
                null, 0f, 0f, 0f, 0.8f, 0.4f, false);
    }

    public void add(
            int pIndex, int epoch, int visit, boolean isAdditive, String texture,
            double px, double py, double pz, float pSize,
            float red, float green, float blue, float alpha,
            String meshResource, float rx, float ry, float rz,
            float shading, float rimStrength, boolean flipV
    ) {
        add(pIndex, epoch, visit, isAdditive, texture, px, py, pz, pSize, red, green, blue, alpha,
                meshResource, rx, ry, rz, shading, rimStrength, flipV, 0f, 0f, 1f, 1f);
    }

    public void add(
            int pIndex, int epoch, int visit, boolean isAdditive, String texture,
            double px, double py, double pz, float pSize,
            float red, float green, float blue, float alpha,
            String meshResource, float rx, float ry, float rz,
            float shading, float rimStrength, boolean flipV,
            float uv0, float vv0, float uv1, float vv1
    ) {
        add(pIndex, epoch, visit, isAdditive, texture, px, py, pz, pSize,
                red, green, blue, alpha, meshResource, rx, ry, rz, shading, rimStrength, flipV,
                uv0, vv0, uv1, vv1, ORIENT_EULER, null, 0);
    }

    public void add(
            int pIndex, int epoch, int visit, boolean isAdditive, String texture,
            double px, double py, double pz, float pSize,
            float red, float green, float blue, float alpha,
            String meshResource, float rx, float ry, float rz,
            float shading, float rimStrength, boolean flipV,
            float uv0, float vv0, float uv1, float vv1,
            byte orientation, double[] sourceBasis, int sourceBasisOffset
    ) {
        int i = count;
        appendDeferredStyle(pIndex, epoch, visit, px, py, pz, pSize, red, green, blue, alpha,
                rx, ry, rz, orientation, sourceBasis, sourceBasisOffset);
        if (i < uniformStyleLength) uniformStyleLength = i;
        additive[i] = isAdditive;
        textures[i] = texture;
        meshResources[i] = meshResource;
        orientMode[i] = orientation;
        meshShading[i] = shading;
        meshRim[i] = rimStrength;
        meshFlipV[i] = flipV;
        u0[i] = uv0;
        v0[i] = vv0;
        u1[i] = uv1;
        v1[i] = vv1;
    }

    /** Appends a row in the leading uniform run. Call finishDeferredStyle before publishing. */
    public void appendDeferredStyle(
            int pIndex, int epoch, int visit, double px, double py, double pz, float pSize,
            float red, float green, float blue, float alpha, float rx, float ry, float rz,
            byte orientation, double[] sourceBasis, int sourceBasisOffset
    ) {
        int i = count;
        ensureCapacity(i + 1);
        ensurePoolLookup(pIndex);
        count = i + 1;
        poolIndex[i] = pIndex;
        spawnEpoch[i] = epoch;
        phaseVisit[i] = visit;
        x[i] = px;
        y[i] = py;
        z[i] = pz;
        size[i] = pSize;
        r[i] = red;
        g[i] = green;
        b[i] = blue;
        a[i] = alpha;
        rotX[i] = rx;
        rotY[i] = ry;
        rotZ[i] = rz;
        if (orientation == ORIENT_VELOCITY && sourceBasis != null) {
            hasVelocityOrientation = true;
            int destination = i * 9;
            for (int k = 0; k < 9; k++) basis[destination + k] = (float) sourceBasis[sourceBasisOffset + k];
        }
        lookupByPoolIndex[pIndex] = i;
    }

    /** Materializes the leading run in ordinary columns, without changing any consumer. */
    public void finishDeferredStyle(
            int end, boolean isAdditive, String texture, String meshResource, byte orientation,
            float shading, float rimStrength, boolean flipV, float uv0, float vv0, float uv1, float vv1
    ) {
        if (end <= 0 || end > count) throw new IllegalArgumentException("Invalid leading style length");
        int from = 0;
        if (uniformStyleLength != 0 && additive[0] == isAdditive && textures[0] == texture
                && meshResources[0] == meshResource && orientMode[0] == orientation
                && sameBits(meshShading[0], shading) && sameBits(meshRim[0], rimStrength) && meshFlipV[0] == flipV
                && sameBits(u0[0], uv0) && sameBits(v0[0], vv0)
                && sameBits(u1[0], uv1) && sameBits(v1[0], vv1)) {
            from = Math.min(end, uniformStyleLength);
        }
        if (from < end) {
            Arrays.fill(additive, from, end, isAdditive);
            Arrays.fill(textures, from, end, texture);
            Arrays.fill(meshResources, from, end, meshResource);
            Arrays.fill(orientMode, from, end, orientation);
            Arrays.fill(meshShading, from, end, shading);
            Arrays.fill(meshRim, from, end, rimStrength);
            Arrays.fill(meshFlipV, from, end, flipV);
            Arrays.fill(u0, from, end, uv0);
            Arrays.fill(v0, from, end, vv0);
            Arrays.fill(u1, from, end, uv1);
            Arrays.fill(v1, from, end, vv1);
        }
        uniformStyleLength = end;
    }

    private static boolean sameBits(float a, float b) {
        return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
    }

    public void copyFrom(ParticleBuffer src) {
        clear();
        uniformStyleLength = 0;
        ensureCapacity(src.count);
        if (src.lookupByPoolIndex.length > lookupByPoolIndex.length) {
            int oldLen = lookupByPoolIndex.length;
            lookupByPoolIndex = Arrays.copyOf(lookupByPoolIndex, src.lookupByPoolIndex.length);
            Arrays.fill(lookupByPoolIndex, oldLen, lookupByPoolIndex.length, -1);
        }
        this.count = src.count;
        if (count == 0) return;
        System.arraycopy(src.poolIndex, 0, poolIndex, 0, count);
        System.arraycopy(src.spawnEpoch, 0, spawnEpoch, 0, count);
        System.arraycopy(src.phaseVisit, 0, phaseVisit, 0, count);
        System.arraycopy(src.additive, 0, additive, 0, count);
        System.arraycopy(src.textures, 0, textures, 0, count);
        System.arraycopy(src.meshResources, 0, meshResources, 0, count);
        System.arraycopy(src.x, 0, x, 0, count);
        System.arraycopy(src.y, 0, y, 0, count);
        System.arraycopy(src.z, 0, z, 0, count);
        System.arraycopy(src.size, 0, size, 0, count);
        System.arraycopy(src.r, 0, r, 0, count);
        System.arraycopy(src.g, 0, g, 0, count);
        System.arraycopy(src.b, 0, b, 0, count);
        System.arraycopy(src.a, 0, a, 0, count);
        System.arraycopy(src.rotX, 0, rotX, 0, count);
        System.arraycopy(src.rotY, 0, rotY, 0, count);
        System.arraycopy(src.rotZ, 0, rotZ, 0, count);
        System.arraycopy(src.orientMode, 0, orientMode, 0, count);
        hasVelocityOrientation = src.hasVelocityOrientation;
        if (hasVelocityOrientation) System.arraycopy(src.basis, 0, basis, 0, count * 9);
        System.arraycopy(src.meshShading, 0, meshShading, 0, count);
        System.arraycopy(src.meshRim, 0, meshRim, 0, count);
        System.arraycopy(src.meshFlipV, 0, meshFlipV, 0, count);
        System.arraycopy(src.u0, 0, u0, 0, count);
        System.arraycopy(src.v0, 0, v0, 0, count);
        System.arraycopy(src.u1, 0, u1, 0, count);
        System.arraycopy(src.v1, 0, v1, 0, count);
        for (int i = 0; i < count; i++) {
            lookupByPoolIndex[poolIndex[i]] = i;
        }
    }

    public int findMatching(int pIdx, int epoch, int visit) {
        if (pIdx < 0 || pIdx >= lookupByPoolIndex.length) return -1;
        int compact = lookupByPoolIndex[pIdx];
        if (compact < 0 || compact >= count) return -1;
        if (spawnEpoch[compact] == epoch && phaseVisit[compact] == visit) {
            return compact;
        }
        return -1;
    }

    public int count() { return count; }
    public int poolIndex(int i) { return poolIndex[i]; }
    public int spawnEpoch(int i) { return spawnEpoch[i]; }
    public int phaseVisit(int i) { return phaseVisit[i]; }
    public boolean additive(int i) { return additive[i]; }
    public String texture(int i) { return textures[i]; }
    public double x(int i) { return x[i]; }
    public double y(int i) { return y[i]; }
    public double z(int i) { return z[i]; }
    public float size(int i) { return size[i]; }
    public float r(int i) { return r[i]; }
    public float g(int i) { return g[i]; }
    public float b(int i) { return b[i]; }
    public float a(int i) { return a[i]; }
    public String meshResource(int i) { return meshResources[i]; }
    public float rotX(int i) { return rotX[i]; }
    public float rotY(int i) { return rotY[i]; }
    public float rotZ(int i) { return rotZ[i]; }
    public byte orientMode(int i) { return orientMode[i]; }
    public float[] rawBasis() { return basis; }
    public float basisAt(int i, int element) { return basis[i * 9 + element]; }
    public float meshShading(int i) { return meshShading[i]; }
    public float meshRim(int i) { return meshRim[i]; }
    public boolean meshFlipV(int i) { return meshFlipV[i]; }
    public float u0(int i) { return u0[i]; }
    public float v0(int i) { return v0[i]; }
    public float u1(int i) { return u1[i]; }
    public float v1(int i) { return v1[i]; }
}
