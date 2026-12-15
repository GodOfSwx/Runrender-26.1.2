package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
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
