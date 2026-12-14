package dev.runrender.presentation;

import dev.runrender.model.Orientation;
import dev.runrender.model.PathSpec;
import dev.runrender.model.VisualSpec;

import java.util.Arrays;

/** Reusable Structure-of-Arrays (SoA) snapshot of evaluated phase elements for one tick. */
public final class FrameBuffer {
    public static final byte KIND_NONE = 0;
    public static final byte KIND_BILLBOARD = 1;
    public static final byte KIND_RIBBON = 2;
    public static final byte KIND_VOLUME_SMOKE = 3;
    public static final byte KIND_PLANE = 4;
    public static final byte KIND_RADIAL_CAMERA = 5;
    public static final byte KIND_RADIAL_ELEMENT = 6;
    public static final byte KIND_ARC = 7;
    public static final byte KIND_MESH = 9;
    public static final byte KIND_DISTORTION = 11;

    private int capacity;
    private int count;
    private int phaseVisit;
    private String phaseId = "";
    private double effectTime;
    private double phaseTime;

    private int[] elementSlots;
    private String[] ids;
    private boolean[] active;
    private byte[] visualKind;
    // Beams store axial flag here; meshes store OBJ flipV flag here.
    private boolean[] axialBeam;
    private boolean[] additive;
    private String[] textures;
    private String[] meshResources;

    private double[] x, y, z;
    private double[] scaleX, scaleY, scaleZ;
    private double[] basis;
    private double[] spinAngle;
    private float[] r, g, b, a;
    // Radial elements store outer/inner diameters; meshes store shading and rimStrength here.
    private float[] geomWidth, geomHeight;
    private float[] meshScrollU, meshScrollV;
    private VisualSpec.Mesh[] meshDissolveSpecs;
    private float[] meshDissolve;
    private double[] age, duration;
    private MeshPathFrames meshPaths;

    public FrameBuffer(int initialCapacity) {
        allocate(Math.max(4, initialCapacity));
    }

    private void allocate(int cap) {
        this.capacity = cap;
        this.elementSlots = new int[cap];
        this.ids = new String[cap];
        this.active = new boolean[cap];
        this.visualKind = new byte[cap];
        this.axialBeam = new boolean[cap];
        this.additive = new boolean[cap];
        this.textures = new String[cap];
        this.meshResources = new String[cap];
        this.x = new double[cap];
        this.y = new double[cap];
        this.z = new double[cap];
        this.scaleX = new double[cap];
        this.scaleY = new double[cap];
        this.scaleZ = new double[cap];
        this.basis = new double[cap * 9];
        this.spinAngle = new double[cap];
        this.r = new float[cap];
        this.g = new float[cap];
        this.b = new float[cap];
        this.a = new float[cap];
        this.geomWidth = new float[cap];
        this.geomHeight = new float[cap];
        this.meshScrollU = new float[cap];
        this.meshScrollV = new float[cap];
        this.meshDissolveSpecs = new VisualSpec.Mesh[cap];
        this.meshDissolve = new float[cap];
        this.age = new double[cap];
        this.duration = new double[cap];
    }

    public void ensureCapacity(int needed) {
        if (needed <= capacity) return;
        int newCap = Math.max(needed, capacity * 2);
        elementSlots = Arrays.copyOf(elementSlots, newCap);
        ids = Arrays.copyOf(ids, newCap);
        active = Arrays.copyOf(active, newCap);
        visualKind = Arrays.copyOf(visualKind, newCap);
        axialBeam = Arrays.copyOf(axialBeam, newCap);
        additive = Arrays.copyOf(additive, newCap);
        textures = Arrays.copyOf(textures, newCap);
        meshResources = Arrays.copyOf(meshResources, newCap);
        x = Arrays.copyOf(x, newCap);
        y = Arrays.copyOf(y, newCap);
        z = Arrays.copyOf(z, newCap);
        scaleX = Arrays.copyOf(scaleX, newCap);
        scaleY = Arrays.copyOf(scaleY, newCap);
        scaleZ = Arrays.copyOf(scaleZ, newCap);
        basis = Arrays.copyOf(basis, newCap * 9);
        spinAngle = Arrays.copyOf(spinAngle, newCap);
        r = Arrays.copyOf(r, newCap);
        g = Arrays.copyOf(g, newCap);
        b = Arrays.copyOf(b, newCap);
        a = Arrays.copyOf(a, newCap);
        geomWidth = Arrays.copyOf(geomWidth, newCap);
        geomHeight = Arrays.copyOf(geomHeight, newCap);
        meshScrollU = Arrays.copyOf(meshScrollU, newCap);
        meshScrollV = Arrays.copyOf(meshScrollV, newCap);
        meshDissolveSpecs = Arrays.copyOf(meshDissolveSpecs, newCap);
        meshDissolve = Arrays.copyOf(meshDissolve, newCap);
        age = Arrays.copyOf(age, newCap);
        duration = Arrays.copyOf(duration, newCap);
        if (meshPaths != null) meshPaths.ensureCapacity(newCap);
        capacity = newCap;
    }

    public void reset(int phaseVisit, String phaseId, double effectTime, double phaseTime) {
        this.count = 0;
        this.phaseVisit = phaseVisit;
        this.phaseId = phaseId != null ? phaseId : "";
        this.effectTime = effectTime;
        this.phaseTime = phaseTime;
        Arrays.fill(active, false);
        if (meshPaths != null) meshPaths.clearAll();
    }

    public void writeElement(
            int index, int elementSlot, String id, boolean isActive, byte kind, boolean isAxialBeam,
            boolean isAdditive, String texture, double px, double py, double pz,
            double sx, double sy, double sz, double[] mat3, double spin,
            float red, float green, float blue, float alpha,
            float gw, float gh, double elAge, double elDuration
    ) {
        writeElement(index, elementSlot, id, isActive, kind, isAxialBeam, isAdditive, texture, null,
                px, py, pz, sx, sy, sz, mat3, spin, red, green, blue, alpha, gw, gh, elAge, elDuration);
    }

    public void writeElement(
            int index, int elementSlot, String id, boolean isActive, byte kind, boolean isAxialBeam,
            boolean isAdditive, String texture, String meshResource, double px, double py, double pz,
            double sx, double sy, double sz, double[] mat3, double spin,
            float red, float green, float blue, float alpha,
            float gw, float gh, double elAge, double elDuration
    ) {
        writeElement(index, elementSlot, id, isActive, kind, isAxialBeam, isAdditive, texture, meshResource,
                0f, 0f, px, py, pz, sx, sy, sz, mat3, spin, red, green, blue, alpha, gw, gh, elAge, elDuration);
    }

    public void writeElement(
            int index, int elementSlot, String id, boolean isActive, byte kind, boolean isAxialBeam,
            boolean isAdditive, String texture, String meshResource,
            float scrollU, float scrollV, double px, double py, double pz,
            double sx, double sy, double sz, double[] mat3, double spin,
            float red, float green, float blue, float alpha,
            float gw, float gh, double elAge, double elDuration
    ) {
        ensureCapacity(index + 1);
        count = Math.max(count, index + 1);
        elementSlots[index] = elementSlot;
        ids[index] = id;
        active[index] = isActive;
        visualKind[index] = kind;
        axialBeam[index] = isAxialBeam;
        additive[index] = isAdditive;
        textures[index] = texture;
        meshResources[index] = meshResource;
        meshScrollU[index] = scrollU;
        meshScrollV[index] = scrollV;
        meshDissolveSpecs[index] = null;
        meshDissolve[index] = 0.0f;
        if (meshPaths != null) meshPaths.clear(index);
        x[index] = px;
        y[index] = py;
        z[index] = pz;
        scaleX[index] = sx;
        scaleY[index] = sy;
        scaleZ[index] = sz;
        if (mat3 != null) {
            System.arraycopy(mat3, 0, basis, index * 9, 9);
        } else {
            Orientation.setIdentity(basis, index * 9);
        }
        spinAngle[index] = spin;
        r[index] = red;
        g[index] = green;
        b[index] = blue;
        a[index] = alpha;
        geomWidth[index] = gw;
        geomHeight[index] = gh;
        age[index] = elAge;
        duration[index] = elDuration;
    }

    public void setMeshDissolve(int index, VisualSpec.Mesh spec, float progress) {
        meshDissolveSpecs[index] = spec;
        meshDissolve[index] = progress;
    }

    public void setMeshPath(int index, PathSpec path, double[] transform) {
        if (meshPaths == null) meshPaths = new MeshPathFrames(capacity);
        meshPaths.set(index, path, transform);
    }

    /** Whether this snapshot stores a path that can be sampled between mesh poses. */
    public boolean hasMeshPath(int index) {
        return meshPaths != null && meshPaths.path(index) != null;
    }

    MeshPathFrames meshPaths() { return meshPaths; }

    public void copyFrom(FrameBuffer src) {
        ensureCapacity(src.count);
        this.count = src.count;
        this.phaseVisit = src.phaseVisit;
        this.phaseId = src.phaseId;
        this.effectTime = src.effectTime;
        this.phaseTime = src.phaseTime;
        if (src.meshPaths != null && meshPaths == null) meshPaths = new MeshPathFrames(capacity);
        if (meshPaths != null) meshPaths.copyFrom(src.meshPaths, src.count);
        if (src.count == 0) {
            Arrays.fill(active, false);
            return;
        }
        int n = src.count;
        System.arraycopy(src.elementSlots, 0, elementSlots, 0, n);
        System.arraycopy(src.ids, 0, ids, 0, n);
        System.arraycopy(src.active, 0, active, 0, n);
        System.arraycopy(src.visualKind, 0, visualKind, 0, n);
        System.arraycopy(src.axialBeam, 0, axialBeam, 0, n);
        System.arraycopy(src.additive, 0, additive, 0, n);
        System.arraycopy(src.textures, 0, textures, 0, n);
        System.arraycopy(src.meshResources, 0, meshResources, 0, n);
        System.arraycopy(src.x, 0, x, 0, n);
        System.arraycopy(src.y, 0, y, 0, n);
        System.arraycopy(src.z, 0, z, 0, n);
        System.arraycopy(src.scaleX, 0, scaleX, 0, n);
        System.arraycopy(src.scaleY, 0, scaleY, 0, n);
        System.arraycopy(src.scaleZ, 0, scaleZ, 0, n);
        System.arraycopy(src.basis, 0, basis, 0, n * 9);
        System.arraycopy(src.spinAngle, 0, spinAngle, 0, n);
        System.arraycopy(src.r, 0, r, 0, n);
        System.arraycopy(src.g, 0, g, 0, n);
        System.arraycopy(src.b, 0, b, 0, n);
        System.arraycopy(src.a, 0, a, 0, n);
        System.arraycopy(src.geomWidth, 0, geomWidth, 0, n);
        System.arraycopy(src.geomHeight, 0, geomHeight, 0, n);
        System.arraycopy(src.meshScrollU, 0, meshScrollU, 0, n);
        System.arraycopy(src.meshScrollV, 0, meshScrollV, 0, n);
        System.arraycopy(src.meshDissolveSpecs, 0, meshDissolveSpecs, 0, n);
        System.arraycopy(src.meshDissolve, 0, meshDissolve, 0, n);
        System.arraycopy(src.age, 0, age, 0, n);
        System.arraycopy(src.duration, 0, duration, 0, n);
        if (n < capacity) {
            Arrays.fill(active, n, capacity, false);
        }
    }

    public int count() { return count; }
    public int phaseVisit() { return phaseVisit; }
    public String phaseId() { return phaseId; }
    public double effectTime() { return effectTime; }
    public double phaseTime() { return phaseTime; }

    public int elementSlot(int i) { return elementSlots[i]; }
    public String id(int i) { return ids[i]; }
    public boolean active(int i) { return i >= 0 && i < count && active[i]; }
    public byte visualKind(int i) { return visualKind[i]; }
    public boolean axialBeam(int i) { return axialBeam[i]; }
    public boolean additive(int i) { return additive[i]; }
    public String texture(int i) { return textures[i]; }
    public String meshResource(int i) { return meshResources[i]; }
    public float meshScrollU(int i) { return meshScrollU[i]; }
    public float meshScrollV(int i) { return meshScrollV[i]; }
    public VisualSpec.Mesh meshDissolveSpec(int i) { return meshDissolveSpecs[i]; }
    public float meshDissolve(int i) { return meshDissolve[i]; }
    public double x(int i) { return x[i]; }
    public double y(int i) { return y[i]; }
    public double z(int i) { return z[i]; }
    public double scaleX(int i) { return scaleX[i]; }
    public double scaleY(int i) { return scaleY[i]; }
    public double scaleZ(int i) { return scaleZ[i]; }
    public double basisAt(int i, int entry) { return basis[i * 9 + entry]; }
    public double[] rawBasis() { return basis; }
    public double spinAngle(int i) { return spinAngle[i]; }
    public float r(int i) { return r[i]; }
    public float g(int i) { return g[i]; }
    public float b(int i) { return b[i]; }
    public float a(int i) { return a[i]; }
    public float geomWidth(int i) { return geomWidth[i]; }
    public float geomHeight(int i) { return geomHeight[i]; }
    public double age(int i) { return age[i]; }
    public double duration(int i) { return duration[i]; }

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
            if (!active[i]) continue;
            byte kind = visualKind[i];
            if (kind == KIND_NONE || kind == KIND_RIBBON || kind == KIND_ARC) continue;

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
