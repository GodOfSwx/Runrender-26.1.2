package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.VolumeBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class VolumeFallbackPrecisionTest {
    private static final SkillDefinition SMOKE = VdfJsonReader.load("""
            {"vdf_version":2,"id":"test:smoke","phases":{"show":{"duration":2,"elements":[
              {"id":"cloud","duration":2,"scale":[0.75,1.25,0.875],
               "volume":{"shape":"SPHERE","radius":0.375,"emission":1,"density":1,"slices":12,"grid":9}}
            ]}}}
            """);

    @Test
    void vanillaPlaybackExtractsTheSameVerticesAfterWorldTranslation() {
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        try {
            var near = extract(0);
            near.assertSameAs(extract(20_000_000));
            near.assertSameAs(extract(-29_000_000));
        } finally {
            ShaderPackCompat.resetForTest();
        }
    }

    @Test
    void profilingVanillaSlicesPreservesTheExtractedVertices(@TempDir Path dir) throws Exception {
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        VfxPerfMonitor.setEnabled(true);
        try {
            var reference = extract(0);
            assertTrue(VfxPerfMonitor.startCapture(true));
            var measured = extract(0);
            measured.assertSameAs(reference);
            VfxPerfMonitor.beginFrameBucket();
            VfxPerfMonitor.onFramePost(null);
            var rows = Files.readAllLines(VfxPerfMonitor.saveCapture(dir));
            String[] data = rows.get(1).split(",", -1);
            assertEquals(40, data.length);
            assertTrue(Long.parseLong(data[29]) > 0);
            assertTrue(Long.parseLong(data[28]) >= Long.parseLong(data[29]));
            assertEquals(measured.colors.length / 4, Integer.parseInt(data[30]));
            for (int i = 31; i < 40; i++) assertEquals("0", data[i]);
        } finally {
            VfxPerfMonitor.discardCapture();
            VfxPerfMonitor.setEnabled(false);
            ShaderPackCompat.resetForTest();
        }
    }

    @Test
    void geometryAndVolumeCaptureDoNotChangePlaybackOutput(@TempDir Path dir) throws Exception {
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        VfxPerfMonitor.setEnabled(true);
        try {
            var reference = extract(0);
            assertTrue(VfxPerfMonitor.startCapture(false, true));
            var measured = extract(0);
            measured.assertSameAs(reference);
            VfxPerfMonitor.beginFrameBucket();
            VfxPerfMonitor.onFramePost(null);
            VfxPerfMonitor.beginFrameBucket();
            VfxPerfMonitor.onFramePost(null);
            var rows = Files.readAllLines(VfxPerfMonitor.saveCapture(dir));
            String[] first = rows.get(1).split(",", -1);
            String[] next = rows.get(2).split(",", -1);
            assertEquals(55, first.length);
            assertTrue(Long.parseLong(first[48]) >= Long.parseLong(first[28]));
            assertTrue(Long.parseLong(first[28]) > 0, "Volume extraction still runs the nested measurement");
            assertEquals("1", first[52], "One input volume for this playback");
            assertTrue(Long.parseLong(first[9]) >= Long.parseLong(first[48]));
            for (int i = 40; i < 55; i++) assertEquals("0", next[i], "Geometry must not leak to the next frame");
        } finally {
            VfxPerfMonitor.discardCapture();
            VfxPerfMonitor.setEnabled(false);
            ShaderPackCompat.resetForTest();
        }
    }

    private static Vertices extract(double shift) {
        var pb = playback(shift);
        for (int i = 0; i < 4; i++) assertTrue(pb.tick(null));
        var g = pb.extract(camera(shift), .375F, false, new VfxFrameBudget());
        assertEquals(0, g.raymarchVolumeCount());
        assertEquals(0, g.softVolumeQuadCount());
        return capture(g, false);
    }

    @Test
    void thinTorusReachesVanillaAndOverflowQueuesWithVisibleAlpha() {
        var ring = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:ring","phases":{"show":{"duration":2,"elements":[
                  {"id":"ring","duration":2,"volume":{"shape":"TORUS","radius":2,"height":0.2,
                    "density":1,"slices":5,"grid":3}}
                ]}}}
                """);
        var camera = camera(0);
        var pb = new VfxPlayback(1, Identifier.parse(ring.id()), ring, null, false, -1, false,
                camera.pos.add(0, 0, 8), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        try {
            for (int i = 0; i < 4; i++) assertTrue(pb.tick(null));
            var geometry = pb.extract(camera, .5f, false, new VfxFrameBudget());
            assertEquals(0, geometry.raymarchVolumeCount());
            assertTrue(Arrays.stream(capture(geometry, false).colors).anyMatch(c -> (c >>> 24) != 0));
        } finally {
            ShaderPackCompat.resetForTest();
        }

        var session = SkillSession.create(ring);
        session.start();
        session.tick(.2);
        var spec = session.currentSnapshot().volumes().spec(0);
        int gpu = VfxFrameBudget.MAX_RAYMARCH_VOLUMES;
        var volumes = new VolumeBuffer(gpu + 1);
        for (int i = 0; i <= gpu; i++) {
            volumes.add(i, 1, spec, camera.pos.x, camera.pos.y, camera.pos.z + 8, 1, 1, 1, null, 0, .2, .1);
        }
        var g = pb.geometry();
        for (boolean soft : new boolean[]{false, true}) {
            g.begin(camera, new VfxFrameBudget());
            pb.submitVolumes(camera, volumes, true, soft);
            assertEquals(gpu, g.raymarchVolumeCount());
            var vertices = capture(g, soft);
            assertTrue(vertices.colors.length <= 5 * 4 * 4, "Only the unadmitted suffix is sliced");
            assertTrue(Arrays.stream(vertices.colors).anyMatch(c -> (c >>> 24) != 0));
        }
    }

    @Test
    void overflowAndFullSlicesShareOneCameraOriginAcrossVanillaAndSoftQueues() {
        var pb = playback(0);
        var session = SkillSession.create(SMOKE);
        session.start();
        session.tick(.2);
        var spec = session.currentSnapshot().volumes().spec(0);
        double[] basis = {1,0,0, 0,1,0, 0,0,1};
        for (boolean overflow : new boolean[]{true, false}) {
            int gpuCount = overflow ? VfxFrameBudget.MAX_RAYMARCH_VOLUMES : 0;
            var volumes = new VolumeBuffer(gpuCount + 1);
            Vertices reference = null;
            for (double shift : new double[]{0, -20_000_000, 29_000_000}) {
                var camera = camera(shift);
                volumes.clear();
                for (int i = 0; i <= gpuCount; i++) {
                    volumes.add(i, 1, spec, shift + .5, 64.25, 4.875 - shift,
                            .75, 1.25, .875, basis, 0, .2, .1);
                }
                for (boolean soft : new boolean[]{true, false}) {
                    var g = pb.geometry();
                    g.begin(camera, new VfxFrameBudget());
                    pb.submitVolumes(camera, volumes, overflow, soft);
                    assertEquals(gpuCount, g.raymarchVolumeCount());
                    assertTrue(g.hasDynamicLight());
                    assertEquals(shift + .5, g.dynLightX());
                    assertEquals(4.875 - shift, g.dynLightZ());
                    var actual = capture(g, soft);
                    if (reference == null) reference = actual;
                    else reference.assertSameAs(actual);
                }
            }
        }
    }

    @Test
    void volumeAndLightPoolAreIndependentDuringPlayback() {
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
        var pb = playback(0);
        try {
            for (int i = 0; i < 4; i++) assertTrue(pb.tick(null));
            VfxRenderToggle.VOLUME.setEnabled(false);
            var hidden = pb.extract(camera(0), .5F, false, new VfxFrameBudget());
            assertFalse(hidden.hasGeometry());
            assertFalse(hidden.hasDynamicLight());
            assertFalse(pb.hasCpuVolumeBuffersAllocated());

            VfxRenderToggle.VOLUME.setEnabled(true);
            VfxRenderToggle.LIGHT_POOL.setEnabled(false);
            var smoke = pb.extract(camera(0), .5F, false, new VfxFrameBudget());
            assertTrue(smoke.batchVertexCount() > 0);
            assertFalse(smoke.hasDynamicLight());
            VfxRenderToggle.LIGHT_POOL.setEnabled(true);
            assertTrue(pb.extract(camera(0), .5F, false, new VfxFrameBudget()).hasDynamicLight());

            VfxRenderToggle.VOLUME.setEnabled(false);
            assertFalse(pb.extract(camera(0), .5F, false, new VfxFrameBudget()).hasGeometry());
        } finally {
            VfxRenderToggle.VOLUME.setEnabled(true);
            VfxRenderToggle.LIGHT_POOL.setEnabled(true);
            ShaderPackCompat.resetForTest();
        }
    }

    @Test
    void minimalModeMasksForcedGpuAndPreservesIndividualPreferences() {
        ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_GPU);
        VfxRenderToggle.LIGHT_POOL.setEnabled(false);
        try {
            VfxRenderToggle.MINIMAL.setEnabled(true);
            assertFalse(ShaderPackCompat.useCustomGpuPipelines());
            assertFalse(VfxRenderToggle.LIGHT_POOL.active());
            assertFalse(VfxRenderToggle.VOLUME.active());
            var pb = playback(0);
            for (int i = 0; i < 4; i++) assertTrue(pb.tick(null));
            var g = pb.extract(camera(0), .5F, false, new VfxFrameBudget());
            assertFalse(g.hasGeometry());
            assertFalse(pb.hasCpuVolumeBuffersAllocated());
            VfxRenderToggle.MINIMAL.setEnabled(false);
            assertTrue(ShaderPackCompat.useCustomGpuPipelines());
            assertTrue(VfxRenderToggle.VOLUME.active());
            assertFalse(VfxRenderToggle.LIGHT_POOL.active());
        } finally {
            VfxRenderToggle.MINIMAL.setEnabled(false);
            VfxRenderToggle.LIGHT_POOL.setEnabled(true);
            ShaderPackCompat.resetForTest();
        }
    }

    private static VfxPlayback playback(double shift) {
        return new VfxPlayback(1, Identifier.parse(SMOKE.id()), SMOKE, null, false, -1, false,
                new Vec3(shift + .5, 64.25, 4.875 - shift), VfxPlayback.Placement.fromYawPitch(31, -18), Map.of());
    }

    private static CameraRenderState camera(double shift) {
        var camera = new CameraRenderState();
        camera.pos = new Vec3(shift + .125, 63.75, .375 - shift);
        camera.orientation = new Quaternionf();
        return camera;
    }

    private static Vertices capture(VfxGeometry g, boolean soft) {
        int count = soft ? 4 * g.softVolumeQuadCount() : g.batchVertexCount();
        assertTrue(count > 0);
        if (soft) return new Vertices(Arrays.copyOf(g.softVolumePositions(), count * 3),
                Arrays.copyOf(g.softVolumeColors(), count));
        var vertices = new Vertices(new float[count * 3], new int[count]);
        g.batch(null).render(new PoseStack().last(), new VertexConsumer() {
            int index;
            @Override public VertexConsumer addVertex(float x, float y, float z) {
                vertices.xyz[index++] = x;
                vertices.xyz[index++] = y;
                vertices.xyz[index++] = z;
                return this;
            }
            @Override public VertexConsumer setColor(int color) { vertices.colors[index / 3 - 1] = color; return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        return vertices;
    }

    private record Vertices(float[] xyz, int[] colors) {
        void assertSameAs(Vertices actual) {
            assertArrayEquals(colors, actual.colors);
            assertArrayEquals(xyz, actual.xyz, 2e-6F);
        }
    }
}
