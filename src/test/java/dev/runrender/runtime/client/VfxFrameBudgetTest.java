package dev.runrender.runtime.client;

import com.mojang.blaze3d.textures.GpuTexture;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.Curve;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.VolumeBuffer;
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
        g.distortion(0, 0, 10, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 32, false, 0.5, 1);
        assertFalse(g.hasGeometry());
        assertEquals(128, g.droppedQuads());
        g.plane(g.batch(null), 0, 0, 0, 1, 1, BASIS, 0, -1);
        assertEquals(4, g.batchVertexCount());
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
    }

    @Test
    void distortionInvisibleToRendererDoesNotReserveVertices() {
        var g = new VfxGeometry(1);
        g.begin(camera, frame);
        // Near-plane fade and the zero-alpha start/end of the envelope.
        g.distortion(0, 0, 0, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 8, false, 0.5, 1);
        g.distortion(0, 0, 10, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 8, false, 0, 1);
        g.distortion(0, 0, 10, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 8, false, 1, 1);
        assertEquals(0, g.distortionDrawCount());
        assertEquals(0, frame.usedVertices());
        assertFalse(frame.limited());

        g.distortion(0, 0, 10, 1, 1, 1, BASIS, 0, -1, 0, 1, 1, 1, 8, false, 0.5, 1);
        assertEquals(1, g.distortionDrawCount());
        assertEquals(8 * 2 * 4, frame.usedVertices());
    }

    @Test
    void forcedVanillaKeepsPlaneWithDistortionInTheSameEffect() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:forcevanilla","phases":{"show":{"duration":1,"elements":[
                   {"id":"wave","duration":1,"distortion":{"minRadius":0.3,"maxRadius":2.8,"strength":0.75,"facets":36}},
                   {"id":"plane","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var pb = new VfxPlayback(1L, Identifier.parse(def.id()), def, null, false, -1, false,
                new Vec3(0, 0, 10), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        try {
            for (int i = 0; i < 8; i++) pb.tick(null);
            assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - 4));
            var g = pb.extract(camera, 0.5f, false, frame);
            assertEquals(0, g.distortionDrawCount());
            assertEquals(4, g.batchVertexCount());
            assertEquals(0, g.droppedQuads());
        } finally {
            ShaderPackCompat.resetForTest();
        }
    }

    @Test
    void flatRibbonAndTrailCountOnlyAdmittedQuadsAndKeepDropCharges() {
        for (boolean surface : new boolean[]{false, true}) {
            frame.reset();
            assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - 8));
            var g = new VfxGeometry(1);
            g.begin(camera, frame);
            var batch = g.batch(null);
            g.plane(batch, 0, 0, 0, 1, 1, BASIS, 0, -1);
            g.beginStrip();
            int[] colors = {-1, 0, 0, -1, -1};
            for (int i = 0; i < colors.length; i++) {
                g.stripPoint(i, 1, 10, 0.15, colors[i], 0, 1, 0, i);
            }
            int emitted = surface ? g.finishSurfaceStrip(batch) : g.finishStrip(batch);
            assertEquals(1, emitted, "only new vertices admitted to this batch count");
            assertEquals(8, g.batchVertexCount());
            assertEquals(2, g.droppedQuads(), "transparent gap is not an attempted quad");
            assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
            assertTrue(frame.limited());
        }
    }

    @Test
    void crossStripKeepsPairsAtomicAndCountsAllVisibleDroppedPairs() {
        assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - 12));
        var g = new VfxGeometry(1);
        g.begin(camera, frame);
        var batch = g.batch(null);
        g.beginStrip();
        int[] colors = {-1, -1, 0, 0, -1};
        for (int i = 0; i < colors.length; i++) {
            g.stripPoint(i, 1, 10, 0.15, colors[i], 0, 1, 0, i);
        }
        assertEquals(2, g.finishCrossStrip(batch));
        assertEquals(8, g.batchVertexCount(), "both planes of only the first segment fit");
        assertEquals(4, g.droppedQuads(), "include the last visible pair, but not the transparent gap");
        assertEquals(VfxFrameBudget.MAX_VERTICES - 4, frame.usedVertices());
        assertTrue(frame.limited());
        g.plane(batch, 0, 0, 0, 1, 1, BASIS, 0, -1);
        assertEquals(12, g.batchVertexCount(), "the unused four vertices are available to other geometry");
        assertEquals(VfxFrameBudget.MAX_VERTICES, frame.usedVertices());
    }

    @Test
    void glowAndArcOnlyCountAndDrawWholeSegments() {
        for (int remaining : new int[] {4, 20, 24, 28}) {
            frame.reset();
            assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - remaining));
            var g = new VfxGeometry(1);
            g.begin(camera, frame);
            g.beginStrip();
            for (int i = 0; i < 3; i++) g.stripPoint(i, 1, 10, 0.15, -1);
            int glow = g.finishGlowStrip(g.batch(null, true), 0.34);
            assertEquals(remaining >= 24 ? 6 : 0, glow);
            assertEquals(glow * 4, g.batchVertexCount());
            assertEquals(6, g.droppedQuads());

            frame.reset();
            assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - remaining));
            g.begin(camera, frame);
            g.beginStrip();
            for (int i = 0; i < 3; i++) g.stripPoint(i, 1, 10, 0.15, -1);
            int arc = g.finishArcStrip(true, 0.35, 2.0, 0);
            // Headless arc uses five quads. If textures are available, a segment uses three.
            assertTrue(arc == 0 || arc == 3 || arc == 5 || arc == 6, "Unexpected partial arc: " + arc);
            assertEquals(arc * 4, g.batchVertexCount());
            if (remaining == 4) assertEquals(0, arc);
        }
    }

    @Test
    void raymarchQuotaFallsBackWithoutSpendingAnotherRaymarchSlot() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:volume","phases":{"show":{"duration":1,
                  "elements":[{"id":"a","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var pb = new VfxPlayback(1L, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        var spec = new VisualSpec.VolumeSmoke(VisualSpec.VolumeSmoke.Shape.SPHERE, 2, 3, 1.5, 0.9, 0.5, 0.2,
                12, 9, dev.runrender.model.Vec3.ZERO, 0.3, Curve.ONE, Curve.ONE,
                dev.runrender.model.Vec3.ONE, dev.runrender.model.Vec3.ONE);
        var volumes = new VolumeBuffer(33);
        for (int i = 0; i < 33; i++) volumes.add(i, 1, spec, 0, 0, 10 + i, 1, 1, 1, BASIS, 0, 0.5, 0.4);
        var g = pb.geometry();
        for (boolean soft : new boolean[] {true, false}) {
            frame.reset();
            g.begin(camera, frame);
            pb.submitVolumes(camera, volumes, true, soft);
            assertEquals(32, g.raymarchVolumeCount());
            int quads = soft ? g.softVolumeQuadCount() : g.batchVertexCount() / 4;
            assertTrue(quads > 0 && quads <= 128, "The overflow smoke should use bounded slices: " + quads);
            assertEquals((32 * VfxFrameBudget.RAYMARCH_QUADS + quads) * 4, frame.usedVertices());
        }
        assertTrue(VolumeRaymarchPipeline.canSampleDepth(GpuTexture.USAGE_TEXTURE_BINDING));
        assertTrue(VolumeRaymarchPipeline.canSampleDepth(GpuTexture.USAGE_COPY_SRC));
        assertFalse(VolumeRaymarchPipeline.canSampleDepth(0));
    }

    @Test
    void expiredVolumeEnvelopesDoNotUseRaymarchQuotaOrForceVisibleVolumesToSlices() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:faded","phases":{"show":{"duration":1,
                  "elements":[{"id":"anchor","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var pb = new VfxPlayback(1L, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        var volumes = new VolumeBuffer(VfxFrameBudget.MAX_RAYMARCH_VOLUMES + 1);
        var geometry = pb.geometry();
        for (double faded : new double[] {0.0, 1e-4}) {
            volumes.clear();
            var invisible = volumeWithEnvelope(Curve.constant(faded));
            double visibleDensity = faded == 0.0 ? Math.nextUp(1e-4) : 0.5;
            var visible = volumeWithEnvelope(Curve.constant(visibleDensity));
            for (int i = 0; i < VfxFrameBudget.MAX_RAYMARCH_VOLUMES; i++) {
                volumes.add(i, 1, invisible, 0, 0, 10 + i, 1, 1, 1, BASIS, 0, 0.5, 0.4);
            }
            volumes.add(999, 1, visible, 0, 0, 80, 1, 1, 1, BASIS, 0, 0.5, 0.4);
            for (boolean soft : new boolean[] {true, false}) {
                frame.reset();
                geometry.begin(camera, frame);
                pb.submitVolumes(camera, volumes, true, soft);
                assertEquals(1, geometry.raymarchVolumeCount());
                assertSame(visible, geometry.raymarchVolumeDraw(0).spec);
                assertEquals(visibleDensity, geometry.raymarchVolumeDraw(0).lifeDensity);
                assertEquals(VfxFrameBudget.RAYMARCH_QUADS * 4, frame.usedVertices());
                assertEquals(0, geometry.softVolumeQuadCount());
                assertEquals(0, geometry.batchVertexCount());
                assertFalse(frame.limited());
            }
        }
    }

    private static VisualSpec.VolumeSmoke volumeWithEnvelope(Curve envelope) {
        return new VisualSpec.VolumeSmoke(VisualSpec.VolumeSmoke.Shape.SPHERE, 2, 3, 1.5, 0.9, 0.5, 0.2,
                12, 9, dev.runrender.model.Vec3.ZERO, 0.3, envelope, Curve.ONE,
                dev.runrender.model.Vec3.ONE, dev.runrender.model.Vec3.ONE);
    }

    @Test
    void specializedLimitsChargeOnlyAcceptedDrawsAndResetTogether() {
        for (int round = 0; round < 2; round++) {
            frame.reset();
            for (int i = 0; i < VfxFrameBudget.MAX_GPU_DRAWS; i++) assertTrue(frame.tryGpuMesh(2));
            for (int i = 0; i < VfxFrameBudget.MAX_PARTICLES; i++) {
                assertTrue(frame.tryParticleScan());
                frame.admitParticle();
            }
            for (int i = 0; i < VfxFrameBudget.MAX_SOFT_QUADS; i++) assertTrue(frame.trySoftQuad());
            for (int i = 0; i < VfxFrameBudget.MAX_RAYMARCH_VOLUMES; i++) assertTrue(frame.tryRaymarchVolume());
            assertTrue(frame.tryDistortion(VfxFrameBudget.MAX_DISTORTION_QUADS));
            assertFalse(frame.limited());
            int expected = 4 * (VfxFrameBudget.MAX_GPU_DRAWS * 2 + VfxFrameBudget.MAX_SOFT_QUADS
                    + VfxFrameBudget.MAX_RAYMARCH_VOLUMES * VfxFrameBudget.RAYMARCH_QUADS
                    + VfxFrameBudget.MAX_DISTORTION_QUADS);
            assertFalse(frame.tryGpuMesh(1));
            assertFalse(frame.tryParticleScan());
            assertFalse(frame.trySoftQuad());
            assertFalse(frame.tryRaymarchVolume());
            assertFalse(frame.tryDistortion(16));
            assertTrue(frame.limited());
            assertEquals(expected, frame.usedVertices());
        }
    }

    @Test
    void rawParticleScanLimitIsIndependentOfVisibleAdmissions() {
        for (int i = 0; i < VfxFrameBudget.MAX_PARTICLE_SCANS - 1; i++) assertTrue(frame.tryParticleScan());
        assertFalse(frame.limited());
        assertTrue(frame.tryParticleScan());
        frame.admitParticle();
        assertFalse(frame.tryParticleScan());
        assertTrue(frame.limited());
        assertEquals(0, frame.usedVertices());
        frame.reset();
        assertTrue(frame.tryParticleScan());
        assertFalse(frame.limited());
    }

    @Test
    void particlePlannerUsesTheRemainderAfterOrdinaryMeshesAndOtherVertices() {
        for (int i = 0; i < VfxFrameBudget.MAX_GPU_DRAWS - 4; i++) assertTrue(frame.tryGpuMesh(1));
        assertTrue(frame.tryVertices(VfxFrameBudget.MAX_VERTICES - frame.usedVertices() - 600));
        assertEquals(4, frame.remainingGpuDraws());
        assertEquals(150, frame.remainingGpuMeshQuads());
        int[] quads = {75, 75, 75, 5, 5, 5};
        var allocator = new ParticleMeshAllocator(2, quads.length);
        boolean[] planned = allocator.select(new int[]{3,3}, 2, quads, new long[]{0,1,2,0,1,2},
                frame.remainingGpuDraws(), frame.remainingGpuMeshQuads());
        assertArrayEquals(new boolean[]{true, false, false, true, true, true}, planned);
        for (int j = 0; j < quads.length; j++) if (planned[j]) assertTrue(frame.tryGpuMesh(quads[j]));
        assertEquals(0, frame.remainingGpuDraws());
        assertEquals(60, frame.remainingGpuMeshQuads());
        assertFalse(frame.limited());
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
