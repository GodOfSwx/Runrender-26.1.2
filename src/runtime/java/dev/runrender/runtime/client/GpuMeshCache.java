package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.ARGB;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * Caches immutable indexed {@link ObjMesh} vertex/index buffers on the GPU and renders active instances
 * using per-instance {@code DynamicTransforms} matrices and {@code MeshParams} (full continuous
 * {@code shading}, Fresnel {@code rimStrength}, and {@code additive} edge alpha) without CPU vertex loops.
 */
final class GpuMeshCache {
    private static final BlendFunction ADDITIVE_BLEND = new BlendFunction(
            SourceFactor.SRC_ALPHA, DestFactor.ONE,
            SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);

    private static final Identifier GPU_MESH_SHADER = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "core/gpu_mesh");
    private static final RenderPipeline.Snippet GPU_MESH_SNIPPET = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withVertexShader(GPU_MESH_SHADER)
            .withFragmentShader(GPU_MESH_SHADER)
            .withSampler("Sampler0")
            .withUniform("MeshParams", UniformType.UNIFORM_BUFFER)
            .withVertexFormat(DefaultVertexFormat.ENTITY, VertexFormat.Mode.TRIANGLES)
            .buildSnippet();

    static final RenderPipeline SOLID_CULL = buildPipeline("gpu_mesh_solid_cull", BlendFunction.TRANSLUCENT, true, true);
    static final RenderPipeline SOLID_NOCULL = buildPipeline("gpu_mesh_solid_nocull", BlendFunction.TRANSLUCENT, false, true);
    static final RenderPipeline TRANSLUCENT_CULL = buildPipeline("gpu_mesh_translucent_cull", BlendFunction.TRANSLUCENT, true, false);
    static final RenderPipeline TRANSLUCENT_NOCULL = buildPipeline("gpu_mesh_translucent_nocull", BlendFunction.TRANSLUCENT, false, false);
    static final RenderPipeline ADDITIVE = buildPipeline("gpu_mesh_additive", ADDITIVE_BLEND, false, false);
    static final int TRANSLUCENT_ALPHA_THRESHOLD = 250;

    static final int MESH_PARAMS_UBO_SIZE = new Std140SizeCalculator()
            .putMat4f()
            .putMat4f()
            .putVec4()
            .putVec4()
            .putVec4()
            .get();

    static final Identifier WHITE_TEXTURE_ID = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/gpu_mesh_white");

    private static final Map<ObjMesh, GpuMesh> MESH_CACHE = new IdentityHashMap<>();
    private static DynamicUniformStorage<MeshParamsUniform> meshParamsStorage;
    private static boolean whiteTextureRegistered;

    // Reusable render-thread scratch state (zero steady-state heap allocations)
    private static final Matrix4f SCRATCH_MODEL_VIEW = new Matrix4f();
    private static final Matrix4f SCRATCH_TEXTURE = new Matrix4f();
    private static final Vector4f SCRATCH_COLOR = new Vector4f();
    private static final Vector3f SCRATCH_ZERO = new Vector3f();
    private static GpuBufferSlice[] transformSlices = new GpuBufferSlice[16];
    private static GpuBufferSlice[] meshParamSlices = new GpuBufferSlice[16];
    private static GpuMesh[] resolvedMeshes = new GpuMesh[16];
    private static RenderPipeline[] resolvedPipelines = new RenderPipeline[16];
    private static GpuTextureView[] resolvedViews = new GpuTextureView[16];
    private static GpuSampler[] resolvedSamplers = new GpuSampler[16];
    private static int[] drawOrder = new int[16];
    private static long[] drawSortKeys = new long[16];
    private static MeshParamsUniform[] paramSlots = new MeshParamsUniform[16];
    private static int nextMeshId = 1;
    private static final int[] SHELL_GAPS = {701, 301, 132, 57, 23, 10, 4, 1};

    static {
        for (int i = 0; i < paramSlots.length; i++) {
            paramSlots[i] = new MeshParamsUniform();
        }
    }

    private GpuMeshCache() {}

    static void registerPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(SOLID_CULL);
        event.registerPipeline(SOLID_NOCULL);
        event.registerPipeline(TRANSLUCENT_CULL);
        event.registerPipeline(TRANSLUCENT_NOCULL);
        event.registerPipeline(ADDITIVE);
    }

    static boolean isGpuAvailable() {
        return ShaderPackCompat.useCustomGpuPipelines() && RenderSystem.tryGetDevice() != null;
    }

    static void clear() {
        if (MESH_CACHE.isEmpty() && meshParamsStorage == null && !whiteTextureRegistered) return;
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            // Headless test environment
        }
        if (mc != null && !mc.isSameThread()) {
            Minecraft client = mc;
            mc.execute(() -> releaseAllOnRenderThread(client));
        } else {
            releaseAllOnRenderThread(mc);
        }
    }

    private static void releaseAllOnRenderThread(Minecraft client) {
        for (GpuMesh mesh : MESH_CACHE.values()) {
            mesh.close();
        }
        MESH_CACHE.clear();
        Arrays.fill(resolvedMeshes, null);
        Arrays.fill(resolvedViews, null);
        Arrays.fill(resolvedSamplers, null);
        Arrays.fill(transformSlices, null);
        Arrays.fill(meshParamSlices, null);
        if (meshParamsStorage != null) {
            meshParamsStorage.close();
            meshParamsStorage = null;
        }
        if (whiteTextureRegistered && client != null) {
            client.getTextureManager().release(WHITE_TEXTURE_ID);
            whiteTextureRegistered = false;
        }
    }

    static void ensureWhiteTexture(Minecraft client) {
        if (!whiteTextureRegistered && client != null) {
            NativeImage white = new NativeImage(1, 1, false);
            white.setPixel(0, 0, 0xFFFFFFFF);
            client.getTextureManager().register(WHITE_TEXTURE_ID, new DynamicTexture(() -> "runrender_gpu_mesh_white", white));
            whiteTextureRegistered = true;
        }
    }

    static void renderAll(List<VfxGeometry> geometries, Matrix4fc cameraModelView) {
        if (!ShaderPackCompat.useCustomGpuPipelines() || geometries == null || geometries.isEmpty()) return;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;

        int totalDraws = 0;
        for (int g = 0; g < geometries.size(); g++) {
            totalDraws += geometries.get(g).gpuMeshDrawCount();
        }
        if (totalDraws == 0) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return;
        ensureScratchCapacity(totalDraws);
        if (meshParamsStorage == null) {
            meshParamsStorage = new DynamicUniformStorage<>("RunRender GPU Mesh Params", MESH_PARAMS_UBO_SIZE, 16);
        }

        var texMgr = mc.getTextureManager();
        var resources = mc.getResourceManager();
        ensureWhiteTexture(mc);

        var dynamicUniforms = RenderSystem.getDynamicUniforms();
        int idx = 0;
        int validCount = 0;
        boolean wroteUniforms = false;
        try {
            for (int g = 0; g < geometries.size(); g++) {
                VfxGeometry geom = geometries.get(g);
                int count = geom.gpuMeshDrawCount();
                for (int i = 0; i < count; i++) {
                    VfxGeometry.GpuMeshDraw draw = geom.gpuMeshDraw(i);
                    GpuMesh gpuMesh = getOrUpload(device, draw.mesh);
                    if (gpuMesh == null) {
                        resolvedMeshes[idx++] = null;
                        continue;
                    }
                    Identifier texId = draw.texture != null ? draw.texture : WHITE_TEXTURE_ID;
                    AbstractTexture absTex = texMgr.getTexture(texId);
                    GpuTextureView view = absTex.getTextureView();
                    GpuSampler sampler = absTex.getSampler();
                    if (view == null || sampler == null) {
                        resolvedMeshes[idx++] = null;
                        continue;
                    }
                    resolvedMeshes[idx] = gpuMesh;
                    resolvedViews[idx] = view;
                    resolvedSamplers[idx] = sampler;

                    boolean negDet = (draw.sx * draw.sy * draw.sz) < 0.0;
                    boolean translucent = needsTranslucentPass(draw, absTex, resources);
                    RenderPipeline pipeline = selectPipeline(draw.additive, translucent, !negDet);
                    resolvedPipelines[idx] = pipeline;

                    MeshParamsUniform mp = paramSlots[idx];
                    mp.setFromDraw(draw);
                    meshParamSlices[idx] = meshParamsStorage.writeUniform(mp);
                    wroteUniforms = true;

                    SCRATCH_MODEL_VIEW.set(cameraModelView).mul(mp.worldMat);

                    float r = ARGB.red(draw.argb) / 255.0f;
                    float green = ARGB.green(draw.argb) / 255.0f;
                    float blue = ARGB.blue(draw.argb) / 255.0f;
                    float alpha = ARGB.alpha(draw.argb) / 255.0f;
                    SCRATCH_COLOR.set(r, green, blue, alpha);
                    SCRATCH_TEXTURE.translation(draw.uvOffsetU, draw.uvOffsetV, 0f)
                            .scale(draw.uvScaleU, draw.uvScaleV, 1f);
                    transformSlices[idx] = dynamicUniforms.writeTransform(
                            SCRATCH_MODEL_VIEW, SCRATCH_COLOR, SCRATCH_ZERO, SCRATCH_TEXTURE);

                    drawOrder[validCount] = idx;
                    if (translucent) {
                        drawSortKeys[validCount] = buildTranslucentSortKey(SCRATCH_MODEL_VIEW, !negDet, gpuMesh.id);
                    } else {
                        drawSortKeys[validCount] = buildSortKey(
                                pipelineRank(draw.additive, false, !negDet),
                                gpuMesh.id,
                                System.identityHashCode(view),
                                System.identityHashCode(sampler));
                    }
                    validCount++;
                    idx++;
                }
            }
            if (validCount == 0) {
                return;
            }
            if (validCount > 1) {
                sortDrawOrder(drawOrder, drawSortKeys, validCount);
            }

            RenderTarget mainTarget = mc.getMainRenderTarget();
            GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride != null
                    ? RenderSystem.outputColorTextureOverride
                    : mainTarget.getColorTextureView();
            GpuTextureView depthTarget = mainTarget.useDepth
                    ? (RenderSystem.outputDepthTextureOverride != null ? RenderSystem.outputDepthTextureOverride : mainTarget.getDepthTextureView())
                    : null;
            if (colorTarget == null) {
                return;
            }
            if (depthTarget != null && colorTarget.texture() != null && depthTarget.texture() != null) {
                if (colorTarget.texture().getWidth(0) != depthTarget.texture().getWidth(0)
                        || colorTarget.texture().getHeight(0) != depthTarget.texture().getHeight(0)) {
                    depthTarget = null;
                }
            }

            int gpuToken = VfxPerfMonitor.beginGpuPass(VfxPerfMonitor.GPU_PASS_MESH);
            try (RenderPass pass = device.createCommandEncoder().createRenderPass(
                    () -> "RunRender Static GPU Meshes",
                    colorTarget, OptionalInt.empty(),
                    depthTarget, OptionalDouble.empty())) {
                ScissorState scissorState = RenderSystem.getScissorStateForRenderTypeDraws();
                if (scissorState.enabled()) {
                    pass.enableScissor(scissorState.x(), scissorState.y(), scissorState.width(), scissorState.height());
                }
                RenderSystem.bindDefaultUniforms(pass);

                RenderPipeline lastPipeline = null;
                GpuTextureView lastView = null;
                GpuSampler lastSampler = null;
                GpuMesh lastMesh = null;

                for (int i = 0; i < validCount; i++) {
                    int drawIdx = drawOrder[i];
                    GpuMesh gpuMesh = resolvedMeshes[drawIdx];
                    RenderPipeline pipeline = resolvedPipelines[drawIdx];
                    if (pipeline != lastPipeline) {
                        pass.setPipeline(pipeline);
                        lastPipeline = pipeline;
                        lastView = null;
                        lastSampler = null;
                        lastMesh = null;
                    }
                    pass.setUniform("DynamicTransforms", transformSlices[drawIdx]);
                    pass.setUniform("MeshParams", meshParamSlices[drawIdx]);
                    GpuTextureView view = resolvedViews[drawIdx];
                    GpuSampler sampler = resolvedSamplers[drawIdx];
                    if (view != lastView || sampler != lastSampler) {
                        pass.bindTexture("Sampler0", view, sampler);
                        lastView = view;
                        lastSampler = sampler;
                    }
                    if (gpuMesh != lastMesh) {
                        pass.setVertexBuffer(0, gpuMesh.vertexBuffer);
                        pass.setIndexBuffer(gpuMesh.indexBuffer, gpuMesh.indexType);
                        lastMesh = gpuMesh;
                    }
                    pass.drawIndexed(0, 0, gpuMesh.indexCount, 1);
                }
            } finally {
                VfxPerfMonitor.endGpuPass(gpuToken);
            }
        } finally {
            if (wroteUniforms && meshParamsStorage != null) {
                meshParamsStorage.endFrame();
            }
        }
    }

    static void packMeshParamsForTest(VfxGeometry.GpuMeshDraw draw, ByteBuffer target) {
        if (!target.isDirect()) {
            throw new IllegalArgumentException("MeshParams packing requires a direct ByteBuffer");
        }
        MeshParamsUniform mp = new MeshParamsUniform();
        mp.setFromDraw(draw);
        mp.write(target);
    }

    private static GpuMesh getOrUpload(GpuDevice device, ObjMesh mesh) {
        if (mesh == null || mesh.triangleCount() == 0 || mesh.gpuVertexCount() == 0) return null;
        GpuMesh cached = MESH_CACHE.get(mesh);
        if (cached != null) return cached;
        GpuMesh uploaded = uploadMesh(device, mesh);
        MESH_CACHE.put(mesh, uploaded);
        return uploaded;
    }

    private static GpuMesh uploadMesh(GpuDevice device, ObjMesh mesh) {
        int vertCount = mesh.gpuVertexCount();
        int triCount = mesh.triangleCount();
        int indexCount = triCount * 3;
        float[] pos = mesh.triPositions();
        float[] norm = mesh.triNormals();
        float[] uv = mesh.triUvs();
        float[] col = mesh.triColors();
        int[] indices = mesh.triIndices();

        VertexFormat fmt = DefaultVertexFormat.ENTITY;
        int stride = fmt.getVertexSize();
        int offPos = fmt.getOffset(VertexFormatElement.POSITION);
        int offCol = fmt.getOffset(VertexFormatElement.COLOR);
        int offUv0 = fmt.getOffset(VertexFormatElement.UV0);
        int offUv1 = fmt.getOffset(VertexFormatElement.UV1);
        int offUv2 = fmt.getOffset(VertexFormatElement.UV2);
        int offNorm = fmt.getOffset(VertexFormatElement.NORMAL);

        boolean useShort = vertCount <= 65535;
        VertexFormat.IndexType indexType = useShort ? VertexFormat.IndexType.SHORT : VertexFormat.IndexType.INT;

        ByteBuffer vBuf = MemoryUtil.memAlloc(vertCount * stride);
        ByteBuffer iBuf = null;
        try {
            iBuf = MemoryUtil.memAlloc(indexCount * (useShort ? 2 : 4));
            for (int v = 0; v < vertCount; v++) {
                int base = v * stride;
                int p3 = v * 3;
                int u2 = v * 2;
                vBuf.putFloat(base + offPos, pos[p3]);
                vBuf.putFloat(base + offPos + 4, pos[p3 + 1]);
                vBuf.putFloat(base + offPos + 8, pos[p3 + 2]);

                byte cr = (byte) Math.clamp(Math.round(col[p3] * 255.0f), 0, 255);
                byte cg = (byte) Math.clamp(Math.round(col[p3 + 1] * 255.0f), 0, 255);
                byte cb = (byte) Math.clamp(Math.round(col[p3 + 2] * 255.0f), 0, 255);
                vBuf.put(base + offCol, cr);
                vBuf.put(base + offCol + 1, cg);
                vBuf.put(base + offCol + 2, cb);
                vBuf.put(base + offCol + 3, (byte) 255);

                vBuf.putFloat(base + offUv0, uv[u2]);
                vBuf.putFloat(base + offUv0 + 4, uv[u2 + 1]);

                vBuf.putShort(base + offUv1, (short) 0);
                vBuf.putShort(base + offUv1 + 2, (short) 10);

                vBuf.putShort(base + offUv2, (short) 0xF0);
                vBuf.putShort(base + offUv2 + 2, (short) 0xF0);

                vBuf.put(base + offNorm, packNormalByte(norm[p3]));
                vBuf.put(base + offNorm + 1, packNormalByte(norm[p3 + 1]));
                vBuf.put(base + offNorm + 2, packNormalByte(norm[p3 + 2]));
            }
            vBuf.limit(vertCount * stride).position(0);

            if (useShort) {
                for (int i = 0; i < indexCount; i++) {
                    iBuf.putShort((short) indices[i]);
                }
                iBuf.limit(indexCount * 2).position(0);
            } else {
                for (int i = 0; i < indexCount; i++) {
                    iBuf.putInt(indices[i]);
                }
                iBuf.limit(indexCount * 4).position(0);
            }

            GpuBuffer vbo = device.createBuffer(() -> "runrender_static_mesh_vbo",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, vBuf);
            GpuBuffer ibo = null;
            try {
                ibo = device.createBuffer(() -> "runrender_static_mesh_ibo",
                        GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, iBuf);
                return new GpuMesh(nextMeshId++, vbo, ibo, indexType, indexCount);
            } catch (RuntimeException | Error failure) {
                // Ownership transfers only once the complete mesh exists.
                if (ibo != null) closeAfterFailedUpload(ibo, failure);
                closeAfterFailedUpload(vbo, failure);
                throw failure;
            }
        } finally {
            MemoryUtil.memFree(iBuf);
            MemoryUtil.memFree(vBuf);
        }
    }

    private static void closeAfterFailedUpload(GpuBuffer buffer, Throwable failure) {
        try {
            buffer.close();
        } catch (RuntimeException | Error cleanup) {
            if (cleanup != failure) failure.addSuppressed(cleanup);
        }
    }

    private static byte packNormalByte(float n) {
        return (byte) Math.clamp(Math.round(n * 127.0f), -128, 127);
    }

    static int pipelineRank(boolean additive, boolean cull) {
        return pipelineRank(additive, false, cull);
    }

    static int pipelineRank(boolean additive, boolean translucent, boolean cull) {
        if (additive) return 3;
        if (translucent) return 2;
        return cull ? 0 : 1;
    }

    static long buildSortKey(int pipelineRank, int meshId, int viewHash, int samplerHash) {
        return (((long) (pipelineRank & 0x3)) << 61)
                | (((long) (meshId & 0x1FFFFF)) << 40)
                | (((long) (viewHash & 0xFFFFF)) << 20)
                | (samplerHash & 0xFFFFFL);
    }

    /**
     * Sort by the pivot's signed depth in the same model-view transform used to draw it.
     * Spherical distance can reverse overlapping off-axis layers. A single pivot cannot
     * perfectly order intersecting geometry.
     */
    static long buildTranslucentSortKey(Matrix4fc modelView, boolean cull, int meshId) {
        // The camera faces -Z; keep the 24-bit, 1/256-block depth field and the prior tie fields.
        long depthBucket = Math.clamp(Math.round(-modelView.m32() * 256.0), -0x800000L, 0x7FFFFFL);
        long invDepth = 0x7FFFFFL - depthBucket;
        return (2L << 61)
                | (invDepth << 37)
                | ((cull ? 0L : 1L) << 36)
                | (meshId & 0xFFFFFFFFFL);
    }

    /** Zero-allocation Shell sort grouping draws by (pipelineRank, meshId, textureView, sampler). */
    static void sortDrawOrder(int[] order, long[] keys, int count) {
        for (int g = 0; g < SHELL_GAPS.length; g++) {
            int gap = SHELL_GAPS[g];
            if (gap >= count) continue;
            for (int i = gap; i < count; i++) {
                int ord = order[i];
                long key = keys[i];
                int j = i;
                while (j >= gap && keys[j - gap] > key) {
                    order[j] = order[j - gap];
                    keys[j] = keys[j - gap];
                    j -= gap;
                }
                order[j] = ord;
                keys[j] = key;
            }
        }
    }

    /** Both pipeline selection and the far-to-near sort must agree with gpu_mesh.fsh: tint.a * tex.a. */
    static boolean needsTranslucentPass(VfxGeometry.GpuMeshDraw draw, AbstractTexture bound, ResourceProvider resources) {
        if (draw.additive) return false;
        if (ARGB.alpha(draw.argb) < TRANSLUCENT_ALPHA_THRESHOLD
                || (draw.dissolve > 0.0f && draw.mesh.inverseHeight() == 0.0f)) return true;
        // Only plain SimpleTexture reliably samples the named resource as-is. A mod can bind a
        // dynamic or transformed texture under the same ID; never infer its alpha from unrelated bytes.
        // When a compatible PNG exceeds the probe budget, avoid writing depth for possible partial alpha.
        return draw.texture != null && bound.getClass() == SimpleTexture.class
                && ObjMeshCache.textureAlpha(resources, ((SimpleTexture) bound).resourceId()).needsTranslucentPass();
    }

    static RenderPipeline selectPipeline(boolean additive, boolean translucent, boolean cull) {
        if (additive) {
            return ADDITIVE;
        }
        if (translucent) {
            return cull ? TRANSLUCENT_CULL : TRANSLUCENT_NOCULL;
        }
        return cull ? SOLID_CULL : SOLID_NOCULL;
    }

    private static RenderPipeline buildPipeline(String name, BlendFunction blend, boolean cull, boolean depthWrite) {
        return RenderPipeline.builder(GPU_MESH_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/" + name))
                .withColorTargetState(new ColorTargetState(blend))
                .withCull(cull)
                .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, depthWrite))
                .build();
    }

    private static void ensureScratchCapacity(int needed) {
        if (needed <= transformSlices.length) return;
        int n = Math.max(needed, transformSlices.length * 2);
        transformSlices = new GpuBufferSlice[n];
        meshParamSlices = new GpuBufferSlice[n];
        resolvedMeshes = new GpuMesh[n];
        resolvedPipelines = new RenderPipeline[n];
        resolvedViews = new GpuTextureView[n];
        resolvedSamplers = new GpuSampler[n];
        drawOrder = new int[n];
        drawSortKeys = new long[n];
        int oldLen = paramSlots.length;
        paramSlots = Arrays.copyOf(paramSlots, n);
        for (int i = oldLen; i < n; i++) {
            paramSlots[i] = new MeshParamsUniform();
        }
    }

    private static final class GpuMesh implements AutoCloseable {
        final int id;
        final GpuBuffer vertexBuffer;
        final GpuBuffer indexBuffer;
        final VertexFormat.IndexType indexType;
        final int indexCount;

        GpuMesh(int id, GpuBuffer vertexBuffer, GpuBuffer indexBuffer, VertexFormat.IndexType indexType, int indexCount) {
            this.id = id;
            this.vertexBuffer = vertexBuffer;
            this.indexBuffer = indexBuffer;
            this.indexType = indexType;
            this.indexCount = indexCount;
        }

        @Override
        public void close() {
            vertexBuffer.close();
            indexBuffer.close();
        }
    }

    private static final class MeshParamsUniform implements DynamicUniformStorage.DynamicUniform {
        final Matrix4f worldMat = new Matrix4f();
        final Matrix4f normalMat = new Matrix4f();
        float shading;
        float rimStrength;
        float additive;
        float dissolve, minY, inverseHeight, edgeWidth;
        float edgeRed, edgeGreen, edgeBlue, noiseScale;

        void setFromDraw(VfxGeometry.GpuMeshDraw draw) {
            float[] b = draw.basis;
            float sx = (float) draw.sx, sy = (float) draw.sy, sz = (float) draw.sz;
            worldMat.set(
                    b[0] * sx, b[1] * sx, b[2] * sx, 0f,
                    b[3] * sy, b[4] * sy, b[5] * sy, 0f,
                    b[6] * sz, b[7] * sz, b[8] * sz, 0f,
                    draw.relX, draw.relY, draw.relZ, 1f);

            float flip = (sx * sy * sz) < 0.0f ? -1.0f : 1.0f;
            float isx = Math.abs(sx) > 1e-6f ? flip / sx : 0.0f;
            float isy = Math.abs(sy) > 1e-6f ? flip / sy : 0.0f;
            float isz = Math.abs(sz) > 1e-6f ? flip / sz : 0.0f;
            normalMat.set(
                    b[0] * isx, b[1] * isx, b[2] * isx, 0f,
                    b[3] * isy, b[4] * isy, b[5] * isy, 0f,
                    b[6] * isz, b[7] * isz, b[8] * isz, 0f,
                    0f, 0f, 0f, 1f);

            this.shading = draw.shading;
            this.rimStrength = draw.rimStrength;
            this.additive = draw.additive ? 1.0f : 0.0f;
            var spec = draw.dissolveSpec;
            if (spec != null && draw.dissolve > 0.0f) {
                this.dissolve = draw.dissolve;
                this.minY = draw.mesh.minY();
                this.inverseHeight = draw.mesh.inverseHeight();
                this.edgeWidth = (float) spec.dissolveEdgeWidth();
                var edge = spec.dissolveEdgeColor();
                this.edgeRed = (float) edge.x();
                this.edgeGreen = (float) edge.y();
                this.edgeBlue = (float) edge.z();
                this.noiseScale = (float) spec.dissolveScale();
            } else {
                this.dissolve = this.minY = this.inverseHeight = this.edgeWidth = 0.0f;
                this.edgeRed = this.edgeGreen = this.edgeBlue = this.noiseScale = 0.0f;
            }
        }

        @Override
        public void write(ByteBuffer buffer) {
            int base = buffer.position();
            worldMat.get(base, buffer);
            normalMat.get(base + 64, buffer);
            buffer.putFloat(base + 128, shading);
            buffer.putFloat(base + 132, rimStrength);
            buffer.putFloat(base + 136, additive);
            buffer.putFloat(base + 140, 0.0f);
            buffer.putFloat(base + 144, dissolve);
            buffer.putFloat(base + 148, minY);
            buffer.putFloat(base + 152, inverseHeight);
            buffer.putFloat(base + 156, edgeWidth);
            buffer.putFloat(base + 160, edgeRed);
            buffer.putFloat(base + 164, edgeGreen);
            buffer.putFloat(base + 168, edgeBlue);
            buffer.putFloat(base + 172, noiseScale);
            buffer.position(base + MESH_PARAMS_UBO_SIZE);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof MeshParamsUniform other)) return false;
            return shading == other.shading
                    && rimStrength == other.rimStrength
                    && additive == other.additive
                    && dissolve == other.dissolve && minY == other.minY
                    && inverseHeight == other.inverseHeight && edgeWidth == other.edgeWidth
                    && edgeRed == other.edgeRed && edgeGreen == other.edgeGreen
                    && edgeBlue == other.edgeBlue && noiseScale == other.noiseScale
                    && worldMat.equals(other.worldMat)
                    && normalMat.equals(other.normalMat);
        }

        @Override
        public int hashCode() {
            int h = worldMat.hashCode();
            h = 31 * h + normalMat.hashCode();
            h = 31 * h + Float.floatToIntBits(shading);
            h = 31 * h + Float.floatToIntBits(rimStrength);
            h = 31 * h + Float.floatToIntBits(additive);
            h = 31 * h + Float.hashCode(dissolve);
            h = 31 * h + Float.hashCode(minY);
            h = 31 * h + Float.hashCode(inverseHeight);
            h = 31 * h + Float.hashCode(edgeWidth);
            h = 31 * h + Float.hashCode(edgeRed);
            h = 31 * h + Float.hashCode(edgeGreen);
            h = 31 * h + Float.hashCode(edgeBlue);
            return 31 * h + Float.hashCode(noiseScale);
        }
    }
}
