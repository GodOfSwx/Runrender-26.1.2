package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VdfLimits;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleMeshExtractionTest {
    private static final String BURST = """
            "emit":{"burst":600,"motion":{"shape":"BOX","spread":[1,1,1],"seed":27},
                    "particle":{"capacity":600,"lifetime":1,"mesh":{"resource":"test:tiny.obj"}}}
            """;
    private final CameraRenderState camera = new CameraRenderState();
    private final VfxFrameBudget frame = new VfxFrameBudget();
    private final List<VfxGeometry> out = new ArrayList<>();

    @BeforeEach void prepare() {
        camera.initialized = true;
        camera.pos = Vec3.ZERO;
        ObjMeshCache.putForTest(Identifier.parse("test:tiny.obj"), false,
                ObjMesh.parse("v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n", null, false));
    }

    @AfterEach void cleanUp() {
        ObjMeshCache.clear();
    }

    @Test void unrelatedPlaneCrossingTheFrustumDoesNotReplaceParticleIdentities() {
        var particles = playback(1, 0, -20, BURST);
        var plane = playback(2, 55, -25, "\"plane\":{\"width\":1,\"height\":1}");
        var scene = Map.of(1, particles, 2, plane);
        // Freeze simulation and camera position. Only the plane crosses the view boundary.
        extract(scene, 40, 1, 0, true, true);
        var initial = positions(particles);
        assertEquals(512, initial.size());
        assertEquals(600, particles.geometry().particles);
        extract(scene, 120, 2, 0, true, true);
        assertEquals(4, plane.geometry().batchVertexCount());
        assertEquals(4 * 513, frame.usedVertices());
        assertEquals(initial, positions(particles));
        extract(scene, 40, 1, 0, true, true);
        assertEquals(initial, positions(particles));
        // Demonstrate that this fixture would detect the old single-playback FIFO route.
        extract(scene, 40, 1, 0, true, false);
        assertNotEquals(initial, positions(particles));
    }

    @Test void ordinaryMeshExtractedLaterKeepsItsDrawUnderBothSharedLimits() {
        var particles = playback(1, 0, -20, BURST);
        var ordinary = playback(2, 0, -30, "\"mesh\":{\"resource\":\"test:tiny.obj\"}");
        var scene = Map.of(2, ordinary, 1, particles);
        extract(scene, 40, 2, 0, true, true);
        assertEquals(1, ordinary.geometry().gpuMeshDrawCount());
        assertEquals(511, particles.geometry().gpuMeshDrawCount());
        assertEquals(0, frame.remainingGpuDraws());
        assertEquals(4 * 512, frame.usedVertices());
        extract(scene, 40, 2, VfxFrameBudget.MAX_VERTICES - 4 * 17, true, true);
        assertEquals(1, ordinary.geometry().gpuMeshDrawCount());
        assertEquals(16, particles.geometry().gpuMeshDrawCount());
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
        assertEquals(512 - 17, frame.remainingGpuDraws());
        // No stale planner or grants when the vanilla path takes over.
        extract(scene, 40, 2, 0, false, true);
        assertEquals(0, ordinary.geometry().gpuMeshDrawCount());
        assertEquals(0, particles.geometry().gpuMeshDrawCount());
        assertEquals(4 * 601, frame.usedVertices());
    }

    @Test void onlyGrantedPlannedMeshesLookUpTheirExplicitTexture() throws ReflectiveOperationException {
        String rawTexture = "test:textures/vfx/explicit-particle.png";
        var particles = playback(1, 0, -20, singleTexturedMesh(rawTexture));
        var scene = Map.of(1, particles);
        var textureCache = VfxPlayback.class.getDeclaredField("textureCache");
        textureCache.setAccessible(true);
        var ids = (Map<?, ?>) textureCache.get(particles);
        // Remove the constructor-warmed ID to make an extraction-time lookup observable.
        assertEquals(Identifier.parse(rawTexture), ids.remove(rawTexture));

        // One quad remaining cannot fit this two-quad mesh, even with all draws available.
        extract(scene, 40, 1, VfxFrameBudget.MAX_VERTICES - 4, true, true);
        assertEquals(1, particles.geometry().particles);
        assertEquals(2, particles.geometry().droppedQuads());
        assertEquals(0, particles.geometry().gpuMeshDrawCount());
        assertEquals(VfxFrameBudget.MAX_VERTICES - 4, frame.usedVertices());
        assertEquals(VfxFrameBudget.MAX_GPU_DRAWS, frame.remainingGpuDraws());
        assertFalse(ids.containsKey(rawTexture));

        // Mesh draw exhaustion independently prevents the same candidate from reaching lookup.
        frame.reset();
        for (int i = 0; i < VfxFrameBudget.MAX_GPU_DRAWS; i++) assertTrue(frame.tryGpuMesh(1));
        out.clear();
        assertEquals(1, ClientVfxManager.extractPlaybacks(Map.of(), scene, camera, 1, out, frame, true, true));
        assertEquals(1, particles.geometry().particles);
        assertEquals(2, particles.geometry().droppedQuads());
        assertEquals(0, particles.geometry().gpuMeshDrawCount());
        assertEquals(4 * VfxFrameBudget.MAX_GPU_DRAWS, frame.usedVertices());
        assertEquals(0, frame.remainingGpuDraws());
        assertFalse(ids.containsKey(rawTexture));

        // At the exact fit boundary the same candidate draws and its explicit texture wins.
        extract(scene, 40, 1, VfxFrameBudget.MAX_VERTICES - 8, true, true);
        assertEquals(0, particles.geometry().droppedQuads());
        assertEquals(1, particles.geometry().gpuMeshDrawCount());
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
        assertEquals(Identifier.parse(rawTexture), ids.get(rawTexture));
        assertEquals(Identifier.parse(rawTexture), particles.geometry().gpuMeshDraw(0).texture);
    }

    @Test void grantedPlannedMeshUsesTheSameObjDefaultAsTheImmediatePaths() {
        var particles = playback(1, 0, -20, singleTexturedMesh(null));
        var scene = Map.of(1, particles);
        var expected = Identifier.parse("test:textures/vfx/obj-default.png");
        for (boolean fair : new boolean[] {true, false}) {
            extract(scene, 40, 1, VfxFrameBudget.MAX_VERTICES - 8, true, fair);
            assertEquals(1, particles.geometry().gpuMeshDrawCount());
            assertEquals(expected, particles.geometry().gpuMeshDraw(0).texture);
            assertEquals(2, particles.geometry().texturedQuads());
            assertEquals(0, particles.geometry().droppedQuads());
            assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
        }
        extract(scene, 40, 1, VfxFrameBudget.MAX_VERTICES - 8, false, true);
        assertEquals(0, particles.geometry().gpuMeshDrawCount());
        assertEquals(2, particles.geometry().texturedQuads());
        assertEquals(0, particles.geometry().droppedQuads());
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
    }

    private static String singleTexturedMesh(String explicitTexture) {
        ObjMeshCache.putForTest(Identifier.parse("test:paired.obj"), false,
                ObjMesh.parse("v 0 0 0\nv 1 0 0\nv 0 1 0\nv 0 0 1\nf 1 2 3\nf 1 4 2\n",
                        "newmtl test\nmap_Kd obj-default.png\n", false));
        return (explicitTexture == null ? "" : "\"material\":{\"texture\":\"" + explicitTexture + "\"},") + """
                "emit":{"burst":1,"particle":{"capacity":1,"lifetime":1,"mesh":{"resource":"test:paired.obj"}}}
                """;
    }

    @Test void sixSaturatedGroupsKeepAnEqualShareAcrossSyncedAndLocalPlaybacks() {
        var synced = new LinkedHashMap<Long, VfxPlayback>();
        var local = new LinkedHashMap<Integer, VfxPlayback>();
        for (int i = 0; i < 3; i++) {
            synced.put((long) i, playback(i, 0, -20 - i, BURST));
            local.put(i + 3, playback(i + 3, 0, -23 - i, BURST));
        }
        camera.projectionMatrix.setPerspective((float) Math.toRadians(40), 16f / 9, .05f, 256);
        assertEquals(6, ClientVfxManager.extractPlaybacks(synced, local, camera, 1, out, frame, true, true));
        assertEquals(List.of(85, 85, 85, 85, 86, 86), out.stream().map(VfxGeometry::gpuMeshDrawCount).toList());
        assertEquals(0, frame.remainingGpuDraws());
        assertEquals(4 * 512, frame.usedVertices());
    }

    @Test void invisibleParticlesDoNotSpendAdmissionsButStillStopAtRawScanLimit() {
        int perPlayback = VdfLimits.MAX_POOL_CAPACITY;
        int fullGroups = VfxFrameBudget.MAX_PARTICLES / perPlayback;
        assertEquals(VfxFrameBudget.MAX_PARTICLES, fullGroups * perPlayback);
        var scene = new LinkedHashMap<Integer, VfxPlayback>();
        for (int i = 1; i <= fullGroups + 1; i++) {
            // Nonzero in simulation, but rounds to zero in the renderer's packed tint.
            var invisible = playback(i, 0, -10 - i, meshBurst(perPlayback, "0.001"));
            assertEquals(perPlayback, invisible.estimateParticleCount());
            scene.put(i, invisible);
        }
        var extra = scene.remove(fullGroups + 1);
        var far = playback(100, 0, -30, meshBurst(1, "1"));
        scene.put(100, far);

        for (boolean gpu : new boolean[] {true, false}) {
            extract(scene, 40, fullGroups + 1, 0, gpu, true);
            assertEquals(gpu ? 1 : 0, far.geometry().gpuMeshDrawCount());
            assertEquals(gpu ? 0 : 4, far.geometry().batchVertexCount());
            assertEquals(VfxFrameBudget.MAX_GPU_DRAWS - (gpu ? 1 : 0), frame.remainingGpuDraws());
            assertEquals(4, frame.usedVertices());
            assertFalse(frame.limited());

            scene.put(fullGroups + 1, extra);
            extract(scene, 40, fullGroups + 2, 0, gpu, true);
            assertEquals(0, far.geometry().gpuMeshDrawCount());
            assertEquals(0, far.geometry().batchVertexCount());
            assertEquals(VfxFrameBudget.MAX_GPU_DRAWS, frame.remainingGpuDraws());
            assertEquals(0, frame.usedVertices());
            assertTrue(frame.limited());
            scene.remove(fullGroups + 1);
        }
    }

    private static String meshBurst(int count, String alpha) {
        return """
                "emit":{"burst":%d,"motion":{"shape":"BOX","spread":[1,1,1],"seed":27},
                        "particle":{"capacity":%d,"lifetime":1,"alphaOverLife":[[0,%s],[1,%s]],
                                    "mesh":{"resource":"test:tiny.obj"}}}
                """.formatted(count, count, alpha, alpha);
    }

    @Test void deferredVelocityDrawsMatchEagerIncludingBudgetChangesAndFallbacks() {
        String velocity = """
                "emit":{"burst":150,"motion":{"shape":"BOX","spread":[1,1,1],"seed":27,
                        "vel":[1,2,1],"velJitter":[1,1,1],"accel":[1,-16,0],"spinSpeed":8},
                        "particle":{"capacity":150,"lifetime":1,
                        "mesh":{"resource":"test:tiny.obj","orientation":"VELOCITY"}}}
                """;
        var eager = new LinkedHashMap<Integer, VfxPlayback>();
        var deferred = new LinkedHashMap<Integer, VfxPlayback>();
        for (int i = 0; i < 6; i++) {
            eager.put(i, playback(i, 2 * i, -20 - i, velocity));
            deferred.put(i, playback(i, 2 * i, -20 - i, velocity));
        }
        frame.deferredParticleBasis = false;
        var other = new VfxFrameBudget();
        other.deferredParticleBasis = true;
        var plan = new ParticleMeshPlan(6, new PlaybackFrustum());
        var playbacks = eager.values().toArray(VfxPlayback[]::new);
        plan.beginFrame(playbacks, 6, other);
        assertTrue(plan.deferVelocityBasis);
        plan.beginFrame(playbacks, 1, other);
        assertFalse(plan.deferVelocityBasis);
        plan.beginFrame(playbacks, 6, frame);
        assertFalse(plan.deferVelocityBasis);
        for (int pass = 0; pass < 7; pass++) {
            boolean gpu = pass != 3, fair = pass != 4;
            float fraction = new float[]{.17f, .39f, .69f, .58f, .58f, 1, 0}[pass];
            int spent = pass == 2 ? VfxFrameBudget.MAX_VERTICES - 4 * 17 : 0;
            int fov = pass == 1 ? 14 : 60;
            camera.projectionMatrix.setPerspective((float) Math.toRadians(fov), 16f / 9, .05f, 256);
            if (pass == 6) {
                eager.values().forEach(p -> p.setPaused(true));
                deferred.values().forEach(p -> p.setPaused(true));
            }
            frame.reset();
            other.reset();
            assertTrue(frame.tryVertices(spent));
            assertTrue(other.tryVertices(spent));
            out.clear();
            int visible = ClientVfxManager.extractPlaybacks(Map.of(), eager, camera, fraction, out, frame, gpu, fair);
            var actual = new ArrayList<VfxGeometry>();
            assertEquals(visible, ClientVfxManager.extractPlaybacks(Map.of(), deferred, camera, fraction,
                    actual, other, gpu, fair));
            assertEquals(frame.usedVertices(), other.usedVertices());
            assertEquals(frame.remainingGpuDraws(), other.remainingGpuDraws());
            assertEquals(frame.limited(), other.limited());
            assertEquals(out.size(), actual.size());
            if (pass == 0) assertEquals(0, other.remainingGpuDraws());
            if (pass == 2) assertEquals(VfxFrameBudget.MAX_VERTICES, other.usedVertices());
            for (int j = 0; j < out.size(); j++) {
                var a = out.get(j);
                var b = actual.get(j);
                assertEquals(a.droppedQuads(), b.droppedQuads());
                assertEquals(a.particles, b.particles);
                assertEquals(a.batchVertexCount(), b.batchVertexCount());
                assertEquals(a.gpuMeshDrawCount(), b.gpuMeshDrawCount());
                for (int k = 0; k < a.gpuMeshDrawCount(); k++) {
                    var expected = a.gpuMeshDraw(k);
                    var draw = b.gpuMeshDraw(k);
                    assertEquals(expected.relX, draw.relX);
                    assertEquals(expected.relY, draw.relY);
                    assertEquals(expected.relZ, draw.relZ);
                    assertEquals(expected.argb, draw.argb);
                    assertArrayEquals(expected.basis, draw.basis);
                }
            }
        }
    }

    private static VfxPlayback playback(int id, int x, int z, String visual) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:extract","phases":{"p":{"duration":2,"elements":[
                  {"id":"e","duration":2,%s}]}}}
                """.formatted(visual));
        var playback = new VfxPlayback(id, Identifier.parse(def.id()), def, null, false, -1, false,
                new Vec3(x, 0, z), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(playback.tick(null));
        return playback;
    }

    private void extract(Map<Integer, VfxPlayback> scene, int fov, int expectedVisible, int spent,
                         boolean gpu, boolean fair) {
        camera.projectionMatrix.setPerspective((float) Math.toRadians(fov), 16f / 9, .05f, 256);
        out.clear();
        frame.reset();
        assertTrue(frame.tryVertices(spent));
        assertEquals(expectedVisible, ClientVfxManager.extractPlaybacks(Map.of(), scene, camera, 1, out, frame, gpu, fair));
        assertNull(frame.particleMeshes);
    }

    // Every particle in this stationary, seeded burst has a unique position: compare the
    // actual emitted draw stream, including its order, not just the number of grants.
    private static List<Position> positions(VfxPlayback playback) {
        var geometry = playback.geometry();
        var result = new ArrayList<Position>();
        for (int i = 0; i < geometry.gpuMeshDrawCount(); i++) {
            var draw = geometry.gpuMeshDraw(i);
            result.add(new Position(draw.relX, draw.relY, draw.relZ));
        }
        assertEquals(result.size(), new HashSet<>(result).size());
        return result;
    }

    private record Position(float x, float y, float z) {}
}
