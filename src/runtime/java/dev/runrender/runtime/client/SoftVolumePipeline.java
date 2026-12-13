package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * Depth-aware Soft Particles pass for {@code VolumeSmoke} quads.
 * <p>
 * Copies the main depth buffer once per frame only when soft-volume quads exist, then fades
 * smoke alpha smoothly as fragments approach solid world geometry ({@code SOFT_FADE_RANGE = 0.85} blocks).
 * Automatically bypassed in favor of vanilla {@link VfxGeometry.QuadBatch} whenever
 * {@link ShaderPackCompat#useCustomGpuPipelines()} is false (Iris / shader pack or {@code /vdf shaders vanilla}).
 */
final class SoftVolumePipeline {
    static final double DEFAULT_SOFT_FADE_RANGE = 0.85;

    private static final Identifier SOFT_VOLUME_SHADER =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "core/soft_volume");
    static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/soft_volume"))
            .withVertexShader(SOFT_VOLUME_SHADER)
            .withFragmentShader(SOFT_VOLUME_SHADER)
            .withSampler("Sampler0")
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
            .build();

    private static final int INITIAL_QUADS = 512;
    private static final int MAX_QUADS = VfxFrameBudget.MAX_SOFT_QUADS;
    private static final VertexFormat FORMAT = DefaultVertexFormat.POSITION_COLOR;
    private static final int STRIDE = FORMAT.getVertexSize();
    private static final int OFF_POS = FORMAT.getOffset(VertexFormatElement.POSITION);
    private static final int OFF_COL = FORMAT.getOffset(VertexFormatElement.COLOR);

    private static final Vector4f SCRATCH_ONE = new Vector4f(1f, 1f, 1f, 1f);
    private static final Vector3f SCRATCH_ZERO = new Vector3f();
    private static final Matrix4f SCRATCH_IDENTITY = new Matrix4f();

    private static GpuTexture depthSnapshot;
    private static GpuTextureView depthSnapshotView;
    private static int snapshotW, snapshotH;

    private static GpuBuffer vertexBuffer;
    private static GpuBuffer indexBuffer;
    private static ByteBuffer cpuVertices;
    private static int quadCapacity;

    private SoftVolumePipeline() {}

    static void registerPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(PIPELINE);
    }

    /**
     * Returns true when the custom depth-aware soft-volume pipeline should be used instead of the
     * vanilla {@code QuadBatch} fallback.
     */
    static boolean isSoftVolumeAvailable() {
        if (!ShaderPackCompat.useCustomGpuPipelines()) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            return false;
        }
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            return false;
        }
        if (mc == null || mc.level == null) {
            return false;
        }
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null || !mainTarget.useDepth) {
            return false;
        }
        GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride : mainTarget.getColorTextureView();
        GpuTextureView depthTarget = RenderSystem.outputDepthTextureOverride != null
                ? RenderSystem.outputDepthTextureOverride : mainTarget.getDepthTextureView();
        return canRenderTargets(colorTarget == null ? null : colorTarget.texture(),
                depthTarget == null ? null : depthTarget.texture());
    }

    // Extraction must leave volumes in the vanilla batch if this pass would drop them.
    static boolean canRenderTargets(GpuTexture color, GpuTexture depth) {
        if (color == null || depth == null || (depth.usage() & GpuTexture.USAGE_COPY_SRC) == 0) return false;
        int w = depth.getWidth(0);
        int h = depth.getHeight(0);
        return w > 0 && h > 0 && color.getWidth(0) == w && color.getHeight(0) == h;
    }

    static void clear() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && !mc.isSameThread()) {
            mc.execute(SoftVolumePipeline::releaseAllOnRenderThread);
        } else {
            releaseAllOnRenderThread();
        }
    }

    private static void releaseAllOnRenderThread() {
        if (depthSnapshotView != null) {
            depthSnapshotView.close();
            depthSnapshotView = null;
        }
        if (depthSnapshot != null) {
            depthSnapshot.close();
            depthSnapshot = null;
        }
        snapshotW = 0;
        snapshotH = 0;
        if (vertexBuffer != null) {
            vertexBuffer.close();
            vertexBuffer = null;
        }
        if (indexBuffer != null) {
            indexBuffer.close();
            indexBuffer = null;
        }
        if (cpuVertices != null) {
            MemoryUtil.memFree(cpuVertices);
            cpuVertices = null;
        }
        quadCapacity = 0;
    }

    static void renderAll(List<VfxGeometry> geometries, Matrix4fc cameraModelView) {
        if (!ShaderPackCompat.useCustomGpuPipelines() || geometries == null || geometries.isEmpty()) return;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;

        int totalQuads = 0;
        for (int g = 0; g < geometries.size() && totalQuads < MAX_QUADS; g++) {
            totalQuads += geometries.get(g).softVolumeQuadCount();
        }
        if (totalQuads <= 0) return;
        if (totalQuads > MAX_QUADS) totalQuads = MAX_QUADS;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return;
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null || !mainTarget.useDepth) return;

        GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride
                : mainTarget.getColorTextureView();
        GpuTextureView depthTarget = RenderSystem.outputDepthTextureOverride != null
                ? RenderSystem.outputDepthTextureOverride
                : mainTarget.getDepthTextureView();
        if (colorTarget == null || depthTarget == null) return;

        GpuTexture srcColor = colorTarget.texture();
        GpuTexture srcDepth = depthTarget.texture();
        if (!canRenderTargets(srcColor, srcDepth)) return;

        int w = srcDepth.getWidth(0);
        int h = srcDepth.getHeight(0);

        ensureDepthSnapshot(device, srcDepth.getFormat(), w, h);
        GpuBuffer vertices = ensureVertexBuffer(device, totalQuads);

        cpuVertices.clear();
        int writtenQuads = 0;
        for (int g = 0; g < geometries.size() && writtenQuads < quadCapacity; g++) {
            VfxGeometry geom = geometries.get(g);
            int qCount = geom.softVolumeQuadCount();
            if (qCount <= 0) continue;
            float[] pos = geom.softVolumePositions();
            int[] col = geom.softVolumeColors();
            int limit = Math.min(qCount, quadCapacity - writtenQuads);
            for (int q = 0; q < limit; q++) {
                int pBase = q * 12;
                int cBase = q * 4;
                int vBase = writtenQuads * 4;
                writeVert(vBase,     pos[pBase],     pos[pBase + 1],  pos[pBase + 2],  col[cBase]);
                writeVert(vBase + 1, pos[pBase + 3], pos[pBase + 4],  pos[pBase + 5],  col[cBase + 1]);
                writeVert(vBase + 2, pos[pBase + 6], pos[pBase + 7],  pos[pBase + 8],  col[cBase + 2]);
                writeVert(vBase + 3, pos[pBase + 9], pos[pBase + 10], pos[pBase + 11], col[cBase + 3]);
                writtenQuads++;
            }
        }
        if (writtenQuads == 0) return;

        cpuVertices.limit(writtenQuads * 4 * STRIDE).position(0);
        int gpuToken = VfxPerfMonitor.beginGpuPass(VfxPerfMonitor.GPU_PASS_SOFT_VOLUME);
        try {
            var encoder = device.createCommandEncoder();
            encoder.copyTextureToTexture(srcDepth, depthSnapshot, 0, 0, 0, 0, 0, w, h);
            encoder.writeToBuffer(vertices.slice(0, (long) writtenQuads * 4 * STRIDE), cpuVertices);

            GpuBufferSlice transformSlice = RenderSystem.getDynamicUniforms()
                    .writeTransform(cameraModelView, SCRATCH_ONE, SCRATCH_ZERO, SCRATCH_IDENTITY);
            GpuSampler depthSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            try (RenderPass pass = encoder.createRenderPass(
                    () -> "RunRender Soft Volume Smoke",
                    colorTarget, OptionalInt.empty(),
                    depthTarget, OptionalDouble.empty())) {
                ScissorState scissorState = RenderSystem.getScissorStateForRenderTypeDraws();
                if (scissorState.enabled()) {
                    pass.enableScissor(scissorState.x(), scissorState.y(), scissorState.width(), scissorState.height());
                }
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(PIPELINE);
                pass.setUniform("DynamicTransforms", transformSlice);
                pass.bindTexture("Sampler0", depthSnapshotView, depthSampler);
                pass.setVertexBuffer(0, vertices);
                pass.setIndexBuffer(indexBuffer, VertexFormat.IndexType.SHORT);
                pass.drawIndexed(0, 0, writtenQuads * 6, 1);
            }
        } finally {
            VfxPerfMonitor.endGpuPass(gpuToken);
        }
    }

    private static void writeVert(int vertIdx, float x, float y, float z, int argb) {
        int off = vertIdx * STRIDE;
        cpuVertices.putFloat(off + OFF_POS, x);
        cpuVertices.putFloat(off + OFF_POS + 4, y);
        cpuVertices.putFloat(off + OFF_POS + 8, z);

        cpuVertices.put(off + OFF_COL, (byte) ARGB.red(argb));
        cpuVertices.put(off + OFF_COL + 1, (byte) ARGB.green(argb));
        cpuVertices.put(off + OFF_COL + 2, (byte) ARGB.blue(argb));
        cpuVertices.put(off + OFF_COL + 3, (byte) ARGB.alpha(argb));
    }

    /** Pure-JVM mirror of the GLSL depth-fade curve for unit testing. */
    static double computeSoftFadeForTest(double sceneDepth, double fragDepth, double fadeRange) {
        if (fadeRange <= 1e-6) return sceneDepth > fragDepth ? 1.0 : 0.0;
        double diff = sceneDepth - fragDepth;
        if (diff <= 0.0) return 0.0;
        double t = Math.clamp(diff / fadeRange, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static void ensureDepthSnapshot(GpuDevice device, TextureFormat format, int w, int h) {
        if (depthSnapshot != null && snapshotW == w && snapshotH == h && depthSnapshot.getFormat() == format) {
            return;
        }
        if (depthSnapshotView != null) {
            depthSnapshotView.close();
            depthSnapshotView = null;
        }
        if (depthSnapshot != null) {
            depthSnapshot.close();
            depthSnapshot = null;
        }
        depthSnapshot = device.createTexture(
                () -> "runrender_soft_volume_depth",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                format, w, h, 1, 1);
        depthSnapshotView = device.createTextureView(depthSnapshot);
        snapshotW = w;
        snapshotH = h;
    }

    private static GpuBuffer ensureVertexBuffer(GpuDevice device, int neededQuads) {
        int required = Math.clamp(neededQuads, INITIAL_QUADS, MAX_QUADS);
        if (required <= quadCapacity && vertexBuffer != null && indexBuffer != null) {
            return vertexBuffer;
        }
        int newCap = Integer.highestOneBit(required - 1) << 1;
        if (newCap > MAX_QUADS) newCap = MAX_QUADS;
        if (vertexBuffer != null) vertexBuffer.close();
        if (indexBuffer != null) indexBuffer.close();
        if (cpuVertices != null) MemoryUtil.memFree(cpuVertices);

        quadCapacity = newCap;
        cpuVertices = MemoryUtil.memAlloc(newCap * 4 * STRIDE);
        vertexBuffer = device.createBuffer(() -> "runrender_soft_volume_vbo",
                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, (long) newCap * 4 * STRIDE);

        ByteBuffer idxBuf = MemoryUtil.memAlloc(newCap * 6 * 2);
        try {
            for (int q = 0; q < newCap; q++) {
                int v = q * 4;
                idxBuf.putShort((short) v);
                idxBuf.putShort((short) (v + 1));
                idxBuf.putShort((short) (v + 2));
                idxBuf.putShort((short) v);
                idxBuf.putShort((short) (v + 2));
                idxBuf.putShort((short) (v + 3));
            }
            idxBuf.flip();
            indexBuffer = device.createBuffer(() -> "runrender_soft_volume_ibo",
                    GpuBuffer.USAGE_INDEX, idxBuf);
        } finally {
            MemoryUtil.memFree(idxBuf);
        }
        return vertexBuffer;
    }
}
