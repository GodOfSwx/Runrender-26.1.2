package dev.runrender;

import com.sun.management.ThreadMXBean;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.VolumeSlicer;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.TerrainSample;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CoreNextZeroAllocationTest {
    private static final String COMBINED_VDF = """
            {
              "vdf_version": 2,
              "id": "corenext:zero_alloc_combined",
              "phases": {
                "active": {
                  "duration": 40.0,
                  "elements": [
                    {
                      "id": "helix_ribbon",
                      "duration": 20.0,
                      "path": { "kind": "HELIX", "axis": "Y", "startRadius": 0.7, "endRadius": 0.4, "height": 2.0, "turns": 6.0 },
                      "material": { "color": [{"sin": {"time": "EFFECT"}}, 0.8, 1.0, 0.9], "blend": "ADDITIVE" },
                      "ribbon": {
                        "maxPoints": 48,
                        "spacing": 0.02,
                        "lifetime": 0.6,
                        "widthOverLife": [[0, 0.2], [1, 0.02]],
                        "colorOverLife": [[0, [1, 1, 1, 1]], [1, [0.2, 0.6, 1, 0]]]
                      },
                      "emit": {
                        "burst": 6,
                        "rate": 40,
                        "motion": {
                          "shape": "RING",
                          "spread": [0.8, 0.1, 0.8],
                          "vel": [0, 0.4, 0],
                          "drag": 0.8,
                          "seed": 99,
                          "vortex": { "swirlSpeed": 6.0, "pullIn": 4.0, "lift": 2.5, "baseRadius": 0.3, "topRadius": 1.2, "height": 3.0 }
                        },
                        "particle": {
                          "capacity": 64,
                          "lifetime": 0.6,
                          "sizeOverLife": [[0, 0.14], [1, 0.02]],
                          "alphaOverLife": [[0, 1], [1, 0]],
                          "colorOverLife": [[0, [0.4, 0.9, 1, 1]], [1, [0.1, 0.4, 1, 0]]],
                          "trail": { "lifetime": 0.35, "spacing": 0.02, "maxPoints": 12 }
                        }
                      }
                    },
                    {
                      "id": "smoke",
                      "duration": 20.0,
                      "volume": {
                        "shape": "PLUME",
                        "radius": 0.9,
                        "height": 1.8,
                        "slices": 8,
                        "grid": 7,
                        "density": 0.9
                      }
                    },
                    {
                      "id": "lightning",
                      "duration": 20.0,
                      "material": { "color": [0.35, 0.85, 1.0, 1.0], "blend": "ADDITIVE" },
                      "arc": {
                        "distribution": "SPHERE",
                        "arcCount": 12,
                        "segments": 8,
                        "minRadius": 0.15,
                        "maxRadius": 1.0,
                        "forkChance": 0.5,
                        "pulseFrequency": 15.0,
                        "seed": 313
                      }
                    },
                    {
                      "id": "radial_discharge",
                      "duration": 20.0,
                      "material": { "color": [0.3, 0.89, 1.0, 0.96], "blend": "ADDITIVE" },
                      "arc": {
                        "distribution": "RADIAL",
                        "arcCount": 4,
                        "segments": 8,
                        "minRadius": 0.08,
                        "maxRadius": 0.5,
                        "pulseFrequency": 8.0,
                        "surfaceFollow": true,
                        "surfaceSpan": 0.6,
                        "surfaceColor": [0.77, 0.55, 1.0]
                      }
                    },
                    {
                      "id": "launch_distortion",
                      "duration": 20.0,
                      "path": { "kind": "POINT", "space": "LOCAL" },
                      "material": { "color": [0.8, 0.95, 1.0, 1.0], "blend": "ALPHA" },
                      "distortion": {
                        "minRadius": 0.3,
                        "maxRadius": 3.2,
                        "strength": 0.75,
                        "facets": 36,
                        "facing": "ELEMENT"
                      }
                    },
                    {
                      "id": "greatsword_mesh",
                      "duration": 20.0,
                      "material": { "color": [0.9, 0.95, 1.0, 1.0], "blend": "ALPHA" },
                      "mesh": {
                        "resource": "runrender:models/vfx/greatsword.obj",
                        "shading": 0.85,
                        "rimStrength": 0.65,
                        "uvScroll": [1.5, 0.25]
                      }
                    },
                    {
                      "id": "debris_bounce",
                      "duration": 20.0,
                      "material": { "color": [0.9, 0.9, 0.95, 1.0], "blend": "ALPHA" },
                      "emit": {
                        "burst": 4,
                        "rate": 8,
                        "motion": {
                          "shape": "RING",
                          "spread": [0.5, 0.1, 0.5],
                          "vel": [0, 3.0, 0],
                          "radialSpeed": 2.5,
                          "accel": [0, -14.0, 0],
                          "spinSpeed": 5.0,
                          "turbulence": 1.2,
                          "terrainTint": 0.7,
                          "sizeJitter": 0.5,
                          "seed": 77,
                          "bounce": { "followTerrain": true, "groundY": 0.02, "stepUp": 2.0, "maxDrop": 10.0, "restitution": 0.4, "friction": 0.7 }
                        },
                        "particle": {
                          "capacity": 24,
                          "lifetime": 1.2,
                          "tiles": 2,
                          "sizeOverLife": [[0, 0.2], [1, 0.1]],
                          "alphaOverLife": [[0, 1.0], [1, 0.0]],
                          "mesh": { "resource": "runrender:models/vfx/debris_chunk.obj", "terrainTexture": true }
                        }
                      }
                    },
                    {
                      "id": "surface_ribbon",
                      "duration": 20.0,
                      "path": { "kind": "LINEAR", "from": [-2, 1, 0], "to": [6, 1, 0] },
                      "ground": { "offsetY": 0.03, "stepUp": 3.0, "maxDrop": 10.0, "alignNormal": true, "tintFromBlock": 0.5 },
                      "ribbon": { "facing": "SURFACE", "maxPoints": 48, "spacing": 0.05, "tileLength": 1.5, "lifetime": 0.8 }
                    },
                    {
                      "id": "tube_ribbon",
                      "duration": 20.0,
                      "path": { "kind": "HELIX", "space": "LOCAL", "center": [0, 0, 0], "axis": "Y", "startRadius": 1.0, "endRadius": 0.4, "height": 2.0, "turns": 2.0 },
                      "ribbon": { "facing": "TUBE", "tubeSides": 10, "maxPoints": 48, "spacing": 0.05, "tileLength": 1.5, "lifetime": 0.8 }
                    },
                    {
                      "id": "procedural_sphere_mesh",
                      "duration": 20.0,
                      "material": { "color": [0.4, 0.9, 1.0, 0.9], "blend": "ALPHA" },
                      "mesh": { "shape": "SPHERE", "shading": 0.85, "rimStrength": 0.5 }
                    },
                    {
                      "id": "velocity_cone_shards",
                      "duration": 40.0,
                      "material": { "color": [0.9, 0.95, 1.0, 1.0], "blend": "ALPHA" },
                      "emit": {
                        "burst": 8,
                        "rate": 12,
                        "motion": {
                          "shape": "SPHERE",
                          "spread": [0.25, 0.15, 0.25],
                          "vel": [1.6, 4.0, 0.8],
                          "accel": [0.0, -8.0, 0.0],
                          "spinSpeed": 1.25,
                          "seed": 1007
                        },
                        "particle": {
                          "capacity": 48,
                          "lifetime": 8.0,
                          "sizeOverLife": [[0.0, 0.12], [1.0, 0.08]],
                          "alphaOverLife": [[0.0, 1.0], [1.0, 0.0]],
                          "mesh": { "shape": "CONE", "facets": 8, "orientation": "VELOCITY" }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """;

    @Test
    void steadyStateTickInterpolationAndVolumeSlicingAllocateZeroBytes() {
        var mxBean = ManagementFactory.getThreadMXBean();
        Assumptions.assumeTrue(mxBean instanceof ThreadMXBean, "ThreadMXBean unavailable");
        ThreadMXBean tmb = (ThreadMXBean) mxBean;
        Assumptions.assumeTrue(tmb.isThreadAllocatedMemorySupported());
        if (!tmb.isThreadAllocatedMemoryEnabled()) {
            tmb.setThreadAllocatedMemoryEnabled(true);
        }

        SkillDefinition def = VdfJsonReader.load(COMBINED_VDF);
        SpaceTransform origin = new SpaceTransform() {
            private final MutableOrigin inner = new MutableOrigin();
            { inner.set(1.0, 2.0, 3.0, 0.5); }

            @Override public void resolvePoint(dev.runrender.model.CoordSpace s, double[] p, int o) { inner.resolvePoint(s, p, o); }
            @Override public void resolveVector(dev.runrender.model.CoordSpace s, double[] v, int o) { inner.resolveVector(s, v, o); }
            @Override public void resolveBasis(dev.runrender.model.CoordSpace s, double[] b, int o) { inner.resolveBasis(s, b, o); }
            @Override public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = 1.5;
                out.normalX = 0.0;
                out.normalY = 0.894427191;
                out.normalZ = -0.447213595;
                out.r = 0.35f; out.g = 0.7f; out.b = 0.25f;
                out.blockTexture = "minecraft:textures/atlas/blocks.png";
                out.spriteU0 = 0.1f; out.spriteV0 = 0.2f; out.spriteU1 = 0.1625f; out.spriteV1 = 0.2625f;
                out.chunkR = 1.0f; out.chunkG = 1.0f; out.chunkB = 1.0f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, origin);
        RenderSnapshot interpOut = RenderSnapshot.createDefault();
        VolumeSlicer slicer = new VolumeSlicer();
        VolumeSlicer.QuadOutput quadOut = new VolumeSlicer.QuadOutput(2048);

        // Warmup JIT and steady-state pools thoroughly across multiple full [0..16s] cycles
        session.setLoopIsolatedPhase(false);
        for (int round = 0; round < 5; round++) {
            session.start();
            for (int i = 0; i < 320; i++) {
                session.tick(0.05);
                session.sample(0.5, interpOut);
                slicer.sliceInto(interpOut.volumes(), 4.0, 3.0, 6.0, quadOut);
            }
        }
        session.start();
        for (int i = 0; i < 200; i++) {
            session.tick(0.05);
            session.sample(0.5, interpOut);
            slicer.sliceInto(interpOut.volumes(), 4.0, 3.0, 6.0, quadOut);
        }
        assertTrue(interpOut.particles().count() > 0);
        assertTrue(interpOut.ribbons().stripCount() > 0);
        assertTrue(interpOut.arcs().stripCount() > 0);
        assertTrue(quadOut.quadCount() > 20);
        assertTrue(hasVelocityOrientedParticle(interpOut),
                "Warmup must leave a velocity-oriented emit.particle.mesh in the snapshot");

        long tid = Thread.currentThread().threadId();
        long tickBytes = 0L;
        long sampleBytes = 0L;
        long sliceBytes = 0L;
        int firstNonZeroTick = -1;
        long firstNonZeroBytes = 0L;
        boolean velocityParticleSeenAt20Hz = false;
        for (int i = 0; i < 120; i++) {
            long t0 = tmb.getThreadAllocatedBytes(tid);
            session.tick(0.05);
            long t1 = tmb.getThreadAllocatedBytes(tid);
            session.sample(0.35, interpOut);
            velocityParticleSeenAt20Hz |= hasVelocityOrientedParticle(interpOut);
            long t2 = tmb.getThreadAllocatedBytes(tid);
            slicer.sliceInto(interpOut.volumes(), 4.0, 3.0, 6.0, quadOut);
            long t3 = tmb.getThreadAllocatedBytes(tid);
            long dtick = t1 - t0;
            if (dtick > 0 && firstNonZeroTick < 0) {
                firstNonZeroTick = i;
                firstNonZeroBytes = dtick;
            }
            tickBytes += dtick;
            sampleBytes += (t2 - t1);
            sliceBytes += (t3 - t2);
        }
        final long fTick = tickBytes, fSample = sampleBytes, fSlice = sliceBytes;
        final int fIter = firstNonZeroTick;
        final long fFirstBytes = firstNonZeroBytes;
        assertEquals(0L, fTick + fSample + fSlice,
                () -> "Steady-state allocated bytes: tick=" + fTick
                        + " (firstAt=" + fIter + ":" + fFirstBytes + "B)"
                        + ", sample=" + fSample + ", slice=" + fSlice);
        assertTrue(velocityParticleSeenAt20Hz, "20Hz measured window must contain a velocity-oriented particle");

        for (int frequency : new int[]{60, 120}) {
            measureSubsteps(session, interpOut, tmb, tid, frequency);
        }
    }

    private static void measureSubsteps(SkillSession session, RenderSnapshot interpOut,
                                        ThreadMXBean tmb, long tid, int frequency) {
        session.start();
        RenderSnapshot subPrev = RenderSnapshot.createDefault();
        RenderSnapshot subCurr = RenderSnapshot.createDefault();
        double subDt = 1.0 / frequency;
        int warmupSteps = Math.max(frequency * 4, 2000);
        for (int i = 0; i < warmupSteps; i++) {
            session.tick(subDt);
            subPrev.copyFrom(subCurr);
            subCurr.copyFrom(session.currentSnapshot());
            session.sampleBetween(subPrev, subCurr, 0.5, interpOut);
        }
        assertTrue(hasVelocityOrientedParticle(interpOut),
                frequency + "Hz warmup must leave a velocity-oriented particle in the output snapshot");
        boolean velocityParticleSeen = false;
        long s0 = tmb.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < frequency * 3; i++) {
            session.tick(subDt);
            subPrev.copyFrom(subCurr);
            subCurr.copyFrom(session.currentSnapshot());
            session.sampleBetween(subPrev, subCurr, 0.5, interpOut);
            velocityParticleSeen |= hasVelocityOrientedParticle(interpOut);
        }
        long subBytes = tmb.getCurrentThreadAllocatedBytes() - s0;
        final long fSubBytes = subBytes;
        assertEquals(0L, fSubBytes, () -> frequency + "Hz substep allocated bytes=" + fSubBytes);
        assertTrue(velocityParticleSeen, frequency + "Hz measured window must contain a velocity-oriented particle");
    }

    private static boolean hasVelocityOrientedParticle(RenderSnapshot snapshot) {
        for (int i = 0; i < snapshot.particles().count(); i++) {
            if (snapshot.particles().orientMode(i) == ParticleBuffer.ORIENT_VELOCITY) return true;
        }
        return false;
    }
}
