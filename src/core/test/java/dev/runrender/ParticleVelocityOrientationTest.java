package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.EmitterSpec;
import dev.runrender.model.Orientation;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ParticleVelocityOrientationTest {
    private static final EmitterSpec.MeshForwardAxis[] AXES = {
            EmitterSpec.MeshForwardAxis.POS_X,
            EmitterSpec.MeshForwardAxis.POS_Y,
            EmitterSpec.MeshForwardAxis.POS_Z
    };

    @Test
    void initializesAndRollsEveryForwardAxisWithRightHandedBasis() {
        double dx = 1.0 / Math.sqrt(14.0), dy = 2.0 / Math.sqrt(14.0), dz = 3.0 / Math.sqrt(14.0);
        double roll = 1.37;
        for (EmitterSpec.MeshForwardAxis axis : AXES) {
            double[] initial = new double[9];
            double[] incremented = new double[9];
            Orientation.initVelocityBasis(dx, dy, dz, 0.0, axis, initial, 0);
            Orientation.initVelocityBasis(dx, dy, dz, 0.0, axis, incremented, 0);
            assertForward(initial, axis, dx, dy, dz, 1e-12);
            assertEquals(1.0, determinant(initial), 1e-12);

            Orientation.rotateAxisColumnRoll(initial, 0, axis, roll);
            Orientation.initVelocityBasis(dx, dy, dz, roll, axis, incremented, 0);
            for (int k = 0; k < 9; k++) assertEquals(incremented[k], initial[k], 1e-12, "axis=" + axis + ", k=" + k);
            assertEquals(1.0, determinant(initial), 1e-12);
        }
    }

    @Test
    void poleThresholdAndAntipodalTurnsKeepTheFullBasisContinuousAndFinite() {
        for (EmitterSpec.MeshForwardAxis axis : AXES) {
            double[] basis = new double[9];
            double lowY = 0.989999;
            double lowZ = Math.sqrt(1.0 - lowY * lowY);
            double highY = 0.990001;
            double highZ = Math.sqrt(1.0 - highY * highY);
            Orientation.initVelocityBasis(0.0, lowY, lowZ, 0.0, axis, basis, 0);
            double[] before = basis.clone();
            Orientation.alignBasisShortestArc(basis, 0, axis, 0.0, highY, highZ);
            assertForward(basis, axis, 0.0, highY, highZ, 1e-10);
            assertTrue(columnDot(before, basis, firstTransverse(axis)) > 0.999999,
                    "Pole crossing twisted the basis for " + axis);
            assertEquals(1.0, determinant(basis), 1e-10);

            double[] start = new double[9];
            Orientation.initVelocityBasis(0.0, 0.0, 1.0, 0.0, axis, start, 0);
            double[] exactFlip = start.clone();
            Orientation.alignBasisShortestArc(exactFlip, 0, axis, 0.0, 0.0, -1.0);
            assertForward(exactFlip, axis, 0.0, 0.0, -1.0, 1e-12);
            assertEquals(1.0, determinant(exactFlip), 1e-10);

            double[] nearFlip = start.clone();
            Orientation.alignBasisShortestArc(nearFlip, 0, axis, 1e-5, 0.0, -1.0);
            assertForward(nearFlip, axis, 1e-5, 0.0, -1.0, 1e-10);
            assertEquals(1.0, determinant(nearFlip), 1e-10);
            for (double v : nearFlip) assertTrue(Double.isFinite(v));
            assertSlerpRotations(start, nearFlip);
        }
    }

    @Test
    void localEmitterVelocityAndConeForwardAxisResolveIntoWorldAtSpawn() {
        var definition = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:velocity_local_spawn",
                  "phases": {"cast": {"duration": 1.0, "elements": [{
                    "id": "cone",
                    "emit": {
                      "burst": 1,
                      "motion": {"vel": [0.0, 0.0, 5.0], "seed": 22},
                      "particle": {
                        "space": "LOCAL", "lifetime": 0.8,
                        "sizeOverLife": [[0, 0.3], [1, 0.3]],
                        "alphaOverLife": [[0, 1], [1, 1]],
                        "mesh": {"shape": "CONE", "facets": 8, "orientation": "VELOCITY"}
                      }
                    }
                  }]}}
                }
                """);
        SpaceTransform.MutableOrigin origin = new SpaceTransform.MutableOrigin();
        origin.set(0.0, 0.0, 0.0, Math.PI * 0.5);
        SkillSession session = SkillSession.create(definition, origin);
        session.start();
        session.tick(1.0 / 60.0);
        RenderSnapshot snapshot = RenderSnapshot.createDefault();
        session.sample(1.0, snapshot);

        ParticleBuffer particles = snapshot.particles();
        assertTrue(particles.count() > 0);
        assertEquals(ParticleBuffer.ORIENT_VELOCITY, particles.orientMode(0));
        assertEquals(EmitterSpec.MeshForwardAxis.POS_Y, definition.phase("cast").elements().getFirst()
                .emitter().mesh().forwardAxis());
        assertForward(particles.rawBasis(), 0, EmitterSpec.MeshForwardAxis.POS_Y, -1.0, 0.0, 0.0, 2e-4);
        assertEquals(1.0, determinant(particles.rawBasis(), 0), 2e-4);
    }

    @Test
    void interpolatorSlerpsVelocityParticleBasisAndPreservesOrientationMode() {
        RenderSnapshot previous = RenderSnapshot.createDefault();
        RenderSnapshot current = RenderSnapshot.createDefault();
        RenderSnapshot output = RenderSnapshot.createDefault();
        double[] from = new double[9], to = new double[9];
        Orientation.initVelocityBasis(0.0, 0.0, 1.0, 0.0,
                EmitterSpec.MeshForwardAxis.POS_Z, from, 0);
        Orientation.initVelocityBasis(1.0, 0.0, 0.0, 0.0,
                EmitterSpec.MeshForwardAxis.POS_Z, to, 0);
        addVelocityParticle(previous.particles(), from);
        addVelocityParticle(current.particles(), to);

        new FrameInterpolator().interpolate(previous, current, 0.5, output);

        ParticleBuffer particles = output.particles();
        assertEquals(1, particles.count());
        assertEquals(ParticleBuffer.ORIENT_VELOCITY, particles.orientMode(0));
        assertForward(particles.rawBasis(), 0, EmitterSpec.MeshForwardAxis.POS_Z,
                Math.sqrt(0.5), 0.0, Math.sqrt(0.5), 2e-4);
        assertEquals(1.0, determinant(particles.rawBasis(), 0), 2e-4);
    }

    @Test
    void stoppedParticleKeepsItsVelocityBasisAfterZeroRestitutionBounce() {
        var definition = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:velocity_bounce_stop",
                  "phases": {"cast": {"duration": 2.0, "elements": [{
                    "id": "cone",
                    "emit": {
                      "burst": 1,
                      "motion": {
                        "vel": [0.0, -1.0, 0.0], "accel": [0.0, -10.0, 0.0],
                        "bounce": {"enabled": true, "groundY": 0.0, "restitution": 0.0, "friction": 0.8}
                      },
                      "particle": {
                        "lifetime": 1.0,
                        "sizeOverLife": [[0, 0.2], [1, 0.2]],
                        "alphaOverLife": [[0, 1], [1, 1]],
                        "mesh": {"shape": "CONE", "orientation": "VELOCITY"}
                      }
                    }
                  }]}}
                }
                """);
        SkillSession session = SkillSession.create(definition);
        session.start();
        RenderSnapshot spawned = RenderSnapshot.createDefault();
        session.sample(1.0, spawned);
        assertEquals(1, spawned.particles().count());
        float[] basisAtSpawn = new float[9];
        System.arraycopy(spawned.particles().rawBasis(), 0, basisAtSpawn, 0, 9);

        session.tick(0.05);
        RenderSnapshot bounced = RenderSnapshot.createDefault();
        session.sample(1.0, bounced);
        assertEquals(1, bounced.particles().count());
        assertEquals(0.0, bounced.particles().y(0), 1e-9);
        for (int k = 0; k < 9; k++) assertEquals(basisAtSpawn[k], bounced.particles().basisAt(0, k), 2e-5);

        session.tick(0.05);
        session.sample(1.0, bounced);
        for (int k = 0; k < 9; k++) assertEquals(basisAtSpawn[k], bounced.particles().basisAt(0, k), 2e-5);
    }

    @Test
    void vortexParticleFacesActualPullInDisplacementRatherThanSmoothedVelocity() {
        var definition = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:velocity_vortex_displacement",
                  "phases": {"cast": {"duration": 2.0, "elements": [{
                    "id": "pyramid",
                    "emit": {
                      "burst": 1,
                      "motion": {
                        "vortex": {"swirlSpeed": 30.0, "pullIn": 0.0, "lift": 0.0,
                          "baseRadius": 1.0, "topRadius": 1.0, "height": 2.0}
                      },
                      "particle": {
                        "lifetime": 1.0,
                        "sizeOverLife": [[0, 0.2], [1, 0.2]],
                        "alphaOverLife": [[0, 1], [1, 1]],
                        "mesh": {"shape": "PYRAMID", "orientation": "VELOCITY"}
                      }
                    }
                  }]}}
                }
                """);
        SkillSession session = SkillSession.create(definition);
        session.start();
        RenderSnapshot before = RenderSnapshot.createDefault();
        session.sample(1.0, before);
        assertEquals(1, before.particles().count());
        session.tick(0.05);
        RenderSnapshot after = RenderSnapshot.createDefault();
        session.sample(1.0, after);

        double dx = after.particles().x(0) - before.particles().x(0);
        double dy = after.particles().y(0) - before.particles().y(0);
        double dz = after.particles().z(0) - before.particles().z(0);
        assertTrue(Math.abs(dz) > 0.2, "Fixture must create a large radial pull-in/turn displacement");
        assertForward(after.particles().rawBasis(), 0, EmitterSpec.MeshForwardAxis.POS_Y, dx, dy, dz, 2e-4);
    }

    private static void assertSlerpRotations(double[] a, double[] b) {
        double[] qA = new double[4], qB = new double[4], out = new double[9];
        for (double t : new double[] {0.0, 0.25, 0.5, 0.75, 1.0}) {
            FrameInterpolator.slerpBasis(a, 0, b, 0, t, qA, qB, out, 0);
            assertEquals(1.0, determinant(out), 1e-9);
            for (double v : out) assertTrue(Double.isFinite(v));
        }
    }

    private static void addVelocityParticle(ParticleBuffer buffer, double[] basis) {
        buffer.add(0, 1, 1, false, null, 0.0, 0.0, 0.0, 1.0f,
                1.0f, 1.0f, 1.0f, 1.0f, "runrender:procedural/cone/f8",
                0.0f, 0.0f, 0.0f, 0.8f, 0.4f, false,
                0.0f, 0.0f, 1.0f, 1.0f, ParticleBuffer.ORIENT_VELOCITY, basis, 0);
    }

    private static void assertForward(double[] basis, EmitterSpec.MeshForwardAxis axis,
                                      double x, double y, double z, double tolerance) {
        double[] forward = new double[3];
        Orientation.readForwardColumn(basis, 0, axis, forward);
        double length = Math.hypot(Math.hypot(x, y), z);
        assertEquals(x / length, forward[0], tolerance);
        assertEquals(y / length, forward[1], tolerance);
        assertEquals(z / length, forward[2], tolerance);
    }

    private static void assertForward(float[] basis, int particle, EmitterSpec.MeshForwardAxis axis,
                                      double x, double y, double z, double tolerance) {
        int forwardColumn = axis == EmitterSpec.MeshForwardAxis.POS_X ? 0
                : axis == EmitterSpec.MeshForwardAxis.POS_Y ? 3 : 6;
        double length = Math.hypot(Math.hypot(x, y), z);
        assertEquals(x / length, basis[particle * 9 + forwardColumn], tolerance);
        assertEquals(y / length, basis[particle * 9 + forwardColumn + 1], tolerance);
        assertEquals(z / length, basis[particle * 9 + forwardColumn + 2], tolerance);
    }

    private static double determinant(double[] basis) {
        return determinant(basis, 0);
    }

    private static double determinant(double[] basis, int offset) {
        double cx = basis[offset + 4] * basis[offset + 8] - basis[offset + 5] * basis[offset + 7];
        double cy = basis[offset + 5] * basis[offset + 6] - basis[offset + 3] * basis[offset + 8];
        double cz = basis[offset + 3] * basis[offset + 7] - basis[offset + 4] * basis[offset + 6];
        return basis[offset] * cx + basis[offset + 1] * cy + basis[offset + 2] * cz;
    }

    private static double determinant(float[] basis, int offset) {
        double cx = basis[offset + 4] * basis[offset + 8] - basis[offset + 5] * basis[offset + 7];
        double cy = basis[offset + 5] * basis[offset + 6] - basis[offset + 3] * basis[offset + 8];
        double cz = basis[offset + 3] * basis[offset + 7] - basis[offset + 4] * basis[offset + 6];
        return basis[offset] * cx + basis[offset + 1] * cy + basis[offset + 2] * cz;
    }

    private static double columnDot(double[] a, double[] b, int column) {
        int offset = column * 3;
        return a[offset] * b[offset] + a[offset + 1] * b[offset + 1] + a[offset + 2] * b[offset + 2];
    }

    private static int firstTransverse(EmitterSpec.MeshForwardAxis axis) {
        return axis == EmitterSpec.MeshForwardAxis.POS_X ? 1 : 0;
    }
}
