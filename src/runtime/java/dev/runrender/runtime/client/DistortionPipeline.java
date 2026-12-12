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
 * Screen-space refractive shockwave pass natively using Blaze3D framebuffer snapshots
 * and optical projective displacement, with zero steady-state heap allocations.
 */
final class DistortionPipeline {
    private static final Identifier DISTORTION_SHADER = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "core/distortion");
    static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/distortion_wave"))
            .withVertexShader(DISTORTION_SHADER)
            .withFragmentShader(DISTORTION_SHADER)
            .withSampler("Sampler0")
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
            .withVertexFormat(DefaultVertexFormat.ENTITY, VertexFormat.Mode.TRIANGLES)
            .build();

    private static final int INITIAL_QUADS = 512;
    private static final int MAX_QUADS = VfxFrameBudget.MAX_DISTORTION_QUADS;
    private static final VertexFormat FORMAT = DefaultVertexFormat.ENTITY;
    private static final int STRIDE = FORMAT.getVertexSize();
    private static final int OFF_POS = FORMAT.getOffset(VertexFormatElement.POSITION);
    private static final int OFF_COL = FORMAT.getOffset(VertexFormatElement.COLOR);
    private static final int OFF_UV0 = FORMAT.getOffset(VertexFormatElement.UV0);
    private static final int OFF_UV1 = FORMAT.getOffset(VertexFormatElement.UV1);
    private static final int OFF_UV2 = FORMAT.getOffset(VertexFormatElement.UV2);
    private static final int OFF_NORM = FORMAT.getOffset(VertexFormatElement.NORMAL);

    private static final Vector4f SCRATCH_ONE = new Vector4f(1f, 1f, 1f, 1f);
    private static final Vector3f SCRATCH_ZERO = new Vector3f();
    private static final Matrix4f SCRATCH_IDENTITY = new Matrix4f();

    private static GpuTexture snapshotTexture;
    private static GpuTextureView snapshotView;
    private static int snapshotW, snapshotH;

    private static GpuBuffer vertexBuffer;
    private static GpuBuffer indexBuffer;
    private static ByteBuffer cpuVertices;
    private static int quadCapacity;

    private DistortionPipeline() {}

    static void registerPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(PIPELINE);
    }

    static void clear() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && !mc.isSameThread()) {
            mc.execute(DistortionPipeline::releaseAllOnRenderThread);
        } else {
            releaseAllOnRenderThread();
        }
    }

    private static void releaseAllOnRenderThread() {
        if (snapshotView != null) {
            snapshotView.close();
            snapshotView = null;
        }
        if (snapshotTexture != null) {
            snapshotTexture.close();
            snapshotTexture = null;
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

    static boolean isAvailable() {
        if (!ShaderPackCompat.useCustomGpuPipelines() || RenderSystem.tryGetDevice() == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return false;
        RenderTarget target = mc.getMainRenderTarget();
        if (target == null) return false;
        GpuTextureView color = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
        return color != null && canCopyColor(color.texture());
    }

    private static boolean canCopyColor(GpuTexture texture) {
        return texture != null && (texture.usage() & GpuTexture.USAGE_COPY_SRC) != 0
                && texture.getWidth(0) > 0 && texture.getHeight(0) > 0;
    }

    static void renderAll(List<VfxGeometry> geometries, Matrix4fc cameraModelView) {
        if (!ShaderPackCompat.useCustomGpuPipelines() || geometries == null || geometries.isEmpty()) return;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;

        int totalQuads = 0;
        for (int g = 0; g < geometries.size() && totalQuads < MAX_QUADS; g++) {
            VfxGeometry geom = geometries.get(g);
            int c = geom.distortionDrawCount();
            for (int i = 0; i < c && totalQuads < MAX_QUADS; i++) {
                totalQuads += Math.clamp(geom.distortionDraw(i).facets, 8, 64) * 2;
            }
        }
        if (totalQuads == 0) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return;
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null) return;
        GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride
                : mainTarget.getColorTextureView();
        GpuTextureView depthTarget = mainTarget.useDepth
                ? (RenderSystem.outputDepthTextureOverride != null ? RenderSystem.outputDepthTextureOverride : mainTarget.getDepthTextureView())
                : null;
        if (colorTarget == null) return;

        GpuTexture srcTexture = colorTarget.texture();
        if (!canCopyColor(srcTexture)) return;

        int w = srcTexture.getWidth(0);
        int h = srcTexture.getHeight(0);
        if (depthTarget != null && depthTarget.texture() != null
                && (depthTarget.texture().getWidth(0) != w || depthTarget.texture().getHeight(0) != h)) {
            depthTarget = null;
        }

        ensureSnapshot(device, srcTexture.getFormat(), w, h);
        GpuBuffer vertices = ensureVertexBuffer(device, totalQuads);

        // Extract camera right & up from cameraModelView in case a wave requests cameraFacing
        double camRx = cameraModelView.m00(), camRy = cameraModelView.m10(), camRz = cameraModelView.m20();
        double camUx = cameraModelView.m01(), camUy = cameraModelView.m11(), camUz = cameraModelView.m21();

        cpuVertices.clear();
        int writtenQuads = 0;
        for (int g = 0; g < geometries.size(); g++) {
            VfxGeometry geom = geometries.get(g);
            int c = geom.distortionDrawCount();
            for (int i = 0; i < c; i++) {
                writtenQuads = appendWaveQuads(geom.distortionDraw(i), camRx, camRy, camRz, camUx, camUy, camUz, writtenQuads);
            }
        }
        if (writtenQuads == 0) return;

        cpuVertices.limit(writtenQuads * 4 * STRIDE).position(0);
        int gpuToken = VfxPerfMonitor.beginGpuPass(VfxPerfMonitor.GPU_PASS_DISTORTION);
        try {
            var encoder = device.createCommandEncoder();
            encoder.copyTextureToTexture(srcTexture, snapshotTexture, 0, 0, 0, 0, 0, w, h);
            encoder.writeToBuffer(vertices.slice(0, (long) writtenQuads * 4 * STRIDE), cpuVertices);

            GpuBufferSlice transformSlice = RenderSystem.getDynamicUniforms()
                    .writeTransform(cameraModelView, SCRATCH_ONE, SCRATCH_ZERO, SCRATCH_IDENTITY);
            GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

            try (RenderPass pass = encoder.createRenderPass(
                    () -> "RunRender Distortion Shockwaves",
                    colorTarget, OptionalInt.empty(),
                    depthTarget, OptionalDouble.empty())) {
                ScissorState scissorState = RenderSystem.getScissorStateForRenderTypeDraws();
                if (scissorState.enabled()) {
                    pass.enableScissor(scissorState.x(), scissorState.y(), scissorState.width(), scissorState.height());
                }
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(PIPELINE);
                pass.setUniform("DynamicTransforms", transformSlice);
                pass.bindTexture("Sampler0", snapshotView, sampler);
                pass.setVertexBuffer(0, vertices);
                pass.setIndexBuffer(indexBuffer, VertexFormat.IndexType.SHORT);
                pass.drawIndexed(0, 0, writtenQuads * 6, 1);
            }
        } finally {
            VfxPerfMonitor.endGpuPass(gpuToken);
        }
    }

    private static int appendWaveQuads(
            VfxGeometry.DistortionDraw draw,
            double camRx, double camRy, double camRz,
            double camUx, double camUy, double camUz,
            int quadCount
    ) {
        int facets = Math.clamp(draw.facets, 8, 64);
        double uniScale = (Math.abs(draw.sx) + Math.abs(draw.sy) + Math.abs(draw.sz)) / 3.0;
        if (uniScale <= 1e-6 || draw.duration <= 1e-6 || quadCount + facets * 2 > quadCapacity) {
            return quadCount;
        }

        double tau = Math.clamp(draw.age / draw.duration, 0.0, 1.0);
        double rMin = draw.minRadius * uniScale;
        double rMax = draw.maxRadius * uniScale;
        double span = Math.max(0.0, rMax - rMin);
        if (span <= 1e-5) return quadCount;

        double rOuter = rMin + tau * span;
        double baseAlpha = waveAlpha(draw.argb, tau, draw.relX, draw.relY, draw.relZ, rOuter);
        if (baseAlpha <= 1e-3 || draw.strength <= 1e-4) return quadCount;
        double effThick = Math.min(tau * span, draw.thicknessRatio * span);
        double rInner = Math.max(rMin, rOuter - effThick);
        if (rOuter - rInner <= 1e-4) return quadCount;
        double rCrest = rInner + (rOuter - rInner) * 0.56;

        double rx, ry, rz, ux, uy, uz;
        if (draw.cameraFacing) {
            rx = camRx; ry = camRy; rz = camRz;
            ux = camUx; uy = camUy; uz = camUz;
        } else {
            rx = draw.basis[0]; ry = draw.basis[1]; rz = draw.basis[2];
            ux = draw.basis[3]; uy = draw.basis[4]; uz = draw.basis[5];
        }

        byte rByte = (byte) ARGB.red(draw.argb);
        byte gByte = (byte) ARGB.green(draw.argb);
        byte bByte = (byte) ARGB.blue(draw.argb);
        byte aCrest = (byte) Math.clamp(Math.round(baseAlpha * 255.0), 0, 255);
        float dispMag = (float) (draw.strength * baseAlpha);

        for (int i = 0; i < facets; i++) {
            double a0 = (i * Math.TAU) / facets;
            double a1 = ((i + 1) * Math.TAU) / facets;
            double c0 = Math.cos(a0), s0 = Math.sin(a0);
            double c1 = Math.cos(a1), s1 = Math.sin(a1);

            double nx0 = rx * c0 + ux * s0, ny0 = ry * c0 + uy * s0, nz0 = rz * c0 + uz * s0;
            double nx1 = rx * c1 + ux * s1, ny1 = ry * c1 + uy * s1, nz1 = rz * c1 + uz * s1;

            // Band 0: inner edge (0 distortion) -> crest (peak distortion)
            writeQuad(quadCount++,
                    draw.relX + nx0 * rInner, draw.relY + ny0 * rInner, draw.relZ + nz0 * rInner, rByte, gByte, bByte, (byte) 0, 0f, 0f, nx0, ny0, nz0,
                    draw.relX + nx0 * rCrest, draw.relY + ny0 * rCrest, draw.relZ + nz0 * rCrest, rByte, gByte, bByte, aCrest, 1f, dispMag, nx0, ny0, nz0,
                    draw.relX + nx1 * rCrest, draw.relY + ny1 * rCrest, draw.relZ + nz1 * rCrest, rByte, gByte, bByte, aCrest, 1f, dispMag, nx1, ny1, nz1,
                    draw.relX + nx1 * rInner, draw.relY + ny1 * rInner, draw.relZ + nz1 * rInner, rByte, gByte, bByte, (byte) 0, 0f, 0f, nx1, ny1, nz1);

            // Band 1: crest (peak distortion) -> outer edge (0 distortion)
            writeQuad(quadCount++,
                    draw.relX + nx0 * rCrest, draw.relY + ny0 * rCrest, draw.relZ + nz0 * rCrest, rByte, gByte, bByte, aCrest, 1f, dispMag, nx0, ny0, nz0,
                    draw.relX + nx0 * rOuter, draw.relY + ny0 * rOuter, draw.relZ + nz0 * rOuter, rByte, gByte, bByte, (byte) 0, 0f, 0f, nx0, ny0, nz0,
                    draw.relX + nx1 * rOuter, draw.relY + ny1 * rOuter, draw.relZ + nz1 * rOuter, rByte, gByte, bByte, (byte) 0, 0f, 0f, nx1, ny1, nz1,
                    draw.relX + nx1 * rCrest, draw.relY + ny1 * rCrest, draw.relZ + nz1 * rCrest, rByte, gByte, bByte, aCrest, 1f, dispMag, nx1, ny1, nz1);
        }
        return quadCount;
    }

    private static void writeQuad(
            int quadIndex,
            double x0, double y0, double z0, byte r0, byte g0, byte b0, byte a0, float u0, float v0, double nx0, double ny0, double nz0,
            double x1, double y1, double z1, byte r1, byte g1, byte b1, byte a1, float u1, float v1, double nx1, double ny1, double nz1,
            double x2, double y2, double z2, byte r2, byte g2, byte b2, byte a2, float u2, float v2, double nx2, double ny2, double nz2,
            double x3, double y3, double z3, byte r3, byte g3, byte b3, byte a3, float u3, float v3, double nx3, double ny3, double nz3
    ) {
        int baseVert = quadIndex * 4;
        writeVert(baseVert,     x0, y0, z0, r0, g0, b0, a0, u0, v0, nx0, ny0, nz0);
        writeVert(baseVert + 1, x1, y1, z1, r1, g1, b1, a1, u1, v1, nx1, ny1, nz1);
        writeVert(baseVert + 2, x2, y2, z2, r2, g2, b2, a2, u2, v2, nx2, ny2, nz2);
        writeVert(baseVert + 3, x3, y3, z3, r3, g3, b3, a3, u3, v3, nx3, ny3, nz3);
    }

    private static void writeVert(
            int vertIdx,
            double x, double y, double z,
            byte r, byte g, byte b, byte a,
            float u0, float v0,
            double nx, double ny, double nz
    ) {
        int off = vertIdx * STRIDE;
        cpuVertices.putFloat(off + OFF_POS, (float) x);
        cpuVertices.putFloat(off + OFF_POS + 4, (float) y);
        cpuVertices.putFloat(off + OFF_POS + 8, (float) z);

        cpuVertices.put(off + OFF_COL, r);
        cpuVertices.put(off + OFF_COL + 1, g);
        cpuVertices.put(off + OFF_COL + 2, b);
        cpuVertices.put(off + OFF_COL + 3, a);

        cpuVertices.putFloat(off + OFF_UV0, u0);
        cpuVertices.putFloat(off + OFF_UV0 + 4, v0);

        cpuVertices.putShort(off + OFF_UV1, (short) 0);
        cpuVertices.putShort(off + OFF_UV1 + 2, (short) 10);

        cpuVertices.putShort(off + OFF_UV2, (short) 0xF0);
        cpuVertices.putShort(off + OFF_UV2 + 2, (short) 0xF0);

        cpuVertices.put(off + OFF_NORM, packNormalByte((float) nx));
        cpuVertices.put(off + OFF_NORM + 1, packNormalByte((float) ny));
        cpuVertices.put(off + OFF_NORM + 2, packNormalByte((float) nz));
    }

    private static byte packNormalByte(float n) {
        return (byte) Math.clamp(Math.round(n * 127.0f), -127, 127);
    }

    static boolean isVisibleWave(int argb, double x, double y, double z,
                                 double sx, double sy, double sz, double minRadius, double maxRadius,
                                 double thickness, double strength, double age, double duration) {
        if (ARGB.alpha(argb) == 0 || duration <= 1e-6 || strength <= 1e-4) return false;
        double scale = (Math.abs(sx) + Math.abs(sy) + Math.abs(sz)) / 3.0;
        double span = maxRadius * scale - minRadius * scale;
        if (scale <= 1e-6 || span <= 1e-5) return false;
        double tau = Math.clamp(age / duration, 0.0, 1.0);
        if (Math.min(tau * span, thickness * span) <= 1e-4) return false;
        return waveAlpha(argb, tau, x, y, z, minRadius * scale + tau * span) > 1e-3;
    }

    private static double waveAlpha(int argb, double tau, double x, double y, double z, double outer) {
        double env = smooth(0.0, 0.08, tau) * (1.0 - smooth(0.55, 1.0, tau));
        return (ARGB.alpha(argb) / 255.0) * env * cameraProximityAttenuation(x, y, z, outer);
    }

    /** Attenuates distortion near the camera so close shockwaves do not snap/warp view direction. */
    static double cameraProximityAttenuation(double relX, double relY, double relZ) {
        return cameraProximityAttenuation(relX, relY, relZ, 0.0);
    }

    /** Attenuates distortion using both wave center and expanding ring clearance from the camera near plane. */
    static double cameraProximityAttenuation(double relX, double relY, double relZ, double ringOuterRadius) {
        double dist = Math.hypot(Math.hypot(relX, relY), relZ);
        double centerAtten = smooth(0.45, 2.75, dist);
        if (ringOuterRadius <= 0.0) {
            return centerAtten;
        }
        double clearance = dist - ringOuterRadius;
        return Math.min(centerAtten, smooth(0.15, 1.15, clearance));
    }

    private static double smooth(double lo, double hi, double v) {
        if (v <= lo) return 0.0;
        if (v >= hi) return 1.0;
        double t = (v - lo) / (hi - lo);
        return t * t * (3.0 - 2.0 * t);
    }

    private static void ensureSnapshot(GpuDevice device, TextureFormat format, int w, int h) {
        if (snapshotTexture != null && snapshotW == w && snapshotH == h && snapshotTexture.getFormat() == format) {
            return;
        }
        if (snapshotView != null) {
            snapshotView.close();
            snapshotView = null;
        }
        if (snapshotTexture != null) {
            snapshotTexture.close();
            snapshotTexture = null;
        }
        snapshotTexture = device.createTexture(
                () -> "runrender_distortion_snapshot",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                format, w, h, 1, 1);
        snapshotView = device.createTextureView(snapshotTexture);
        snapshotW = w;
        snapshotH = h;
    }

    static GpuBuffer ensureVertexBuffer(GpuDevice device, int neededQuads) {
        int required = Math.clamp(neededQuads, INITIAL_QUADS, MAX_QUADS);
        if (required <= quadCapacity && vertexBuffer != null && indexBuffer != null) {
            return vertexBuffer;
        }
        int newCap = Integer.highestOneBit(required - 1) << 1;
        if (vertexBuffer != null) vertexBuffer.close();
        if (indexBuffer != null) indexBuffer.close();
        if (cpuVertices != null) MemoryUtil.memFree(cpuVertices);

        quadCapacity = newCap;
        cpuVertices = MemoryUtil.memAlloc(newCap * 4 * STRIDE);
        vertexBuffer = device.createBuffer(() -> "runrender_distortion_vbo",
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
            indexBuffer = device.createBuffer(() -> "runrender_distortion_ibo",
                    GpuBuffer.USAGE_INDEX, idxBuf);
        } finally {
            MemoryUtil.memFree(idxBuf);
        }
        return vertexBuffer;
    }
}
