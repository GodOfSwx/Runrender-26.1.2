package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.UniformType;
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
import dev.runrender.model.VisualSpec;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * True per-pixel GPU 3D volumetric ray-marching pass for {@code VolumeSmoke}.
 * <p>
 * Renders an inward-facing (back-face) unit bounding cube per active volume with
 * {@link CompareOp#ALWAYS_PASS} and clips rays against a frame depth snapshot in the fragment shader,
 * giving zero camera-rotation, zero 45-degree slice popping, seamless interior walk-through, and
 * native per-pixel Soft Particles against terrain, stairs, and mobs.
 * Automatically bypassed in favor of CPU {@link dev.runrender.presentation.VolumeSlicer} whenever
 * {@link ShaderPackCompat#useCustomGpuPipelines()} is false (Iris / shader pack or {@code /vdf shaders vanilla}).
 */
final class VolumeRaymarchPipeline {
    private static final Identifier RAYMARCH_SHADER =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "core/volume_raymarch");
    private static final Identifier COMPOSITE_SHADER =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "core/volume_composite");

    // Half-res pass: writes premultiplied RGBA (WRITE_ALL) into offscreen w/2 x h/2 texture
    static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/volume_raymarch"))
            .withVertexShader(RAYMARCH_SHADER)
            .withFragmentShader(RAYMARCH_SHADER)
            .withSampler("Sampler0")
            .withSampler("Sampler1")
            .withUniform("VolumeParams", UniformType.UNIFORM_BUFFER)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
            .withCull(true)
            .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.TRIANGLES)
            .build();

    // Full-res pass (used when volume covers < 20-28% of screen): renders crisp directly onto main RGB target
    static final RenderPipeline PIPELINE_FULL_RES = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/volume_raymarch_fullres"))
            .withVertexShader(RAYMARCH_SHADER)
            .withFragmentShader(RAYMARCH_SHADER)
            .withSampler("Sampler0")
            .withSampler("Sampler1")
            .withUniform("VolumeParams", UniformType.UNIFORM_BUFFER)
            .withColorTargetState(new ColorTargetState(
                    Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), ColorTargetState.WRITE_COLOR))
            .withCull(true)
            .withVertexFormat(DefaultVertexFormat.POSITION, VertexFormat.Mode.TRIANGLES)
            .build();

    // Depth-aware 4-tap texelFetch bilateral composite (cancels 2x2 IGN stipple without leaking across block edges)
    static final RenderPipeline COMPOSITE_PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/volume_raymarch_composite"))
            .withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
            .withFragmentShader(COMPOSITE_SHADER)
            .withSampler("InSampler")
            .withSampler("DepthSampler")
            .withUniform("Projection", UniformType.UNIFORM_BUFFER)
            .withColorTargetState(new ColorTargetState(
                    Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA), ColorTargetState.WRITE_COLOR))
            .withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
            .build();

    static final double HALF_RES_ENTER_COVERAGE = 0.18;
    static final double HALF_RES_EXIT_COVERAGE = 0.12;

    static final int VOLUME_PARAMS_UBO_SIZE = new Std140SizeCalculator()
            .putMat4f()
            .putMat4f()
            .putVec4()
            .putVec4()
            .putVec4()
            .putVec4()
            .putVec4()
            .get();

    private static final float[] CUBE_VERTICES = {
            -1f, -1f, -1f,
             1f, -1f, -1f,
             1f,  1f, -1f,
            -1f,  1f, -1f,
            -1f, -1f,  1f,
             1f, -1f,  1f,
             1f,  1f,  1f,
            -1f,  1f,  1f
    };

    // Inward-facing CCW triangles so cull=true draws ONLY back faces (works outside AND inside volume)
    private static final short[] CUBE_INDICES = {
            4, 7, 6, 4, 6, 5, // +Z inward (-Z normal)
            0, 1, 2, 0, 2, 3, // -Z inward (+Z normal)
            1, 5, 6, 1, 6, 2, // +X inward (-X normal)
            0, 3, 7, 0, 7, 4, // -X inward (+X normal)
            3, 2, 6, 3, 6, 7, // +Y inward (-Y normal)
            0, 4, 5, 0, 5, 1  // -Y inward (+Y normal)
    };

    private static final Vector4f SCRATCH_ONE = new Vector4f(1f, 1f, 1f, 1f);
    private static final Vector3f SCRATCH_ZERO = new Vector3f();
    private static final Matrix4f SCRATCH_IDENTITY = new Matrix4f();
    private static final Matrix4f SCRATCH_MV = new Matrix4f();

    private static GpuTexture depthSnapshot;
    private static GpuTextureView depthSnapshotView;
    private static int snapshotW, snapshotH;
    private static GpuTexture halfResColor;
    private static GpuTextureView halfResColorView;
    private static int halfW, halfH;
    private static boolean usingHalfRes;
    private static GpuTexture noiseLutTexture;
    private static GpuTextureView noiseLutView;
    private static GpuBuffer cubeVertexBuffer;
    private static GpuBuffer cubeIndexBuffer;
    private static DynamicUniformStorage<VolumeParamsUniform> paramsStorage;

    private static GpuBufferSlice[] transformSlices = new GpuBufferSlice[16];
    private static GpuBufferSlice[] volumeParamSlices = new GpuBufferSlice[16];
    private static VolumeParamsUniform[] paramSlots = createParamSlots(16);
    private static int[] drawOrder = new int[16];
    private static double[] drawDistSq = new double[16];

    private VolumeRaymarchPipeline() {}

    private static VolumeParamsUniform[] createParamSlots(int n) {
        VolumeParamsUniform[] arr = new VolumeParamsUniform[n];
        for (int i = 0; i < n; i++) arr[i] = new VolumeParamsUniform();
        return arr;
    }

    static void registerPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(PIPELINE);
        event.registerPipeline(PIPELINE_FULL_RES);
        event.registerPipeline(COMPOSITE_PIPELINE);
    }

    /** Returns true when GPU per-pixel ray-marching should handle {@code VolumeSmoke} instances. */
    static boolean isRaymarchAvailable() {
        if (!ShaderPackCompat.useCustomGpuPipelines() || RenderSystem.tryGetDevice() == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return false;
        RenderTarget target = mc.getMainRenderTarget();
        if (target == null || !target.useDepth) return false;
        GpuTextureView color = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
        GpuTextureView depth = RenderSystem.outputDepthTextureOverride != null
                ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView();
        return color != null && depth != null && canRaymarch(color.texture(), depth.texture());
    }

    static boolean canSampleDepth(int usage) {
        return (usage & (GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC)) != 0;
    }

    private static boolean canRaymarch(GpuTexture color, GpuTexture depth) {
        if (color == null || depth == null || !canSampleDepth(depth.usage())) return false;
        int w = depth.getWidth(0), h = depth.getHeight(0);
        return w > 0 && h > 0 && color.getWidth(0) == w && color.getHeight(0) == h;
    }

    static void clear() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && !mc.isSameThread()) {
            mc.execute(VolumeRaymarchPipeline::releaseAllOnRenderThread);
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
        if (halfResColorView != null) {
            halfResColorView.close();
            halfResColorView = null;
        }
        if (halfResColor != null) {
            halfResColor.close();
            halfResColor = null;
        }
        halfW = 0;
        halfH = 0;
        usingHalfRes = false;
        if (noiseLutView != null) {
            noiseLutView.close();
            noiseLutView = null;
        }
        if (noiseLutTexture != null) {
            noiseLutTexture.close();
            noiseLutTexture = null;
        }
        if (cubeVertexBuffer != null) {
            cubeVertexBuffer.close();
            cubeVertexBuffer = null;
        }
        if (cubeIndexBuffer != null) {
            cubeIndexBuffer.close();
            cubeIndexBuffer = null;
        }
        if (paramsStorage != null) {
            paramsStorage.close();
            paramsStorage = null;
        }
        Arrays.fill(transformSlices, null);
        Arrays.fill(volumeParamSlices, null);
    }

    static void renderAll(List<VfxGeometry> geometries, Matrix4fc cameraModelView) {
        if (!ShaderPackCompat.useCustomGpuPipelines() || geometries == null || geometries.isEmpty()) return;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;

        int totalDraws = 0;
        for (int g = 0; g < geometries.size(); g++) {
            totalDraws += geometries.get(g).raymarchVolumeCount();
        }
        if (totalDraws == 0) return;
        long profileStart = VfxPerfMonitor.beginVolumeSample();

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
        if (!canRaymarch(srcColor, srcDepth)) return;
        boolean directDepthBind = (srcDepth.usage() & GpuTexture.USAGE_TEXTURE_BINDING) != 0;
        int w = srcDepth.getWidth(0);
        int h = srcDepth.getHeight(0);

        if (!directDepthBind) {
            ensureDepthSnapshot(device, srcDepth.getFormat(), w, h);
        }
        ensureNoiseLut(device);
        ensureCubeBuffers(device);
        ensureScratchCapacity(totalDraws);
        if (paramsStorage == null) {
            paramsStorage = new DynamicUniformStorage<>("RunRender Volume Raymarch Params", VOLUME_PARAMS_UBO_SIZE, 16);
        }

        // First pass: populate uniform slots & sum screen coverage across all active volumes
        int idx = 0;
        double totalCoverage = 0.0;
        for (int g = 0; g < geometries.size(); g++) {
            VfxGeometry geom = geometries.get(g);
            int count = geom.raymarchVolumeCount();
            for (int i = 0; i < count; i++) {
                VfxGeometry.RaymarchVolumeDraw draw = geom.raymarchVolumeDraw(i);
                VolumeParamsUniform up = paramSlots[idx];
                if (!up.setFromDraw(draw)) continue;

                totalCoverage = Math.min(1.0, totalCoverage + up.screenAreaCoverage);
                drawOrder[idx] = idx;
                drawDistSq[idx] = (double) draw.relX * draw.relX
                        + (double) draw.relY * draw.relY
                        + (double) draw.relZ * draw.relZ;
                idx++;
            }
        }
        if (idx == 0) return;

        usingHalfRes = updateHalfResHysteresis(usingHalfRes, totalCoverage);
        if (usingHalfRes) {
            ensureHalfResTarget(device, Math.max(1, w / 2), Math.max(1, h / 2));
        }

        var dynamicUniforms = RenderSystem.getDynamicUniforms();
        boolean wroteUniforms = false;
        int gpuToken = -1;
        long encodeStart = 0L, encodeEnd = 0L, copyNs = 0L, compositeNs = 0L;
        try {
            for (int i = 0; i < idx; i++) {
                VolumeParamsUniform up = paramSlots[i];
                up.finalizeStepsForMode(usingHalfRes);
                volumeParamSlices[i] = paramsStorage.writeUniform(up);
                wroteUniforms = true;

                SCRATCH_MV.set(cameraModelView).mul(up.localToCamRel);
                transformSlices[i] = dynamicUniforms.writeTransform(
                        SCRATCH_MV, SCRATCH_ONE, SCRATCH_ZERO, SCRATCH_IDENTITY);
            }

            // Sort multiple volume boxes far-to-near (zero-alloc insertion sort)
            for (int i = 1; i < idx; i++) {
                int ord = drawOrder[i];
                double d2 = drawDistSq[i];
                int j = i - 1;
                while (j >= 0 && drawDistSq[j] < d2) {
                    drawOrder[j + 1] = drawOrder[j];
                    drawDistSq[j + 1] = drawDistSq[j];
                    j--;
                }
                drawOrder[j + 1] = ord;
                drawDistSq[j + 1] = d2;
            }

            gpuToken = VfxPerfMonitor.beginGpuPass(VfxPerfMonitor.GPU_PASS_RAYMARCH);
            if (profileStart != 0L) encodeStart = System.nanoTime();
            var encoder = device.createCommandEncoder();
            GpuTextureView boundDepthView;
            if (directDepthBind) {
                // All 3 passes use color-only FBOs (no depth attachment), so scene depth binds directly with 0 blit!
                boundDepthView = depthTarget;
            } else {
                long copyStart = profileStart != 0L ? System.nanoTime() : 0L;
                encoder.copyTextureToTexture(srcDepth, depthSnapshot, 0, 0, 0, 0, 0, w, h);
                if (copyStart != 0L) copyNs = System.nanoTime() - copyStart;
                boundDepthView = depthSnapshotView;
            }
            GpuSampler nearestClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            GpuSampler noiseSampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
            ScissorState scissorState = RenderSystem.getScissorStateForRenderTypeDraws();

            if (!usingHalfRes) {
                // Full-Res path (volume is distant / small on screen): razor-sharp directly onto main target
                try (RenderPass pass = encoder.createRenderPass(
                        () -> "RunRender GPU 3D Volume Raymarch (Full-Res)",
                        colorTarget, OptionalInt.empty())) {
                    if (scissorState.enabled()) {
                        pass.enableScissor(scissorState.x(), scissorState.y(), scissorState.width(), scissorState.height());
                    }
                    RenderSystem.bindDefaultUniforms(pass);
                    pass.setPipeline(PIPELINE_FULL_RES);
                    pass.bindTexture("Sampler0", boundDepthView, nearestClamp);
                    pass.bindTexture("Sampler1", noiseLutView, noiseSampler);
                    pass.setVertexBuffer(0, cubeVertexBuffer);
                    pass.setIndexBuffer(cubeIndexBuffer, VertexFormat.IndexType.SHORT);

                    for (int i = 0; i < idx; i++) {
                        int slot = drawOrder[i];
                        pass.setUniform("DynamicTransforms", transformSlices[slot]);
                        pass.setUniform("VolumeParams", volumeParamSlices[slot]);
                        pass.drawIndexed(0, 0, CUBE_INDICES.length, 1);
                    }
                }
            } else {
                // Pass 1: Half-Res (w/2 x h/2 = 4x fewer pixels) premultiplied RGBA into offscreen buffer
                try (RenderPass pass = encoder.createRenderPass(
                        () -> "RunRender GPU 3D Volume Raymarch (Half-Res)",
                        halfResColorView, OptionalInt.of(0))) {
                    if (scissorState.enabled()) {
                        pass.enableScissor(
                                scissorState.x() / 2,
                                scissorState.y() / 2,
                                Math.max(1, (scissorState.width() + 1) / 2),
                                Math.max(1, (scissorState.height() + 1) / 2));
                    }
                    RenderSystem.bindDefaultUniforms(pass);
                    pass.setPipeline(PIPELINE);
                    pass.bindTexture("Sampler0", boundDepthView, nearestClamp);
                    pass.bindTexture("Sampler1", noiseLutView, noiseSampler);
                    pass.setVertexBuffer(0, cubeVertexBuffer);
                    pass.setIndexBuffer(cubeIndexBuffer, VertexFormat.IndexType.SHORT);

                    for (int i = 0; i < idx; i++) {
                        int slot = drawOrder[i];
                        pass.setUniform("DynamicTransforms", transformSlices[slot]);
                        pass.setUniform("VolumeParams", volumeParamSlices[slot]);
                        pass.drawIndexed(0, 0, CUBE_INDICES.length, 1);
                    }
                }

                // Pass 2: 4-tap texelFetch depth-aware bilateral upscale (cancels IGN stipple, zero block-edge halo)
                long compositeStart = profileStart != 0L ? System.nanoTime() : 0L;
                try (RenderPass compositePass = encoder.createRenderPass(
                        () -> "RunRender GPU 3D Volume Bilateral Composite",
                        colorTarget, OptionalInt.empty())) {
                    if (scissorState.enabled()) {
                        compositePass.enableScissor(scissorState.x(), scissorState.y(), scissorState.width(), scissorState.height());
                    }
                    RenderSystem.bindDefaultUniforms(compositePass);
                    compositePass.setPipeline(COMPOSITE_PIPELINE);
                    compositePass.bindTexture("InSampler", halfResColorView, nearestClamp);
                    compositePass.bindTexture("DepthSampler", boundDepthView, nearestClamp);
                    compositePass.draw(0, 3);
                }
                if (compositeStart != 0L) compositeNs = System.nanoTime() - compositeStart;
            }
            if (profileStart != 0L) encodeEnd = System.nanoTime();
        } finally {
            VfxPerfMonitor.endGpuPass(gpuToken);
            if (wroteUniforms && paramsStorage != null) {
                paramsStorage.endFrame();
            }
        }
        if (profileStart != 0L) {
            VfxPerfMonitor.noteVolumeRaymarch(encodeStart - profileStart, encodeEnd - encodeStart,
                    copyNs, compositeNs, idx, usingHalfRes, !directDepthBind);
        }
    }

    static int shapeId(VisualSpec.VolumeSmoke.Shape shape) {
        return switch (shape) {
            case SPHERE -> 0;
            case CYLINDER -> 1;
            case BOX -> 2;
            case PLUME -> 3;
            case FUNNEL -> 4;
            case TORUS -> 5;
            case GALAXY -> 6;
            case SHOCK_SHELL -> 7;
            case AURA -> 8;
        };
    }

    /** Pure-JVM ray-AABB slab intersection mirror for unit testing. Returns {@code [tEntry, tExit]} or null on miss. */
    static double[] intersectUnitBoxForTest(
            double roX, double roY, double roZ,
            double rdX, double rdY, double rdZ
    ) {
        double ix = Math.abs(rdX) < 1e-6 ? 1e6 : 1.0 / rdX;
        double iy = Math.abs(rdY) < 1e-6 ? 1e6 : 1.0 / rdY;
        double iz = Math.abs(rdZ) < 1e-6 ? 1e6 : 1.0 / rdZ;
        double t0x = (-1.0 - roX) * ix, t1x = (1.0 - roX) * ix;
        double t0y = (-1.0 - roY) * iy, t1y = (1.0 - roY) * iy;
        double t0z = (-1.0 - roZ) * iz, t1z = (1.0 - roZ) * iz;
        double tMin = Math.max(0.0, Math.max(Math.min(t0x, t1x), Math.max(Math.min(t0y, t1y), Math.min(t0z, t1z))));
        double tMax = Math.min(Math.max(t0x, t1x), Math.min(Math.max(t0y, t1y), Math.max(t0z, t1z)));
        if (tMax <= tMin) return null;
        return new double[]{tMin, tMax};
    }

    /**
     * Estimates fraction of screen area covered by a volume bounding sphere at {@code camDist}.
     * Used with hysteresis ({@link #HALF_RES_ENTER_COVERAGE} / {@link #HALF_RES_EXIT_COVERAGE})
     * to keep distant volumes razor-sharp in Full-Res and switch smoothly to Half-Res + bilateral
     * denoising when close or inside.
     */
    static double estimateScreenAreaCoverage(double camDist, double maxHalfExtent) {
        if (maxHalfExtent <= 1e-4) return 0.0;
        double boundRadius = maxHalfExtent * 1.25;
        if (camDist <= boundRadius * 1.15) return 1.0;
        double angularFrac = (boundRadius / camDist) / 0.72;
        return Math.clamp(angularFrac * angularFrac, 0.0, 1.0);
    }

    /** Hysteresis state transition: enter Half-Res above 18%, exit back to Full-Res below 12%. */
    static boolean updateHalfResHysteresis(boolean currentlyHalfRes, double totalAreaCoverage) {
        if (currentlyHalfRes) {
            return totalAreaCoverage >= HALF_RES_EXIT_COVERAGE;
        }
        return totalAreaCoverage > HALF_RES_ENTER_COVERAGE;
    }

    /**
     * Pure-JVM mirror of analytic 2-segment hollow-shell ray clamping for {@code SHOCK_SHELL}
     * ({@code R_out = 1.02 * rad}, {@code R_in = 0.42 * rad}).
     * Returns {@code [seg0Start, seg0Len, seg1Start, seg1Len]} or null on miss.
     */
    static double[] intersectHollowShellForTest(
            double roX, double roY, double roZ,
            double rdX, double rdY, double rdZ,
            double rad
    ) {
        double a = rdX * rdX + rdY * rdY + rdZ * rdZ;
        if (a < 1e-8) return null;
        double b = roX * rdX + roY * rdY + roZ * rdZ;
        double r2 = roX * roX + roY * roY + roZ * roZ;
        double rOut = rad * 1.02;
        double discOut = b * b - a * (r2 - rOut * rOut);
        if (discOut <= 0.0) return null;
        double sOut = Math.sqrt(discOut);
        double tEntry = Math.max(0.0, (-b - sOut) / a);
        double tExit = (-b + sOut) / a;
        if (tExit <= tEntry + 1e-4) return null;

        double rIn = rad * 0.42;
        double discIn = b * b - a * (r2 - rIn * rIn);
        if (discIn > 0.0) {
            double sIn = Math.sqrt(discIn);
            double in0 = (-b - sIn) / a;
            double in1 = (-b + sIn) / a;
            double len0 = Math.max(0.0, Math.min(tExit, in0) - tEntry);
            double s1 = Math.max(tEntry, in1);
            double len1 = Math.max(0.0, tExit - s1);
            if (len0 + len1 <= 1e-4) return null;
            return new double[]{tEntry, len0, s1, len1};
        }
        return new double[]{tEntry, tExit - tEntry, tExit, 0.0};
    }

    /**
     * Scales ray-march step budget down smoothly when camera is close/inside the volume.
     */
    static int computeAdaptiveSteps(double camDist, double maxHalfExtent, int specSlices) {
        return computeAdaptiveSteps(camDist, maxHalfExtent, specSlices, true);
    }

    static int computeAdaptiveSteps(double camDist, double maxHalfExtent, int specSlices, boolean halfRes) {
        if (!halfRes) {
            return Math.clamp((int) Math.round(specSlices * 1.12), 14, 18);
        }
        int farSteps = Math.clamp((int) Math.round(specSlices * 0.88), 12, 14);
        int nearSteps = Math.clamp(specSlices - 5, 10, 11);
        double ratio = maxHalfExtent > 1e-4 ? camDist / maxHalfExtent : 4.0;
        double t = Math.clamp((ratio - 1.15) / 1.85, 0.0, 1.0);
        return (int) Math.round(nearSteps + (farSteps - nearSteps) * t);
    }

    private static void ensureHalfResTarget(GpuDevice device, int w, int h) {
        if (halfResColor != null && halfW == w && halfH == h) {
            return;
        }
        if (halfResColorView != null) {
            halfResColorView.close();
            halfResColorView = null;
        }
        if (halfResColor != null) {
            halfResColor.close();
            halfResColor = null;
        }
        halfResColor = device.createTexture(
                () -> "runrender_volume_raymarch_halfres",
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                TextureFormat.RGBA8, w, h, 1, 1);
        halfResColorView = device.createTextureView(halfResColor);
        halfW = w;
        halfH = h;
    }

    private static void ensureNoiseLut(GpuDevice device) {
        if (noiseLutTexture != null && noiseLutView != null) return;
        int size = 256;
        int[] n1 = new int[size * size];
        int[] n2 = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int h1 = x * 374761393 + y * 668265263 + 1442695041;
                h1 = (h1 ^ (h1 >>> 13)) * 1274126177;
                n1[y * size + x] = (h1 ^ (h1 >>> 16)) & 0xFF;

                int h2 = x * 668265263 + y * 2147483647 + 982451653;
                h2 = (h2 ^ (h2 >>> 13)) * 1274126177;
                n2[y * size + x] = (h2 ^ (h2 >>> 16)) & 0xFF;
            }
        }
        com.mojang.blaze3d.platform.NativeImage img = new com.mojang.blaze3d.platform.NativeImage(size, size, false);
        try {
            for (int y = 0; y < size; y++) {
                int yShift = (y + 17) & 255;
                for (int x = 0; x < size; x++) {
                    int xShift = (x + 37) & 255;
                    int r = n1[y * size + x];
                    int g = n1[yShift * size + xShift];
                    int b = n2[y * size + x];
                    int a = n2[yShift * size + xShift];
                    // NativeImage.setPixel packs ARGB -> uploaded as RGBA8 bytes to GPU Sampler1
                    img.setPixel(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            noiseLutTexture = device.createTexture(
                    () -> "runrender_volume_noise_lut",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    TextureFormat.RGBA8, size, size, 1, 1);
            device.createCommandEncoder().writeToTexture(noiseLutTexture, img);
            noiseLutView = device.createTextureView(noiseLutTexture);
        } finally {
            img.close();
        }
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
                () -> "runrender_volume_raymarch_depth",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                format, w, h, 1, 1);
        depthSnapshotView = device.createTextureView(depthSnapshot);
        snapshotW = w;
        snapshotH = h;
    }

    private static void ensureCubeBuffers(GpuDevice device) {
        if (cubeVertexBuffer != null && cubeIndexBuffer != null) return;
        ByteBuffer vBuf = MemoryUtil.memAlloc(CUBE_VERTICES.length * 4);
        ByteBuffer iBuf = MemoryUtil.memAlloc(CUBE_INDICES.length * 2);
        try {
            for (float f : CUBE_VERTICES) vBuf.putFloat(f);
            vBuf.flip();
            for (short s : CUBE_INDICES) iBuf.putShort(s);
            iBuf.flip();
            cubeVertexBuffer = device.createBuffer(() -> "runrender_raymarch_cube_vbo",
                    GpuBuffer.USAGE_VERTEX, vBuf);
            cubeIndexBuffer = device.createBuffer(() -> "runrender_raymarch_cube_ibo",
                    GpuBuffer.USAGE_INDEX, iBuf);
        } finally {
            MemoryUtil.memFree(vBuf);
            MemoryUtil.memFree(iBuf);
        }
    }

    private static void ensureScratchCapacity(int needed) {
        if (needed <= transformSlices.length) return;
        int n = Math.max(needed, transformSlices.length * 2);
        transformSlices = new GpuBufferSlice[n];
        volumeParamSlices = new GpuBufferSlice[n];
        drawOrder = new int[n];
        drawDistSq = new double[n];
        int oldLen = paramSlots.length;
        paramSlots = Arrays.copyOf(paramSlots, n);
        for (int i = oldLen; i < n; i++) {
            paramSlots[i] = new VolumeParamsUniform();
        }
    }

    private static final class VolumeParamsUniform implements DynamicUniformStorage.DynamicUniform {
        final Matrix4f worldToLocal = new Matrix4f();
        final Matrix4f localToCamRel = new Matrix4f();
        float radius, localHalfY, noiseScale, shapeId;
        float density, absorption, emission, turbulence;
        float driftX, driftY, driftZ, swirl;
        float coreR, coreG, coreB, timeSec;
        float smokeR, smokeG, smokeB, stepCount;
        double camDist, maxExtent, screenAreaCoverage;
        int specSlices;

        boolean setFromDraw(VfxGeometry.RaymarchVolumeDraw d) {
            VisualSpec.VolumeSmoke spec = d.spec;
            if (spec == null) return false;
            double lifeScale = Math.max(0.01, spec.scaleOverLife().sample(d.lifeProgress));

            float rad = (float) spec.radius();
            float halfH = (float) ((spec.shape() == VisualSpec.VolumeSmoke.Shape.SPHERE
                    || spec.shape() == VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL)
                    ? spec.radius() : spec.height() * 0.5);
            float hx = (float) (Math.max(0.05, Math.abs(d.sx) * lifeScale) * rad);
            float hy = (float) (Math.max(0.05, Math.abs(d.sy) * lifeScale) * halfH);
            float hz = (float) (Math.max(0.05, Math.abs(d.sz) * lifeScale) * rad);
            if (hx <= 1e-4f || hy <= 1e-4f || hz <= 1e-4f) return false;

            float[] b = d.basis;
            localToCamRel.set(
                    b[0] * hx, b[1] * hx, b[2] * hx, 0f,
                    b[3] * hy, b[4] * hy, b[5] * hy, 0f,
                    b[6] * hz, b[7] * hz, b[8] * hz, 0f,
                    d.relX, d.relY, d.relZ, 1f);
            if (Math.abs(localToCamRel.determinant()) < 1e-10f) return false;
            localToCamRel.invert(worldToLocal);

            this.radius = rad;
            this.localHalfY = halfH;
            this.noiseScale = (float) spec.noiseScale();
            this.shapeId = shapeId(spec.shape());
            this.density = (float) (spec.density() * d.lifeDensity);
            this.absorption = (float) spec.absorption();
            this.emission = (float) spec.emission();
            this.turbulence = (float) spec.turbulence();
            this.driftX = (float) spec.drift().x();
            this.driftY = (float) spec.drift().y();
            this.driftZ = (float) spec.drift().z();
            this.swirl = (float) spec.swirl();
            this.coreR = (float) spec.coreColor().x();
            this.coreG = (float) spec.coreColor().y();
            this.coreB = (float) spec.coreColor().z();
            this.timeSec = (float) d.timeSec;
            this.camDist = Math.hypot(Math.hypot(d.relX, d.relY), d.relZ);
            this.maxExtent = Math.max(hx, Math.max(hy, hz));
            this.screenAreaCoverage = estimateScreenAreaCoverage(this.camDist, this.maxExtent);
            this.specSlices = spec.slices();
            this.smokeR = (float) spec.smokeColor().x();
            this.smokeG = (float) spec.smokeColor().y();
            this.smokeB = (float) spec.smokeColor().z();
            this.stepCount = computeAdaptiveSteps(this.camDist, this.maxExtent, this.specSlices, true);
            return true;
        }

        void finalizeStepsForMode(boolean halfRes) {
            int s = computeAdaptiveSteps(this.camDist, this.maxExtent, this.specSlices, halfRes);
            // Positive = Half-Res (full IGN denoised by 2x2 bilateral); Negative = Full-Res (low jitter, razor-sharp)
            this.stepCount = halfRes ? (float) s : -(float) s;
        }

        @Override
        public void write(ByteBuffer buffer) {
            Std140Builder.intoBuffer(buffer)
                    .putMat4f(worldToLocal)
                    .putMat4f(localToCamRel)
                    .putVec4(radius, localHalfY, noiseScale, shapeId)
                    .putVec4(density, absorption, emission, turbulence)
                    .putVec4(driftX, driftY, driftZ, swirl)
                    .putVec4(coreR, coreG, coreB, timeSec)
                    .putVec4(smokeR, smokeG, smokeB, stepCount);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof VolumeParamsUniform o)) return false;
            return Float.compare(o.radius, radius) == 0
                    && Float.compare(o.localHalfY, localHalfY) == 0
                    && Float.compare(o.noiseScale, noiseScale) == 0
                    && Float.compare(o.shapeId, shapeId) == 0
                    && Float.compare(o.density, density) == 0
                    && Float.compare(o.absorption, absorption) == 0
                    && Float.compare(o.emission, emission) == 0
                    && Float.compare(o.turbulence, turbulence) == 0
                    && Float.compare(o.driftX, driftX) == 0
                    && Float.compare(o.driftY, driftY) == 0
                    && Float.compare(o.driftZ, driftZ) == 0
                    && Float.compare(o.swirl, swirl) == 0
                    && Float.compare(o.coreR, coreR) == 0
                    && Float.compare(o.coreG, coreG) == 0
                    && Float.compare(o.coreB, coreB) == 0
                    && Float.compare(o.timeSec, timeSec) == 0
                    && Float.compare(o.smokeR, smokeR) == 0
                    && Float.compare(o.smokeG, smokeG) == 0
                    && Float.compare(o.smokeB, smokeB) == 0
                    && Float.compare(o.stepCount, stepCount) == 0
                    && worldToLocal.equals(o.worldToLocal)
                    && localToCamRel.equals(o.localToCamRel);
        }

        @Override
        public int hashCode() {
            int h = worldToLocal.hashCode();
            h = 31 * h + localToCamRel.hashCode();
            h = 31 * h + Float.floatToIntBits(timeSec);
            h = 31 * h + Float.floatToIntBits(density);
            return h;
        }
    }
}
