package dev.runrender.runtime.client;

import dev.runrender.presentation.ParticleBuffer;
import net.minecraft.resources.Identifier;

import java.util.Arrays;

/** Render-thread scratch. Interpolated particle buffers live until this extraction finishes. */
final class ParticleMeshPlan {
    private static final int CAP = VfxFrameBudget.MAX_PARTICLES;
    private final int[] demand;
    private final ParticleMeshAllocator allocator;
    private final int[] particle = new int[CAP];
    private final ObjMesh[] mesh = new ObjMesh[CAP];
    private final Identifier[] texture = new Identifier[CAP];
    private final long[] rank = new long[CAP];
    private final int[] quads = new int[CAP];
    private final PlaybackFrustum frustum;
    private int group, size;
    boolean deferVelocityBasis;

    ParticleMeshPlan(int groups, PlaybackFrustum frustum) {
        this.frustum = frustum;
        demand = new int[groups];
        allocator = new ParticleMeshAllocator(groups, CAP);
    }

    // Cheap pressure estimate, not an allocation: cameras, substeps and non-mesh particles
    // can change the actual demand. A misprediction only changes when we evaluate SLERP.
    void beginFrame(VfxPlayback[] playbacks, int count, VfxFrameBudget frame) {
        deferVelocityBasis = false;
        if (!frame.deferredParticleBasis) return;
        int remaining = frame.remainingGpuDraws();
        for (int i = 0; i < count; i++) {
            remaining -= playbacks[i].estimateParticleCount();
            if (remaining < 0) {
                deferVelocityBasis = true;
                break;
            }
        }
    }

    void beginGroup(int index) {
        group = index;
        demand[index] = 0;
    }

    // The caller has already charged one tryParticle() for this entry.
    void offer(ParticleBuffer p, int i, ObjMesh obj, Identifier tex, int argb) {
        double scale = Math.abs(p.size(i));
        if ((argb >>> 24) == 0 || scale < 1e-6 ||
                !frustum.intersects(p.x(i), p.y(i), p.z(i), scale * obj.boundingRadius())) return;
        particle[size] = i;
        mesh[size] = obj;
        quads[size] = obj.quadCount();
        texture[size] = tex;
        rank[size] = priority(p.poolIndex(i), p.spawnEpoch(i), p.phaseVisit(i));
        size++;
        demand[group]++;
    }

    void finish(VfxPlayback[] playbacks, int count, VfxFrameBudget frame) {
        if (size == 0) return;
        boolean[] selected = allocator.select(demand, count, quads, rank,
                frame.remainingGpuDraws(), frame.remainingGpuMeshQuads());
        int start = 0;
        for (int g = 0; g < count; g++) {
            int end = start + demand[g];
            for (int j = start; j < end; j++) {
                if (selected[j]) {
                    playbacks[g].emitParticleMesh(particle[j], mesh[j], texture[j]);
                } else {
                    playbacks[g].geometry().skipParticleMesh(quads[j]);
                }
            }
            start = end;
        }
    }

    void clear() {
        Arrays.fill(mesh, 0, size, null);
        Arrays.fill(texture, 0, size, null);
        size = 0;
    }

    // A live pool slot is unique within its playback. Break hash ties by that
    // slot, independent of the compacted array order, frame number and camera.
    static long priority(int slot, int epoch, int visit) {
        int x = slot ^ (epoch * 0x9e3779b9) ^ (visit * 0x85ebca6b);
        x ^= x >>> 16;
        x *= 0x7feb352d;
        x ^= x >>> 15;
        x *= 0x846ca68b;
        x ^= x >>> 16;
        return ((long) x << 32) | (slot & 0xffffffffL);
    }
}
