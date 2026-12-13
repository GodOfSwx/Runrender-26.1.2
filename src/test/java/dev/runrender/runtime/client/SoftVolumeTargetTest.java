package dev.runrender.runtime.client;

import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.Curve;
import dev.runrender.model.VisualSpec.VolumeSmoke;
import dev.runrender.presentation.VolumeBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SoftVolumeTargetTest {
    private static final double[] BASIS = {1,0,0, 0,1,0, 0,0,1};

    @Test
    void extractionRequiresSameColorAndDepthSizeAndCopyableDepth() {
        var color = color(1920, 1080);
        var same = depth(1920, 1080, GpuTexture.USAGE_COPY_SRC);
        assertTrue(SoftVolumePipeline.canRenderTargets(color, same));
        assertFalse(SoftVolumePipeline.canRenderTargets(color, depth(960, 1080, GpuTexture.USAGE_COPY_SRC)));
        assertFalse(SoftVolumePipeline.canRenderTargets(color, depth(1920, 540, GpuTexture.USAGE_COPY_SRC)));
        assertFalse(SoftVolumePipeline.canRenderTargets(color, depth(1920, 1080, GpuTexture.USAGE_TEXTURE_BINDING)));
        assertFalse(SoftVolumePipeline.canRenderTargets(null, same));
        assertFalse(SoftVolumePipeline.canRenderTargets(color, null));
    }

    @Test
    void mismatchedTargetsSendSmokeToVanillaInsteadOfAnUnusableSoftQueue() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:smoke_fallback","phases":{"live":{"duration":1,
                  "elements":[{"id":"a","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var pb = new VfxPlayback(1L, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        var vol = new VolumeSmoke(VolumeSmoke.Shape.SPHERE, 2, 3, 1.5, 0.9, 0.5, 0.2, 12, 9,
                dev.runrender.model.Vec3.ZERO, 0.3, Curve.ONE, Curve.ONE,
                dev.runrender.model.Vec3.ONE, dev.runrender.model.Vec3.ONE);
        var volumes = new VolumeBuffer(1);
        volumes.add(0, 1, vol, 0, 0, 10, 1, 1, 1, BASIS, 0, 0.5, 0.4);

        var g = pb.geometry();
        var color = color(1920, 1080);
        g.begin(camera, new VfxFrameBudget());
        pb.submitVolumes(camera, volumes, false,
                SoftVolumePipeline.canRenderTargets(color, depth(1920, 1080, GpuTexture.USAGE_COPY_SRC)));
        int softQuads = g.softVolumeQuadCount();
        assertTrue(softQuads > 0);
        assertEquals(0, g.batchVertexCount());

        g.begin(camera, new VfxFrameBudget());
        pb.submitVolumes(camera, volumes, false,
                SoftVolumePipeline.canRenderTargets(color, depth(960, 540, GpuTexture.USAGE_COPY_SRC)));
        assertEquals(0, g.softVolumeQuadCount());
        assertEquals(softQuads * 4, g.batchVertexCount());
    }

    private static GpuTexture color(int w, int h) {
        return new TestTexture(w, h, TextureFormat.RGBA8, GpuTexture.USAGE_RENDER_ATTACHMENT);
    }

    private static GpuTexture depth(int w, int h, int usage) {
        return new TestTexture(w, h, TextureFormat.DEPTH32, usage | GpuTexture.USAGE_RENDER_ATTACHMENT);
    }

    private static final class TestTexture extends GpuTexture {
        TestTexture(int w, int h, TextureFormat format, int usage) {
            super(usage, "headless attachment metadata", format, w, h, 1, 1);
        }

        @Override public void close() {}
        @Override public boolean isClosed() { return false; }
    }
}
