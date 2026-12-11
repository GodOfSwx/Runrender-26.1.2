package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class VfxFrameBudgetTest {
    private static final double[] BASIS = {1,0,0, 0,1,0, 0,0,1};
    private final VfxFrameBudget frame = new VfxFrameBudget();
    private final CameraRenderState camera = new CameraRenderState();

    VfxFrameBudgetTest() {
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
    }

    @Test
    void manyEffectsShareOneLimitAndRecoverNextFrame() {
        int total = 0;
        for (int i = 0; i < 64; i++) {
            var g = new VfxGeometry(i);
            g.begin(camera, frame);
            var batch = g.batch(null);
            for (int j = 0; j < 4096; j++) g.plane(batch, 0, 0, 0, 1, 1, BASIS, 0, -1);
            assertEquals(4096, g.batchVertexCount() / 4 + g.droppedQuads());
            assertEquals(g.batchVertexCount() > 0, g.hasGeometry());
            total += g.batchVertexCount();
        }
        assertTrue(frame.limited());
        assertEquals(VfxFrameBudget.MAX_VERTICES, total);
        assertEquals(total, frame.usedVertices());
        frame.reset();
        assertEquals(0, frame.usedVertices());
        assertFalse(frame.limited());
        assertTrue(frame.tryVertices(4));
    }

    @Test
    void smallDiscsSimplifyUnderLoadWhileLargeAndHollowSilhouettesKeepDetail() {
        var g = new VfxGeometry(1);
        g.begin(camera, frame);
        frame.planRadials(VfxFrameBudget.FULL_DETAIL_RADIALS);
        g.radial(0, 0, 10, .5, .5, 0, null, 0, -1, false);
        assertEquals(64, g.radialQuads);
        frame.planRadials(VfxFrameBudget.FULL_DETAIL_RADIALS + 1);
        g.radial(0, 0, 10, .5, .5, 0, null, 0, -1, false);
        assertEquals(64 + 32, g.radialQuads);
        frame.planRadials(4096);
        g.radial(0, 0, 10, .5, .5, 0, null, 0, -1, false);
        g.radial(0, 0, 10, .5, .5, .8, null, 0, -1, false);
        g.radial(0, 0, 1, .5, .5, 0, null, 0, -1, false);
        assertEquals(64 + 32 + 16 + 32 + 64, g.radialQuads);
        assertEquals(3, frame.simplifiedRadials());
        assertEquals(g.radialQuads * 4, frame.usedVertices());
        assertFalse(frame.limited());
        frame.reset();
        g.begin(camera, frame);
        g.radial(0, 0, 10, .5, .5, 0, null, 0, -1, false);
        assertEquals(64, g.radialQuads);
        assertEquals(0, frame.simplifiedRadials());
    }

    @Test
    void oversizedShapesLeaveSpaceForOneWholeQuad() {
        var g = new VfxGeometry(1);
        g.begin(camera, frame);
        assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - 4));
        assertFalse(frame.tryGpuMesh(2));
        g.radial(0, 0, 0, 1, 1, 0, null, 0, -1, false);
        g.distortion(0, 0, 0, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 32, false, 0, 1);
        assertFalse(g.hasGeometry());
        assertEquals(128, g.droppedQuads());
        g.plane(g.batch(null), 0, 0, 0, 1, 1, BASIS, 0, -1);
        assertEquals(4, g.batchVertexCount());
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
    }

    @Test
    void specializedLimitsChargeOnlyAcceptedDrawsAndResetTogether() {
        for (int round = 0; round < 2; round++) {
            frame.reset();
            for (int i = 0; i < VfxFrameBudget.MAX_GPU_DRAWS; i++) assertTrue(frame.tryGpuMesh(2));
            for (int i = 0; i < VfxFrameBudget.MAX_PARTICLES; i++) assertTrue(frame.tryParticle());
            for (int i = 0; i < VfxFrameBudget.MAX_SOFT_QUADS; i++) assertTrue(frame.trySoftQuad());
            for (int i = 0; i < VfxFrameBudget.MAX_RAYMARCH_VOLUMES; i++) assertTrue(frame.tryRaymarchVolume());
            assertTrue(frame.tryDistortion(VfxFrameBudget.MAX_DISTORTION_QUADS));
            assertFalse(frame.limited());
            int expected = 4 * (VfxFrameBudget.MAX_GPU_DRAWS * 2 + VfxFrameBudget.MAX_SOFT_QUADS
                    + VfxFrameBudget.MAX_RAYMARCH_VOLUMES * VfxFrameBudget.RAYMARCH_QUADS
                    + VfxFrameBudget.MAX_DISTORTION_QUADS);
            assertFalse(frame.tryGpuMesh(1));
            assertFalse(frame.tryParticle());
            assertFalse(frame.trySoftQuad());
            assertFalse(frame.tryRaymarchVolume());
            assertFalse(frame.tryDistortion(16));
            assertTrue(frame.limited());
            assertEquals(expected, frame.usedVertices());
        }
    }

    @Test
    void nearestLocalAndSyncedEffectsWinButDrawBackToFrontWithStableTies() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:near","phases":{"show":{"duration":1,
                 "elements":[{"id":"a","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var synced = new LinkedHashMap<Long, VfxPlayback>();
        var local = new LinkedHashMap<Integer, VfxPlayback>();
        for (int i = 0; i < 4; i++) {
            var pb = new VfxPlayback(i + 1, Identifier.parse(def.id()), def, null, false, -1, false,
                    new Vec3(i == 0 ? 20 : i == 3 ? 1 : 5, 0, 0), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
            pb.tick(null);
            if (i < 2) synced.put(pb.id(), pb);
            else local.put(i, pb);
        }
        var visible = new ArrayList<VfxGeometry>();
        assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - 12));
        assertEquals(4, ClientVfxManager.extractPlaybacks(synced, local, camera, 0.5f, visible, frame));
        assertEquals(List.of(2L, 3L, 4L), visible.stream().map(g -> g.id).toList());
        assertTrue(frame.limited());
        frame.reset();
        visible.clear();
        ClientVfxManager.extractPlaybacks(synced, local, camera, 0.5f, visible, frame);
        assertEquals(List.of(1L, 2L, 3L, 4L), visible.stream().map(g -> g.id).toList());
        assertEquals(16, frame.usedVertices());
    }
}
