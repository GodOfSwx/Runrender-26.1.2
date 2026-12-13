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

    private static Vertices extract(double shift) {
        var pb = playback(shift);
        for (int i = 0; i < 4; i++) assertTrue(pb.tick(null));
        var g = pb.extract(camera(shift), .375F, false, new VfxFrameBudget());
        assertEquals(0, g.raymarchVolumeCount());
        assertEquals(0, g.softVolumeQuadCount());
        return capture(g, false);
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
