package dev.runrender.runtime.client;

import dev.runrender.model.VdfLimits;

/** One reusable allowance per level extraction. Only admitted draws consume vertices. */
final class VfxFrameBudget {
    static final int MAX_VERTICES = 288_000;
    static final int FULL_DETAIL_RADIALS = 1024;
    static final int MAX_PARTICLES = 16_384;
    // Leave room to skip one full playback's worth of rejected particles, but bound the scan.
    static final int MAX_PARTICLE_SCANS = MAX_PARTICLES + VdfLimits.MAX_POOL_CAPACITY;
    static final int MAX_GPU_DRAWS = 512;
    static final int MAX_RAYMARCH_VOLUMES = 32;
    static final int MAX_SOFT_QUADS = 8192;
    static final int MAX_DISTORTION_QUADS = 8192;
    static final int RAYMARCH_QUADS = 12;

    ParticleMeshPlan particleMeshes;
    boolean deferredParticleBasis = Boolean.parseBoolean(System.getProperty("runrender.deferredParticleBasis", "true"));

    int remainingGpuDraws() { return MAX_GPU_DRAWS - gpuDraws; }
    int remainingGpuMeshQuads() { return (MAX_VERTICES - vertices) / 4; }

    private int vertices, particles, particleScans, gpuDraws, raymarchVolumes, softQuads, distortionQuads;
    private boolean limited;
    private int radialStride = 1;
    private int simplifiedRadials;

    void reset() {
        vertices = particles = particleScans = gpuDraws = raymarchVolumes = softQuads = distortionQuads = 0;
        limited = false;
        radialStride = 1;
        simplifiedRadials = 0;
    }

    int usedVertices() { return vertices; }
    boolean limited() { return limited; }
    void noteLimited() { limited = true; }
    int simplifiedRadials() { return simplifiedRadials; }

    void planRadials(int count) {
        radialStride = count > 2 * FULL_DETAIL_RADIALS ? 4 : count > FULL_DETAIL_RADIALS ? 2 : 1;
    }

    // Reuse the 32-point circle. Large silhouettes stay at full detail regardless of scene load.
    int radialStride(double diameter, double distanceSq, boolean hollow) {
        if (radialStride == 1 || diameter * diameter * 64 > distanceSq) return 1;
        return radialStride == 4 && !hollow && diameter * diameter * 256 <= distanceSq ? 4 : 2;
    }

    void recordSimplifiedRadial() { simplifiedRadials++; }

    int remainingQuads(boolean softVolume) {
        int remaining = (MAX_VERTICES - vertices) / 4;
        return softVolume ? Math.min(remaining, MAX_SOFT_QUADS - softQuads) : remaining;
    }

    boolean fits(int count) {
        if (count <= MAX_VERTICES - vertices) return true;
        limited = true;
        return false;
    }

    boolean tryVertices(int count) {
        if (!fits(count)) return false;
        vertices += count;
        return true;
    }

    boolean tryParticleScan() {
        if (particles >= MAX_PARTICLES || particleScans >= MAX_PARTICLE_SCANS) return reject();
        if (!fits(4)) return false;
        particleScans++;
        return true;
    }

    /** Once per successful scan, only after emitting geometry or queuing a visible mesh candidate. */
    void admitParticle() { particles++; }

    boolean tryGpuMesh(int quads) {
        if (gpuDraws >= MAX_GPU_DRAWS || quads > (MAX_VERTICES - vertices) / 4) return reject();
        vertices += quads * 4;
        gpuDraws++;
        return true;
    }

    boolean tryRaymarchVolume() {
        if (raymarchVolumes >= MAX_RAYMARCH_VOLUMES) return reject();
        if (!tryVertices(RAYMARCH_QUADS * 4)) return false;
        raymarchVolumes++;
        return true;
    }

    boolean trySoftQuad() {
        if (softQuads >= MAX_SOFT_QUADS) return reject();
        if (!tryVertices(4)) return false;
        softQuads++;
        return true;
    }

    boolean tryDistortion(int quads) {
        if (quads > MAX_DISTORTION_QUADS - distortionQuads) return reject();
        if (!tryVertices(quads * 4)) return false;
        distortionQuads += quads;
        return true;
    }

    private boolean reject() {
        limited = true;
        return false;
    }
}
