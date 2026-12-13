package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.simulation.SpaceTransform;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ParticleSpaceContractTest {
    private static final double EPS = 1e-9;

    @Test
    void localRotatesTheSpawnAndInitialVelocityButAccelerationStaysWorldSpace() {
        var localAnchor = new SpaceTransform.MutableOrigin();
        var worldAnchor = new SpaceTransform.MutableOrigin();
        localAnchor.set(0, 64, 0, Math.PI * 0.5);
        worldAnchor.set(0, 64, 0, Math.PI * 0.5);
        var local = start("LOCAL", localAnchor);
        var world = start("WORLD", worldAnchor);
        var atLocalSpawn = local.currentSnapshot().particles();
        var atWorldSpawn = world.currentSnapshot().particles();
        assertEquals(1, atLocalSpawn.count());
        assertEquals(1, atWorldSpawn.count());
        double localX = atLocalSpawn.x(0);
        double worldZ = atWorldSpawn.z(0);
        assertTrue(Math.abs(worldZ) > 0.01, "Fixture must exercise the spread vector");
        assertParticle(-worldZ, 0, atLocalSpawn);
        assertParticle(0, worldZ, atWorldSpawn);

        local.tick(0.05);
        world.tick(0.05);
        assertParticle(localX - 0.10, 0.01, local.currentSnapshot().particles());
        assertParticle(0, worldZ + 0.11, world.currentSnapshot().particles());

        // Changing the anchor after the burst must not translate or turn existing particles.
        localAnchor.set(20, 80, 40, Math.PI);
        worldAnchor.set(20, 80, 40, Math.PI);
        local.tick(0.05);
        world.tick(0.05);
        assertParticle(localX - 0.20, 0.03, local.currentSnapshot().particles());
        assertParticle(0, worldZ + 0.23, world.currentSnapshot().particles());
    }

    private static SkillSession start(String particleSpace, SpaceTransform anchor) {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:particle_space","phases":{"show":{"duration":1,"elements":[
                  {"id":"dust","emit":{"burst":1,
                    "motion":{"shape":"BOX","spread":[0,0,1],"vel":[0,0,2],"accel":[0,0,4],"seed":22},
                    "particle":{"space":"%s","capacity":8,"lifetime":1}}}
                ]}}}
                """.formatted(particleSpace)), anchor);
        session.start();
        return session;
    }

    private static void assertParticle(double x, double z, ParticleBuffer particles) {
        assertEquals(1, particles.count());
        assertEquals(x, particles.x(0), EPS);
        assertEquals(64, particles.y(0), EPS);
        assertEquals(z, particles.z(0), EPS);
    }
}
