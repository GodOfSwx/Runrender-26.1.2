package dev.runrender.runtime.client;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.SamplerCache;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.runrender.presentation.RibbonSpline;
import dev.runrender.runtime.RunRenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reusable camera-relative draw batches owned by one active VFX playback instance. */
public final class VfxGeometry {
    private static final BlendFunction ADDITIVE_BLEND = new BlendFunction(
            SourceFactor.SRC_ALPHA, DestFactor.ONE,
            SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);

    static final RenderPipeline ADDITIVE_COLOR_PIPELINE = positionColorPipeline("additive_color", ADDITIVE_BLEND, false);
    static final RenderPipeline ADDITIVE_CAPSULE_PIPELINE = positionColorPipeline("additive_capsule", ADDITIVE_BLEND, true);
    static final RenderPipeline ALPHA_CAPSULE_PIPELINE = positionColorPipeline("alpha_capsule", BlendFunction.TRANSLUCENT, true);
    static final RenderPipeline MESH_SOLID_PIPELINE = positionColorPipeline("mesh_solid", BlendFunction.TRANSLUCENT, true, true);
    static final RenderPipeline MESH_TEXTURED_SOLID_PIPELINE = RenderPipeline.builder(RenderPipelines.ENTITY_EMISSIVE_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/mesh_textured_solid"))
            .withSampler("Sampler1")
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withCull(true)
            .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true))
            .build();
    static final RenderPipeline MESH_TEXTURED_ADDITIVE_PIPELINE = RenderPipeline.builder(RenderPipelines.ENTITY_EMISSIVE_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/mesh_textured_additive"))
            .withSampler("Sampler1")
            .withColorTargetState(new ColorTargetState(ADDITIVE_BLEND))
            .withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
            .build();

    private static final RenderType VANILLA_COLOR = RenderTypes.entityTranslucentEmissive(GpuMeshCache.WHITE_TEXTURE_ID);
    private static final RenderType ADDITIVE_COLOR = RenderType.create(
            "runrender_additive_color",
            RenderSetup.builder(ADDITIVE_COLOR_PIPELINE).createRenderSetup());
    private static final RenderType ADDITIVE_CAPSULE = RenderType.create(
            "runrender_additive_capsule",
            RenderSetup.builder(ADDITIVE_CAPSULE_PIPELINE).createRenderSetup());
    private static final RenderType ALPHA_CAPSULE = RenderType.create(
            "runrender_alpha_capsule",
            RenderSetup.builder(ALPHA_CAPSULE_PIPELINE).createRenderSetup());
    private static final RenderType MESH_SOLID = RenderType.create(
            "runrender_mesh_solid",
            RenderSetup.builder(MESH_SOLID_PIPELINE).createRenderSetup());

    private static final int BEAM_SIDES = 16;
    private static final int BEAM_CAP_RINGS = 4;
    private static final int BEAM_BODY_SEGMENTS = 5;
    private static final int BEAM_RINGS = BEAM_CAP_RINGS * 2 + BEAM_BODY_SEGMENTS + 1;
    private static final int BEAM_RING_STRIDE = BEAM_SIDES + 1;
    private static final double[] BEAM_CIRCLE = new double[BEAM_RING_STRIDE * 2];
    private static final double[] BEAM_CAP_COS = new double[BEAM_CAP_RINGS + 1];
    private static final double[] BEAM_CAP_SIN = new double[BEAM_CAP_RINGS + 1];

    private static final int RADIAL_SEGMENTS = 32;
    private static final double[] RADIAL_DIRECTIONS = new double[(RADIAL_SEGMENTS + 1) * 2];

    static {
        for (int i = 0; i < RADIAL_SEGMENTS; i++) {
            double angle = i * Math.TAU / RADIAL_SEGMENTS;
            RADIAL_DIRECTIONS[i * 2] = Math.cos(angle);
            RADIAL_DIRECTIONS[i * 2 + 1] = Math.sin(angle);
        }
        RADIAL_DIRECTIONS[RADIAL_SEGMENTS * 2] = 1.0;

        for (int i = 0; i < BEAM_SIDES; i++) {
            double angle = i * Math.TAU / BEAM_SIDES;
            BEAM_CIRCLE[i * 2] = Math.cos(angle);
            BEAM_CIRCLE[i * 2 + 1] = Math.sin(angle);
        }
        BEAM_CIRCLE[BEAM_SIDES * 2] = 1.0;

        for (int i = 0; i <= BEAM_CAP_RINGS; i++) {
            double angle = i * (Math.PI * 0.5) / BEAM_CAP_RINGS;
            BEAM_CAP_COS[i] = Math.cos(angle);
            BEAM_CAP_SIN[i] = Math.sin(angle);
        }
    }

    private static RenderPipeline positionColorPipeline(String name, BlendFunction blend, boolean cull) {
        return positionColorPipeline(name, blend, cull, false);
    }

    private static RenderPipeline positionColorPipeline(String name, BlendFunction blend, boolean cull, boolean depthWrite) {
        return RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath(RunRenderMod.ID, "pipeline/" + name))
                .withUniform("DynamicTransforms", UniformType.UNIFORM_BUFFER)
                .withUniform("Projection", UniformType.UNIFORM_BUFFER)
                .withVertexShader("core/position_color")
                .withFragmentShader("core/position_color")
                .withColorTargetState(new ColorTargetState(blend))
                .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS)
                .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, depthWrite))
                .withCull(cull)
                .build();
    }

    static final int MAX_VERTICES_PER_EFFECT = 200_000;

    public final long id;
    public int particles, billboards, planeQuads, radialQuads, particleTrailQuads, ribbonQuads, beamQuads, arcQuads, distortionQuads, volumeQuads, meshQuads;

    private final QuadBatch untexturedMeshSolid = new QuadBatch(this, MESH_SOLID);
    private final Map<Identifier, QuadBatch> meshTexturedSolidBatches = new LinkedHashMap<>();
    private final Map<Identifier, QuadBatch> meshTexturedAdditiveBatches = new LinkedHashMap<>();
    private final QuadBatch untexturedAlpha = new QuadBatch(this, RenderTypes.debugQuads());
    private final QuadBatch untexturedAlphaCapsule = new QuadBatch(this, ALPHA_CAPSULE);
    private final QuadBatch untexturedAdditive = new QuadBatch(this, ADDITIVE_COLOR);
    private final QuadBatch untexturedAdditiveCapsule = new QuadBatch(this, ADDITIVE_CAPSULE);
    private final Map<Identifier, QuadBatch> batches = new LinkedHashMap<>();
    private final Map<Identifier, QuadBatch> repeatingRibbonBatches = new LinkedHashMap<>();
    private final Map<Identifier, QuadBatch> repeatingAdditiveRibbonBatches = new LinkedHashMap<>();
    private QuadBatch[] drawOrder;
    private final Vector3f right = new Vector3f(), up = new Vector3f();
    private final Vector3d tangent = new Vector3d(), side = new Vector3d(), previousSide = new Vector3d(), tubeBinormal = new Vector3d();
    private final Vector3d crossPreviousTangent = new Vector3d(), crossAxis = new Vector3d(), crossBend = new Vector3d();
    private final Vector3d crossPreviousA = new Vector3d(), crossPreviousB = new Vector3d();
    private static final int MAX_TUBE_SIDES = 24;
    private static final double TUBE_LIGHT_X = 0.36, TUBE_LIGHT_Y = 0.86, TUBE_LIGHT_Z = 0.36;
    private int cachedTubeSides = -1;
    private final double[] tubeCos = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubeSin = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubePrevX = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubePrevY = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubePrevZ = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubeCurrX = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubeCurrY = new double[MAX_TUBE_SIDES + 1];
    private final double[] tubeCurrZ = new double[MAX_TUBE_SIDES + 1];
    private final int[] tubePrevCol = new int[MAX_TUBE_SIDES + 1];
    private final int[] tubeCurrCol = new int[MAX_TUBE_SIDES + 1];
    private final double[] beamPx = new double[BEAM_RINGS * BEAM_RING_STRIDE];
    private final double[] beamPy = new double[BEAM_RINGS * BEAM_RING_STRIDE];
    private final double[] beamPz = new double[BEAM_RINGS * BEAM_RING_STRIDE];
    private final int[] beamCol = new int[BEAM_RINGS * BEAM_RING_STRIDE];
    private Vec3 camera = Vec3.ZERO;
    private double[] strip = new double[16 * 7];
    private float[] stripNormals = new float[16 * 3];
    private double[] stripDist = new double[16];
    private int[] stripColors = new int[16];
    private float[] stripHeat = new float[16];
    private float stripTileLength;
    private double stripTwistRadians;
    private float stripUvOffset;
    private boolean stripBoundedSlashUv;
    private int stripSize;
    private VfxFrameBudget frame;
    private int batchVertices;
    private int droppedVertices;
    private double cameraSortDistSq;
    private boolean hasDynamicLight;
    private double dynLightX, dynLightY, dynLightZ;
    private float dynLightRadius;
    private int dynLightArgb;

    private GpuMeshDraw[] gpuMeshDraws = new GpuMeshDraw[4];
    private int gpuMeshDrawCount;
    int gpuMeshQuads;
    private int gpuTexturedQuads;

    private DistortionDraw[] distortionDraws = new DistortionDraw[4];
    private int distortionDrawCount;

    private static final int MAX_SOFT_VOLUME_QUADS_PER_EFFECT = 2048;
    private float[] softVolumePos = new float[64 * 12];
    private int[] softVolumeCol = new int[64 * 4];
    private int softVolumeQuadCount;

    private RaymarchVolumeDraw[] raymarchVolumeDraws = new RaymarchVolumeDraw[4];
    private int raymarchVolumeCount;

    {
        for (int i = 0; i < gpuMeshDraws.length; i++) {
            gpuMeshDraws[i] = new GpuMeshDraw();
        }
        for (int i = 0; i < distortionDraws.length; i++) {
            distortionDraws[i] = new DistortionDraw();
        }
        for (int i = 0; i < raymarchVolumeDraws.length; i++) {
            raymarchVolumeDraws[i] = new RaymarchVolumeDraw();
        }
    }

    VfxGeometry(long id) {
        this.id = id;
    }

    QuadBatch batch(Identifier texture) {
        return batch(texture, false);
    }

    QuadBatch batch(Identifier texture, boolean additive) {
        if (texture == null) {
            return additive ? untexturedAdditive : untexturedAlpha;
        }
        if (additive) {
            QuadBatch existing = meshTexturedAdditiveBatches.get(texture);
            if (existing != null) return existing;
            QuadBatch created = createTexturedAdditiveBatch(texture);
            meshTexturedAdditiveBatches.put(texture, created);
            return created;
        }
        QuadBatch existing = batches.get(texture);
        if (existing != null) return existing;
        QuadBatch created = new QuadBatch(this, texture);
        batches.put(texture, created);
        return created;
    }

    QuadBatch repeatingRibbonBatch(Identifier texture) {
        return repeatingRibbonBatch(texture, false);
    }

    QuadBatch repeatingRibbonBatch(Identifier texture, boolean additive) {
        if (texture == null) return batch(null, additive);
        var target = additive ? repeatingAdditiveRibbonBatches : repeatingRibbonBatches;
        QuadBatch existing = target.get(texture);
        if (existing != null) return existing;
        var other = (additive ? repeatingRibbonBatches : repeatingAdditiveRibbonBatches).get(texture);
        // Share the original vanilla repeat type even if both blend modes use the same texture.
        RenderType vanilla = other == null ? createRepeatingRibbonType(texture, false) : other.vanillaType;
        RenderType custom = additive ? createRepeatingRibbonType(texture, true) : vanilla;
        QuadBatch batch = new QuadBatch(this, custom, vanilla);
        target.put(texture, batch);
        return batch;
    }

    private static RenderType createRepeatingRibbonType(Identifier texture, boolean additive) {
        // Reuse the registered additive entity pipeline; both routes still repeat V and clamp U.
        var setup = RenderSetup.builder(additive ? MESH_TEXTURED_ADDITIVE_PIPELINE : RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE)
                .withTexture("Sampler0", texture,
                        () -> ribbonRepeatSampler(RenderSystem.getSamplerCache()))
                .useOverlay();
        if (!additive) setup.sortOnUpload();
        return RenderType.create(additive ? "runrender_ribbon_repeat_additive" : "runrender_ribbon_repeat",
                setup.createRenderSetup());
    }

    static GpuSampler ribbonRepeatSampler(SamplerCache samplers) {
        return samplers.getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.REPEAT,
                FilterMode.LINEAR, FilterMode.LINEAR, false);
    }

    QuadBatch capsuleBatch(boolean additive) {
        return additive ? untexturedAdditiveCapsule : untexturedAlphaCapsule;
    }

    QuadBatch meshBatch(Identifier texture, boolean additive) {
        return meshBatch(texture, additive, false);
    }

    /**
     * Routes opaque meshes to depth-writing solid batches and semi-transparent non-additive meshes
     * to depth-read-only translucent vanilla batches so nested crystal/glass layers composite cleanly.
     */
    QuadBatch meshBatch(Identifier texture, boolean additive, boolean translucent) {
        if (translucent && !additive) {
            return batch(texture, false);
        }
        if (texture != null) {
            Map<Identifier, QuadBatch> map = additive ? meshTexturedAdditiveBatches : meshTexturedSolidBatches;
            QuadBatch existing = map.get(texture);
            if (existing != null) return existing;
            QuadBatch created = additive ? createTexturedAdditiveBatch(texture) : createTexturedSolidBatch(texture);
            map.put(texture, created);
            return created;
        }
        return additive ? untexturedAdditive : untexturedMeshSolid;
    }

    private static final int MAX_GPU_MESH_DRAWS_PER_EFFECT = 512;
    private static final Map<Identifier, RenderType> TEXTURED_SOLID_RENDER_TYPES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<Identifier, RenderType> TEXTURED_ADDITIVE_RENDER_TYPES = new java.util.concurrent.ConcurrentHashMap<>();

    static void clearTextureCache() {
        TEXTURED_SOLID_RENDER_TYPES.clear();
        TEXTURED_ADDITIVE_RENDER_TYPES.clear();
    }

    private QuadBatch createTexturedSolidBatch(Identifier texture) {
        RenderType renderType = TEXTURED_SOLID_RENDER_TYPES.computeIfAbsent(texture, tex -> {
            RenderSetup setup = RenderSetup.builder(MESH_TEXTURED_SOLID_PIPELINE)
                    .withTexture("Sampler0", tex)
                    .useOverlay()
                    .createRenderSetup();
            return RenderType.create("runrender_mesh_textured_solid", setup);
        });
        return new QuadBatch(this, renderType, RenderTypes.entityTranslucentEmissive(texture));
    }

    private QuadBatch createTexturedAdditiveBatch(Identifier texture) {
        RenderType renderType = TEXTURED_ADDITIVE_RENDER_TYPES.computeIfAbsent(texture, tex -> {
            RenderSetup setup = RenderSetup.builder(MESH_TEXTURED_ADDITIVE_PIPELINE)
                    .withTexture("Sampler0", tex)
                    .useOverlay()
                    .createRenderSetup();
            return RenderType.create("runrender_mesh_textured_additive", setup);
        });
        return new QuadBatch(this, renderType, RenderTypes.entityTranslucentEmissive(texture));
    }

    private QuadBatch[] drawBatches() {
        // Texture maps are append-only for the lifetime of a playback. Keep the blend order on cache growth.
        int size = 5 + meshTexturedSolidBatches.size() + batches.size() + meshTexturedAdditiveBatches.size()
                + repeatingRibbonBatches.size() + repeatingAdditiveRibbonBatches.size();
        if (drawOrder == null || drawOrder.length != size) {
            var order = new ArrayList<QuadBatch>(size);
            order.add(untexturedMeshSolid);
            order.addAll(meshTexturedSolidBatches.values());
            order.add(untexturedAlpha);
            order.add(untexturedAlphaCapsule);
            order.addAll(batches.values());
            order.addAll(repeatingRibbonBatches.values());
            order.addAll(meshTexturedAdditiveBatches.values());
            order.addAll(repeatingAdditiveRibbonBatches.values());
            order.add(untexturedAdditive);
            order.add(untexturedAdditiveCapsule);
            drawOrder = order.toArray(QuadBatch[]::new);
        }
        return drawOrder;
    }

    void begin(CameraRenderState state) {
        begin(state, null);
    }

    void begin(CameraRenderState state, VfxFrameBudget budget) {
        frame = budget;
        camera = state.pos;
        state.orientation.transform(right.set(1, 0, 0));
        state.orientation.transform(up.set(0, 1, 0));
        for (QuadBatch batch : drawBatches()) {
            batch.vertexCount = 0;
            batch.droppingQuad = false;
        }
        particles = billboards = planeQuads = radialQuads = particleTrailQuads = ribbonQuads = beamQuads = arcQuads = distortionQuads = volumeQuads = meshQuads = 0;
        for (int i = 0; i < gpuMeshDrawCount; i++) {
            gpuMeshDraws[i].mesh = null;
            gpuMeshDraws[i].texture = null;
            gpuMeshDraws[i].dissolveSpec = null;
        }
        for (int i = 0; i < raymarchVolumeCount; i++) raymarchVolumeDraws[i].spec = null;
        batchVertices = 0;
        droppedVertices = 0;
        gpuMeshDrawCount = 0;
        gpuMeshQuads = 0;
        gpuTexturedQuads = 0;
        distortionDrawCount = 0;
        softVolumeQuadCount = 0;
        raymarchVolumeCount = 0;
        cameraSortDistSq = 0.0;
        hasDynamicLight = false;
    }

    void setDynamicLight(double x, double y, double z, float radius, int argb) {
        this.hasDynamicLight = true;
        this.dynLightX = x;
        this.dynLightY = y;
        this.dynLightZ = z;
        this.dynLightRadius = radius;
        this.dynLightArgb = argb;
    }

    boolean hasDynamicLight() { return hasDynamicLight; }
    double dynLightX() { return dynLightX; }
    double dynLightY() { return dynLightY; }
    double dynLightZ() { return dynLightZ; }
    float dynLightRadius() { return dynLightRadius; }
    int dynLightArgb() { return dynLightArgb; }

    void setCameraSortDistanceSq(double distSq) {
        this.cameraSortDistSq = distSq;
    }

    double cameraSortDistanceSq() {
        return cameraSortDistSq;
    }

    public int count() {
        return particles + billboards + planeQuads + radialQuads + particleTrailQuads + ribbonQuads + beamQuads + arcQuads + distortionQuads + volumeQuads + meshQuads;
    }

    public int droppedQuads() {
        return droppedVertices / 4;
    }

    public int batchVertexCount() {
        return batchVertices;
    }

    public boolean hasGeometry() {
        return batchVertices > 0 || gpuMeshDrawCount > 0
                || distortionDrawCount > 0 || softVolumeQuadCount > 0 || raymarchVolumeCount > 0;
    }

    boolean canBatch(int vertices) {
        return vertices <= MAX_VERTICES_PER_EFFECT - batchVertices && (frame == null || frame.fits(vertices));
    }

    int remainingVolumeQuads(boolean soft) {
        int remaining = soft ? MAX_SOFT_VOLUME_QUADS_PER_EFFECT - softVolumeQuadCount
                : (MAX_VERTICES_PER_EFFECT - batchVertices) / 4;
        return frame == null ? remaining : Math.min(remaining, frame.remainingQuads(soft));
    }

    // Preflight whole shapes before expensive transforms. QuadBatch charges the actual vertices.
    private boolean canEmitShape(int vertices) {
        if (canBatch(vertices)) return true;
        droppedVertices += vertices;
        return false;
    }

    public int texturedQuads() {
        int total = gpuTexturedQuads;
        for (QuadBatch batch : drawBatches()) {
            if (batch.textured) total += batch.vertexCount / 4;
        }
        return total;
    }

    boolean billboard(QuadBatch batch, double x, double y, double z, double width, double height,
                      double rotation, int color) {
        return billboard(batch, x, y, z, width, height, rotation, color, 0f, 0f, 1f, 1f);
    }

    boolean billboard(QuadBatch batch, double x, double y, double z, double width, double height,
                      double rotation, int color, float u0, float v0, float u1, float v1) {
        if (width <= 0 || height <= 0 || ARGB.alpha(color) == 0) return false;
        double cos = Math.cos(rotation), sin = Math.sin(rotation);
        double rx = (right.x * cos + up.x * sin) * width * .5;
        double ry = (right.y * cos + up.y * sin) * width * .5;
        double rz = (right.z * cos + up.z * sin) * width * .5;
        double ux = (up.x * cos - right.x * sin) * height * .5;
        double uy = (up.y * cos - right.y * sin) * height * .5;
        double uz = (up.z * cos - right.z * sin) * height * .5;
        appendQuadRect(batch, x, y, z, rx, ry, rz, ux, uy, uz, u0, v0, u1, v1, color);
        return true;
    }

    void plane(QuadBatch batch, double x, double y, double z,
               double width, double height, double[] basis, int offset, int color) {
        if (width <= 0 || height <= 0 || ARGB.alpha(color) == 0) return;
        double halfWidth = width * .5, halfHeight = height * .5;
        double rx = basis[offset] * halfWidth, ry = basis[offset + 1] * halfWidth, rz = basis[offset + 2] * halfWidth;
        double ux = basis[offset + 3] * halfHeight, uy = basis[offset + 4] * halfHeight, uz = basis[offset + 5] * halfHeight;
        double facing = (ry * uz - rz * uy) * (camera.x - x)
                + (rz * ux - rx * uz) * (camera.y - y)
                + (rx * uy - ry * ux) * (camera.z - z);
        // Keep emissive lighting consistent on both sides while preserving the texture orientation.
        if (facing < 0) {
            appendQuad(batch, x, y, z, -rx, -ry, -rz, ux, uy, uz, 1, color);
        } else {
            appendQuad(batch, x, y, z, rx, ry, rz, ux, uy, uz, 0, color);
        }
        planeQuads++;
    }

    /** Appends an arbitrary world-space textured/colored quad (camera-relative, zero allocation). */
    void texturedQuad(QuadBatch batch,
                      double x0, double y0, double z0, float u0, float v0, int c0,
                      double x1, double y1, double z1, float u1, float v1, int c1,
                      double x2, double y2, double z2, float u2, float v2, int c2,
                      double x3, double y3, double z3, float u3, float v3, int c3) {
        double cx = camera.x, cy = camera.y, cz = camera.z;
        batch.vertex(x0 - cx, y0 - cy, z0 - cz, c0, u0, v0);
        batch.vertex(x1 - cx, y1 - cy, z1 - cz, c1, u1, v1);
        batch.vertex(x2 - cx, y2 - cy, z2 - cz, c2, u2, v2);
        batch.vertex(x3 - cx, y3 - cy, z3 - cz, c3, u3, v3);
        planeQuads++;
    }

    /**
     * Appends an oriented 6-face 3D cuboid using right-handed unit basis (R, U, F) and directional face shading.
     * Outward faces follow CCW winding so back-face culling works properly on solid textured pipelines.
     */
    void texturedBox3D(QuadBatch batch,
                       double cx, double cy, double cz,
                       double hx, double hy, double hz,
                       double rx, double ry, double rz,
                       double ux, double uy, double uz,
                       double fx, double fy, double fz,
                       float u0, float v0, float u1, float v1,
                       int baseArgb) {
        if (hx <= 1e-5 || hy <= 1e-5 || hz <= 1e-5 || ARGB.alpha(baseArgb) == 0) return;
        double lx = cx - camera.x, ly = cy - camera.y, lz = cz - camera.z;
        double rxH = rx * hx, ryH = ry * hx, rzH = rz * hx;
        double uxH = ux * hy, uyH = uy * hy, uzH = uz * hy;
        double fxH = fx * hz, fyH = fy * hz, fzH = fz * hz;

        // 8 corners: bits (r:+1, u:+2, f:+4)
        double x000 = lx - rxH - uxH - fxH, y000 = ly - ryH - uyH - fyH, z000 = lz - rzH - uzH - fzH;
        double x100 = lx + rxH - uxH - fxH, y100 = ly + ryH - uyH - fyH, z100 = lz + rzH - uzH - fzH;
        double x010 = lx - rxH + uxH - fxH, y010 = ly - ryH + uyH - fyH, z010 = lz - rzH + uzH - fzH;
        double x110 = lx + rxH + uxH - fxH, y110 = ly + ryH + uyH - fyH, z110 = lz + rzH + uzH - fzH;
        double x001 = lx - rxH - uxH + fxH, y001 = ly - ryH - uyH + fyH, z001 = lz - rzH - uzH + fzH;
        double x101 = lx + rxH - uxH + fxH, y101 = ly + ryH - uyH + fyH, z101 = lz + rzH - uzH + fzH;
        double x011 = lx - rxH + uxH + fxH, y011 = ly - ryH + uyH + fyH, z011 = lz - rzH + uzH + fzH;
        double x111 = lx + rxH + uxH + fxH, y111 = ly + ryH + uyH + fyH, z111 = lz + rzH + uzH + fzH;

        int cTop = shadeTubeVertex(baseArgb, 0.78 + 0.22 * Math.max(0.0, uy));
        int cBot = shadeTubeVertex(baseArgb, 0.56 + 0.22 * Math.max(0.0, -uy));
        int cPosF = shadeTubeVertex(baseArgb, 0.72 + 0.22 * Math.max(0.0, fy));
        int cNegF = shadeTubeVertex(baseArgb, 0.72 + 0.22 * Math.max(0.0, -fy));
        int cPosR = shadeTubeVertex(baseArgb, 0.80 + 0.18 * Math.max(0.0, ry));
        int cNegR = shadeTubeVertex(baseArgb, 0.80 + 0.18 * Math.max(0.0, -ry));

        // +F
        batch.vertex(x001, y001, z001, cPosF, u0, v1);
        batch.vertex(x101, y101, z101, cPosF, u1, v1);
        batch.vertex(x111, y111, z111, cPosF, u1, v0);
        batch.vertex(x011, y011, z011, cPosF, u0, v0);
        // -F
        batch.vertex(x100, y100, z100, cNegF, u0, v1);
        batch.vertex(x000, y000, z000, cNegF, u1, v1);
        batch.vertex(x010, y010, z010, cNegF, u1, v0);
        batch.vertex(x110, y110, z110, cNegF, u0, v0);
        // +U (top)
        batch.vertex(x011, y011, z011, cTop, u0, v1);
        batch.vertex(x111, y111, z111, cTop, u1, v1);
        batch.vertex(x110, y110, z110, cTop, u1, v0);
        batch.vertex(x010, y010, z010, cTop, u0, v0);
        // -U (bottom)
        batch.vertex(x000, y000, z000, cBot, u0, v1);
        batch.vertex(x100, y100, z100, cBot, u1, v1);
        batch.vertex(x101, y101, z101, cBot, u1, v0);
        batch.vertex(x001, y001, z001, cBot, u0, v0);
        // +R
        batch.vertex(x101, y101, z101, cPosR, u0, v1);
        batch.vertex(x100, y100, z100, cPosR, u1, v1);
        batch.vertex(x110, y110, z110, cPosR, u1, v0);
        batch.vertex(x111, y111, z111, cPosR, u0, v0);
        // -R
        batch.vertex(x000, y000, z000, cNegR, u0, v1);
        batch.vertex(x001, y001, z001, cNegR, u1, v1);
        batch.vertex(x011, y011, z011, cNegR, u1, v0);
        batch.vertex(x010, y010, z010, cNegR, u0, v0);
        meshQuads += 6;
    }

    private void appendQuad(QuadBatch batch, double x, double y, double z,
                            double rx, double ry, double rz, double ux, double uy, double uz, float leftU, int color) {
        appendQuadRect(batch, x, y, z, rx, ry, rz, ux, uy, uz, leftU, 0f, 1f - leftU, 1f, color);
    }

    private void appendQuadRect(QuadBatch batch, double x, double y, double z,
                                double rx, double ry, double rz, double ux, double uy, double uz,
                                float u0, float v0, float u1, float v1, int color) {
        x -= camera.x;
        y -= camera.y;
        z -= camera.z;
        batch.vertex(x - rx - ux, y - ry - uy, z - rz - uz, color, u0, v1);
        batch.vertex(x + rx - ux, y + ry - uy, z + rz - uz, color, u1, v1);
        batch.vertex(x + rx + ux, y + ry + uy, z + rz + uz, color, u1, v0);
        batch.vertex(x - rx + ux, y - ry + uy, z - rz + uz, color, u0, v0);
    }

    void radial(double x, double y, double z, double width, double height, double innerRatio,
                double[] basis, int offset, int argb, boolean additive) {
        if (width <= 0 || height <= 0 || ARGB.alpha(argb) == 0) return;
        x -= camera.x;
        y -= camera.y;
        z -= camera.z;
        int stride = frame == null ? 1 : frame.radialStride(Math.max(width, height),
                x * x + y * y + z * z, innerRatio != 0);
        int segments = RADIAL_SEGMENTS / stride;
        if (!canEmitShape(segments * 8)) return;
        if (stride > 1) frame.recordSimplifiedRadial();
        double rx = (basis == null ? right.x : basis[offset]) * width * 0.5;
        double ry = (basis == null ? right.y : basis[offset + 1]) * width * 0.5;
        double rz = (basis == null ? right.z : basis[offset + 2]) * width * 0.5;
        double ux = (basis == null ? up.x : basis[offset + 3]) * height * 0.5;
        double uy = (basis == null ? up.y : basis[offset + 4]) * height * 0.5;
        double uz = (basis == null ? up.z : basis[offset + 5]) * height * 0.5;
        var batch = batch(null, additive);
        boolean disc = innerRatio == 0;
        double crest = disc ? 0.47 : innerRatio + (1 - innerRatio) * 0.64;
        int highlight = ARGB.srgbLerp(disc ? 0.85F : 0.48F, argb, (argb & 0xFF000000) | 0xFFFFFF);
        int rimColor = disc ? argb : highlight;
        int fadeColor = rimColor & 0xFFFFFF;
        int innerColor = disc ? highlight : fadeColor;
        int step = stride * 2;
        for (int i = 0; i < RADIAL_DIRECTIONS.length - 2; i += step) {
            double c0 = RADIAL_DIRECTIONS[i], s0 = RADIAL_DIRECTIONS[i + 1];
            double c1 = RADIAL_DIRECTIONS[i + step], s1 = RADIAL_DIRECTIONS[i + step + 1];
            double dx0 = rx * c0 + ux * s0, dy0 = ry * c0 + uy * s0, dz0 = rz * c0 + uz * s0;
            double dx1 = rx * c1 + ux * s1, dy1 = ry * c1 + uy * s1, dz1 = rz * c1 + uz * s1;
            batch.vertex(x + dx0 * innerRatio, y + dy0 * innerRatio, z + dz0 * innerRatio, innerColor, 0, 0);
            batch.vertex(x + dx0 * crest, y + dy0 * crest, z + dz0 * crest, rimColor, 0, 0);
            batch.vertex(x + dx1 * crest, y + dy1 * crest, z + dz1 * crest, rimColor, 0, 0);
            batch.vertex(x + dx1 * innerRatio, y + dy1 * innerRatio, z + dz1 * innerRatio, innerColor, 0, 0);
            batch.vertex(x + dx0 * crest, y + dy0 * crest, z + dz0 * crest, rimColor, 0, 0);
            batch.vertex(x + dx0, y + dy0, z + dz0, fadeColor, 0, 0);
            batch.vertex(x + dx1, y + dy1, z + dz1, fadeColor, 0, 0);
            batch.vertex(x + dx1 * crest, y + dy1 * crest, z + dz1 * crest, rimColor, 0, 0);
        }
        radialQuads += segments * 2;
    }

    /** Zero-allocation sharp-outer inward band whose outer edge equals {@code outerRadius} exactly. */
    void inwardRingBand(double x, double y, double z, double outerRadius, double bandWidth,
                        double[] basis, int offset, int rimArgb, int fillArgb) {
        if (outerRadius <= 0.0) return;
        double innerR = Math.max(0.02, outerRadius - Math.max(0.04, bandWidth));
        double rx0 = basis == null ? right.x : basis[offset];
        double ry0 = basis == null ? right.y : basis[offset + 1];
        double rz0 = basis == null ? right.z : basis[offset + 2];
        double ux0 = basis == null ? up.x : basis[offset + 3];
        double uy0 = basis == null ? up.y : basis[offset + 4];
        double uz0 = basis == null ? up.z : basis[offset + 5];
        double lx = x - camera.x, ly = y - camera.y, lz = z - camera.z;

        var batch = batch(null, false);
        int innerColor = (rimArgb & 0xFFFFFF) | 0x38000000;
        boolean hasRim = ARGB.alpha(rimArgb) != 0;
        boolean hasFill = ARGB.alpha(fillArgb) != 0;
        for (int i = 0; i < RADIAL_DIRECTIONS.length - 2; i += 2) {
            double c0 = RADIAL_DIRECTIONS[i], s0 = RADIAL_DIRECTIONS[i + 1];
            double c1 = RADIAL_DIRECTIONS[i + 2], s1 = RADIAL_DIRECTIONS[i + 3];
            double dx0 = rx0 * c0 + ux0 * s0, dy0 = ry0 * c0 + uy0 * s0, dz0 = rz0 * c0 + uz0 * s0;
            double dx1 = rx0 * c1 + ux0 * s1, dy1 = ry0 * c1 + uy0 * s1, dz1 = rz0 * c1 + uz0 * s1;
            if (hasRim) {
                batch.vertex(lx + dx0 * innerR, ly + dy0 * innerR, lz + dz0 * innerR, innerColor, 0, 0);
                batch.vertex(lx + dx0 * outerRadius, ly + dy0 * outerRadius, lz + dz0 * outerRadius, rimArgb, 0, 0);
                batch.vertex(lx + dx1 * outerRadius, ly + dy1 * outerRadius, lz + dz1 * outerRadius, rimArgb, 0, 0);
                batch.vertex(lx + dx1 * innerR, ly + dy1 * innerR, lz + dz1 * innerR, innerColor, 0, 0);
                radialQuads++;
            }
            if (hasFill) {
                batch.vertex(lx, ly, lz, fillArgb, 0, 0);
                batch.vertex(lx + dx0 * innerR, ly + dy0 * innerR, lz + dz0 * innerR, fillArgb, 0, 0);
                batch.vertex(lx + dx1 * innerR, ly + dy1 * innerR, lz + dz1 * innerR, fillArgb, 0, 0);
                batch.vertex(lx, ly, lz, fillArgb, 0, 0);
                radialQuads++;
            }
        }
    }

    /** The CPU slicer already subtracted the camera before packing these vertices. */
    void volumeQuadRelative(QuadBatch batch,
                            float x0, float y0, float z0, int c0,
                            float x1, float y1, float z1, int c1,
                            float x2, float y2, float z2, int c2,
                            float x3, float y3, float z3, int c3) {
        batch.vertex(x0, y0, z0, c0, 0, 0);
        batch.vertex(x1, y1, z1, c1, 1, 0);
        batch.vertex(x2, y2, z2, c2, 1, 1);
        batch.vertex(x3, y3, z3, c3, 0, 1);
        volumeQuads++;
    }

    /** Queues a camera-relative smoke quad for the depth-aware {@link SoftVolumePipeline} pass. */
    void softVolumeQuadRelative(float x0, float y0, float z0, int c0,
                                float x1, float y1, float z1, int c1,
                                float x2, float y2, float z2, int c2,
                                float x3, float y3, float z3, int c3) {
        if (softVolumeQuadCount >= MAX_SOFT_VOLUME_QUADS_PER_EFFECT || (frame != null && !frame.trySoftQuad())) {
            droppedVertices += 4;
            return;
        }
        int neededPos = (softVolumeQuadCount + 1) * 12;
        if (neededPos > softVolumePos.length) {
            int newCap = Math.min(MAX_SOFT_VOLUME_QUADS_PER_EFFECT, Math.max(softVolumeQuadCount * 2, 64));
            softVolumePos = Arrays.copyOf(softVolumePos, newCap * 12);
            softVolumeCol = Arrays.copyOf(softVolumeCol, newCap * 4);
        }
        int p = softVolumeQuadCount * 12;
        softVolumePos[p]      = x0;
        softVolumePos[p + 1]  = y0;
        softVolumePos[p + 2]  = z0;
        softVolumePos[p + 3]  = x1;
        softVolumePos[p + 4]  = y1;
        softVolumePos[p + 5]  = z1;
        softVolumePos[p + 6]  = x2;
        softVolumePos[p + 7]  = y2;
        softVolumePos[p + 8]  = z2;
        softVolumePos[p + 9]  = x3;
        softVolumePos[p + 10] = y3;
        softVolumePos[p + 11] = z3;
        int c = softVolumeQuadCount * 4;
        softVolumeCol[c]     = c0;
        softVolumeCol[c + 1] = c1;
        softVolumeCol[c + 2] = c2;
        softVolumeCol[c + 3] = c3;
        softVolumeQuadCount++;
        volumeQuads++;
    }

    void skipParticleMesh(int quads) {
        droppedVertices += quads * 4;
        frame.noteLimited();
    }

    void noteVolumeTruncation() {
        droppedVertices += 4;
        if (frame != null) frame.noteLimited();
    }

    int softVolumeQuadCount() {
        return softVolumeQuadCount;
    }

    float[] softVolumePositions() {
        return softVolumePos;
    }

    int[] softVolumeColors() {
        return softVolumeCol;
    }

    boolean raymarchVolume(
            dev.runrender.model.VisualSpec.VolumeSmoke spec,
            double x, double y, double z,
            double sx, double sy, double sz,
            double[] basis, int offset,
            double lifeProgress, double timeSec
    ) {
        if (spec == null) return false;
        double lifeDensity = spec.densityOverLife().sample(lifeProgress);
        // An already invisible envelope is handled without drawing; false requests slices.
        if (lifeDensity <= 1e-4) return true;
        if (frame != null && !frame.tryRaymarchVolume()) return false;
        if (raymarchVolumeCount == raymarchVolumeDraws.length) {
            int oldLen = raymarchVolumeDraws.length;
            raymarchVolumeDraws = Arrays.copyOf(raymarchVolumeDraws, oldLen * 2);
            for (int i = oldLen; i < raymarchVolumeDraws.length; i++) {
                raymarchVolumeDraws[i] = new RaymarchVolumeDraw();
            }
        }
        RaymarchVolumeDraw d = raymarchVolumeDraws[raymarchVolumeCount++];
        d.spec = spec;
        d.relX = (float) (x - camera.x);
        d.relY = (float) (y - camera.y);
        d.relZ = (float) (z - camera.z);
        d.sx = sx;
        d.sy = sy;
        d.sz = sz;
        for (int k = 0; k < 9; k++) {
            d.basis[k] = (float) basis[offset + k];
        }
        d.lifeProgress = lifeProgress;
        d.lifeDensity = lifeDensity;
        d.timeSec = timeSec;
        volumeQuads += VfxFrameBudget.RAYMARCH_QUADS;
        return true;
    }

    int raymarchVolumeCount() {
        return raymarchVolumeCount;
    }

    RaymarchVolumeDraw raymarchVolumeDraw(int index) {
        return raymarchVolumeDraws[index];
    }

    static final class RaymarchVolumeDraw {
        dev.runrender.model.VisualSpec.VolumeSmoke spec;
        float relX, relY, relZ;
        double sx, sy, sz;
        final float[] basis = new float[9];
        double lifeProgress, lifeDensity;
        double timeSec;
    }

    void beginStrip() {
        beginStrip(0.0f);
    }

    void beginStrip(float tileLength) {
        stripSize = 0;
        stripTileLength = Math.max(0.0f, tileLength);
        stripTwistRadians = 0;
        stripUvOffset = 0;
        stripBoundedSlashUv = false;
    }

    void beginAnimatedRibbon(float tileLength, float twistDegreesPerBlock,
                             float scrollPerSecond, double time, boolean boundedSlashUv) {
        // New ribbons are indexed by arc length, so tail drops cannot slide the texture.
        beginStrip(tileLength > 1e-4f ? tileLength : 1.0f);
        stripTwistRadians = Math.toRadians(twistDegreesPerBlock);
        double displacement = -scrollPerSecond * time;
        stripUvOffset = (float) (displacement - Math.floor(displacement));
        stripBoundedSlashUv = boundedSlashUv;
    }

    void stripPoint(double x, double y, double z, double width, int color) {
        stripPoint(x, y, z, width, color, 0.0f, 1.0f, 0.0f, 0.0, 0.85f);
    }

    void stripPoint(double x, double y, double z, double width, int color, float heat) {
        stripPoint(x, y, z, width, color, 0.0f, 1.0f, 0.0f, 0.0, heat);
    }

    void stripPoint(double x, double y, double z, double width, int color, float nx, float ny, float nz) {
        stripPoint(x, y, z, width, color, nx, ny, nz, 0.0, 0.85f);
    }

    void stripPoint(double x, double y, double z, double width, int color, float nx, float ny, float nz, double arcDist) {
        stripPoint(x, y, z, width, color, nx, ny, nz, arcDist, 0.85f);
    }

    private void stripPoint(double x, double y, double z, double width, int color,
                            float nx, float ny, float nz, double arcDist, float heat) {
        x -= camera.x;
        y -= camera.y;
        z -= camera.z;
        int i = stripSize * 7;
        if (stripSize > 0) {
            double dx = x - strip[i - 7], dy = y - strip[i - 6], dz = z - strip[i - 5];
            if (dx * dx + dy * dy + dz * dz < 1e-12) return;
        }
        if (stripSize == stripColors.length) {
            stripColors = Arrays.copyOf(stripColors, stripColors.length * 2);
            stripHeat = Arrays.copyOf(stripHeat, stripColors.length);
            strip = Arrays.copyOf(strip, stripColors.length * 7);
            stripNormals = Arrays.copyOf(stripNormals, stripColors.length * 3);
            stripDist = Arrays.copyOf(stripDist, stripColors.length);
        }
        int ni = stripSize * 3;
        stripNormals[ni] = nx;
        stripNormals[ni + 1] = ny;
        stripNormals[ni + 2] = nz;
        stripDist[stripSize] = arcDist;
        stripHeat[stripSize] = Math.clamp(heat, 0.0f, 1.0f);
        strip[i] = x;
        strip[i + 1] = y;
        strip[i + 2] = z;
        strip[i + 3] = width;
        stripColors[stripSize++] = color;
    }

    int finishStrip(QuadBatch batch) {
        return finishStrip(batch, false);
    }

    int finishSurfaceStrip(QuadBatch batch) {
        return finishStrip(batch, true);
    }

    private int finishStrip(QuadBatch batch, boolean surfaceAligned) {
        if (!computeStripOffsets(surfaceAligned)) return 0;
        int start = batch.vertexCount;
        for (int row = 0; row < stripSize - 1; row++) {
            if (ARGB.alpha(stripColors[row]) == 0 && ARGB.alpha(stripColors[row + 1]) == 0) continue;
            edge(batch, row, -1);
            edge(batch, row, 1);
            edge(batch, row + 1, 1);
            edge(batch, row + 1, -1);
        }
        return (batch.vertexCount - start) / 4;
    }

    /** Two perpendicular, camera-independent planes following a minimal-rotation tangent frame. */
    int finishCrossStrip(QuadBatch batch) {
        if (stripSize < 2) return 0;
        int steps = Math.min(stripSize - 1, RibbonSpline.MAX_OUTPUT_POINTS - 1);
        int prevRow = 0;
        int start = batch.vertexCount;
        for (int k = 0; k <= steps; k++) {
            int row = (int) ((long) k * (stripSize - 1) / steps);
            int i = row * 7;
            if (!computeStripTangent(row)) {
                if (k == 0) tangent.set(0, 0, 1);
                else tangent.set(crossPreviousTangent);
            }
            if (k == 0) {
                int ni = row * 3;
                tangent.cross(stripNormals[ni], stripNormals[ni + 1], stripNormals[ni + 2], side);
            } else {
                side.set(previousSide);
                // Rodrigues, in its dot/cross form: shortest rotation from old tangent to new.
                double dot = crossPreviousTangent.dot(tangent);
                if (dot > -0.999999) {
                    crossPreviousTangent.cross(tangent, crossAxis);
                    crossAxis.cross(previousSide, crossBend);
                    side.add(crossBend);
                    crossAxis.cross(crossBend, crossBend).mul(1 / (1 + dot));
                    side.add(crossBend);
                }
                double projected = side.dot(tangent);
                side.sub(tangent.x * projected, tangent.y * projected, tangent.z * projected);
            }
            if (side.lengthSquared() < 1e-10) {
                if (Math.abs(tangent.y) < 0.95) tangent.cross(0, 1, 0, side);
                else tangent.cross(1, 0, 0, side);
            }
            side.normalize();
            previousSide.set(side);
            crossPreviousTangent.set(tangent);
            twistStripSide(row);
            tangent.cross(side, tubeBinormal);
            double half = Math.max(0, 0.5 * strip[i + 3]);
            side.mul(half);
            tubeBinormal.mul(half);

            if (k > 0 && (ARGB.alpha(stripColors[prevRow]) != 0 || ARGB.alpha(stripColors[row]) != 0)) {
                if (canEmitShape(8)) {
                    crossQuad(batch, prevRow, row, crossPreviousA, side);
                    crossQuad(batch, prevRow, row, crossPreviousB, tubeBinormal);
                } else {
                    // Both planes of the failed pair were counted by canEmitShape.
                    // Later visible pairs also cannot fit; count them without geometry work.
                    for (int next = k + 1; next <= steps; next++) {
                        int nextRow = (int) ((long) next * (stripSize - 1) / steps);
                        if (ARGB.alpha(stripColors[row] | stripColors[nextRow]) != 0) droppedVertices += 8;
                        row = nextRow;
                    }
                    break;
                }
            }
            crossPreviousA.set(side);
            crossPreviousB.set(tubeBinormal);
            prevRow = row;
        }
        return (batch.vertexCount - start) / 4;
    }

    private void crossQuad(QuadBatch batch, int prev, int next, Vector3d a, Vector3d b) {
        int p = prev * 7, q = next * 7;
        float v0 = stripV(prev), v1 = stripV(next);
        batch.vertex(strip[p] - a.x, strip[p + 1] - a.y, strip[p + 2] - a.z, stripColors[prev], 0, v0);
        batch.vertex(strip[p] + a.x, strip[p + 1] + a.y, strip[p + 2] + a.z, stripColors[prev], 1, v0);
        batch.vertex(strip[q] + b.x, strip[q + 1] + b.y, strip[q + 2] + b.z, stripColors[next], 1, v1);
        batch.vertex(strip[q] - b.x, strip[q + 1] - b.y, strip[q + 2] - b.z, stripColors[next], 0, v1);
    }

    int finishGlowStrip(QuadBatch batch, double coreRatio) {
        return finishGlowStrip(batch, coreRatio, false);
    }

    int finishSurfaceGlowStrip(QuadBatch batch, double coreRatio) {
        return finishGlowStrip(batch, coreRatio, true);
    }

    /**
     * Joint-safe 3D electric arc renderer: draws each segment independently with rounded hemispherical
     * capsule joints (eliminating miter pinch and bow-tie twists at sharp lightning elbows),
     * heat-driven incandescent core cooling, and a 3D perpendicular cross-plane for main/head-on bolts.
     */
    int finishArcStrip(boolean additive, double coreRatio, double glowRatio, int branchDepth) {
        if (stripSize < 2) return 0;
        boolean useCapsules = ArcGlowTextures.ensureRegistered();
        QuadBatch coronaBatch = useCapsules ? batch(ArcGlowTextures.TEX_CORONA, additive) : batch(null, additive);
        QuadBatch coreBatch = useCapsules ? batch(ArcGlowTextures.TEX_CORE, additive) : coronaBatch;

        double coreMul = Math.clamp(0.70 + coreRatio * 0.85, 0.75, 1.55);
        double coronaMul = Math.clamp(glowRatio, 1.25, 14.0);
        int quads = 0;

        for (int row = 0; row < stripSize - 1; row++) {
            int c0 = stripColors[row], c1 = stripColors[row + 1];
            int a0 = ARGB.alpha(c0), a1 = ARGB.alpha(c1);
            if (a0 == 0 && a1 == 0) continue;

            int i0 = row * 7, i1 = (row + 1) * 7;
            double ax = strip[i0], ay = strip[i0 + 1], az = strip[i0 + 2];
            double bx = strip[i1], by = strip[i1 + 1], bz = strip[i1 + 2];
            double dx = bx - ax, dy = by - ay, dz = bz - az;
            double segLenSq = dx * dx + dy * dy + dz * dz;
            if (segLenSq < 1e-10) continue;
            double segLen = Math.sqrt(segLenSq);
            double invLen = 1.0 / segLen;
            dx *= invLen;
            dy *= invLen;
            dz *= invLen;

            // Camera-to-midpoint direction (strip points are already camera-relative)
            double mx = (ax + bx) * 0.5, my = (ay + by) * 0.5, mz = (az + bz) * 0.5;
            double mLen = Math.hypot(Math.hypot(mx, my), mz);
            double vx, vy, vz;
            if (mLen > 1e-6) {
                vx = -mx / mLen;
                vy = -my / mLen;
                vz = -mz / mLen;
            } else {
                vx = 0.0;
                vy = 1.0;
                vz = 0.0;
            }
            double viewDot = Math.abs(dx * vx + dy * vy + dz * vz);
            boolean cross = branchDepth == 0 || viewDot > 0.70;
            int segmentQuads = (useCapsules ? 2 : 4) + (cross ? 1 : 0);
            if (!canEmitShape(segmentQuads * 4)) break;

            // Segment-local camera-perpendicular side vector (immune to miter bow-tie flips)
            double sx = dy * vz - dz * vy;
            double sy = dz * vx - dx * vz;
            double sz = dx * vy - dy * vx;
            double sLen = Math.hypot(Math.hypot(sx, sy), sz);
            if (sLen < 1e-5) {
                if (Math.abs(dy) < 0.94) {
                    sx = -dz; sy = 0.0; sz = dx;
                } else {
                    sx = 1.0; sy = 0.0; sz = 0.0;
                }
                sLen = Math.hypot(Math.hypot(sx, sy), sz);
            }
            sx /= sLen;
            sy /= sLen;
            sz /= sLen;

            // 3D orthogonal depth plane normal perpendicular to both bolt axis D and side S
            double nx = dy * sz - dz * sy;
            double ny = dz * sx - dx * sz;
            double nz = dx * sy - dy * sx;

            double coreHalf0 = Math.max(0.0025, strip[i0 + 3] * 0.5 * coreMul);
            double coreHalf1 = Math.max(0.0025, strip[i1 + 3] * 0.5 * coreMul);
            double coronaHalf0 = coreHalf0 * coronaMul;
            double coronaHalf1 = coreHalf1 * coronaMul;

            float h0 = stripHeat[row];
            float h1 = stripHeat[row + 1];
            int white0 = (c0 & 0xFF000000) | 0xFFFFFF;
            int white1 = (c1 & 0xFF000000) | 0xFFFFFF;

            // Heat drives core incandescence: blinding white during return stroke, saturated electric hue during afterglow
            int coreCol0 = withAlpha(ARGB.srgbLerp(h0 * 0.94F, c0, white0), Math.round(a0 * (0.42F + 0.58F * h0)));
            int coreCol1 = withAlpha(ARGB.srgbLerp(h1 * 0.94F, c1, white1), Math.round(a1 * (0.42F + 0.58F * h1)));
            float coronaScale = branchDepth == 0 ? 0.52F : (branchDepth == 1 ? 0.44F : 0.36F);
            int coronaCol0 = withAlpha(ARGB.srgbLerp(h0 * 0.22F, c0, white0), Math.round(a0 * (coronaScale + 0.16F * h0)));
            int coronaCol1 = withAlpha(ARGB.srgbLerp(h1 * 0.22F, c1, white1), Math.round(a1 * (coronaScale + 0.16F * h1)));

            if (useCapsules) {
                double capC0 = coronaHalf0 * 0.85, capC1 = coronaHalf1 * 0.85;
                emitArcCapsuleQuad(coronaBatch, ax, ay, az, bx, by, bz, dx, dy, dz, sx, sy, sz,
                        coronaHalf0, coronaHalf1, capC0, capC1, coronaCol0, coronaCol1);
                quads++;

                double capI0 = coreHalf0 * 0.88, capI1 = coreHalf1 * 0.88;
                emitArcCapsuleQuad(coreBatch, ax, ay, az, bx, by, bz, dx, dy, dz, sx, sy, sz,
                        coreHalf0, coreHalf1, capI0, capI1, coreCol0, coreCol1);
                quads++;

                // True 3D depth cross-plane on main trunks and near head-on view angles
                if (cross) {
                    float crossMul = (float) Math.clamp(0.45 + 0.55 * viewDot, 0.45, 1.0);
                    int cross0 = withAlpha(coreCol0, Math.round(ARGB.alpha(coreCol0) * crossMul));
                    int cross1 = withAlpha(coreCol1, Math.round(ARGB.alpha(coreCol1) * crossMul));
                    emitArcCapsuleQuad(coreBatch, ax, ay, az, bx, by, bz, dx, dy, dz, nx, ny, nz,
                            coreHalf0 * 0.95, coreHalf1 * 0.95, capI0, capI1, cross0, cross1);
                    quads++;
                }
            } else {
                // Headless/untextured fallback: 4 independent feathered bands per segment (zero bow-tie)
                int outer0 = c0 & 0xFFFFFF;
                int outer1 = c1 & 0xFFFFFF;
                int mid0 = withAlpha(ARGB.srgbLerp(h0 * 0.35F, c0, white0), Math.round(a0 * 0.55F));
                int mid1 = withAlpha(ARGB.srgbLerp(h1 * 0.35F, c1, white1), Math.round(a1 * 0.55F));
                double cap0 = coreHalf0 * 0.45, cap1 = coreHalf1 * 0.45;
                double p0x = ax - dx * cap0, p0y = ay - dy * cap0, p0z = az - dz * cap0;
                double p1x = bx + dx * cap1, p1y = by + dy * cap1, p1z = bz + dz * cap1;
                emitArcBandQuad(coronaBatch, p0x, p0y, p0z, p1x, p1y, p1z, sx, sy, sz, -coronaHalf0, -coreHalf0, -coronaHalf1, -coreHalf1, outer0, mid0, outer1, mid1);
                emitArcBandQuad(coronaBatch, p0x, p0y, p0z, p1x, p1y, p1z, sx, sy, sz, -coreHalf0, 0.0, -coreHalf1, 0.0, mid0, coreCol0, mid1, coreCol1);
                emitArcBandQuad(coronaBatch, p0x, p0y, p0z, p1x, p1y, p1z, sx, sy, sz, 0.0, coreHalf0, 0.0, coreHalf1, coreCol0, mid0, coreCol1, mid1);
                emitArcBandQuad(coronaBatch, p0x, p0y, p0z, p1x, p1y, p1z, sx, sy, sz, coreHalf0, coronaHalf0, coreHalf1, coronaHalf1, mid0, outer0, mid1, outer1);
                quads += 4;
                if (cross) {
                    emitArcBandQuad(coronaBatch, p0x, p0y, p0z, p1x, p1y, p1z, nx, ny, nz, -coreHalf0, coreHalf0, -coreHalf1, coreHalf1, mid0, mid0, mid1, mid1);
                    quads++;
                }
            }
        }
        return quads;
    }

    private static void emitArcCapsuleQuad(
            QuadBatch batch,
            double ax, double ay, double az, double bx, double by, double bz,
            double dx, double dy, double dz,
            double sx, double sy, double sz,
            double half0, double half1, double cap0, double cap1,
            int col0, int col1
    ) {
        double p0x = ax - dx * cap0, p0y = ay - dy * cap0, p0z = az - dz * cap0;
        double p1x = bx + dx * cap1, p1y = by + dy * cap1, p1z = bz + dz * cap1;
        batch.vertex(p0x - sx * half0, p0y - sy * half0, p0z - sz * half0, col0, 0.0f, 0.0f);
        batch.vertex(p0x + sx * half0, p0y + sy * half0, p0z + sz * half0, col0, 1.0f, 0.0f);
        batch.vertex(p1x + sx * half1, p1y + sy * half1, p1z + sz * half1, col1, 1.0f, 1.0f);
        batch.vertex(p1x - sx * half1, p1y - sy * half1, p1z - sz * half1, col1, 0.0f, 1.0f);
    }

    private static void emitArcBandQuad(
            QuadBatch batch,
            double p0x, double p0y, double p0z, double p1x, double p1y, double p1z,
            double sx, double sy, double sz,
            double off0L, double off0R, double off1L, double off1R,
            int c0L, int c0R, int c1L, int c1R
    ) {
        batch.vertex(p0x + sx * off0L, p0y + sy * off0L, p0z + sz * off0L, c0L, 0.0f, 0.0f);
        batch.vertex(p0x + sx * off0R, p0y + sy * off0R, p0z + sz * off0R, c0R, 1.0f, 0.0f);
        batch.vertex(p1x + sx * off1R, p1y + sy * off1R, p1z + sz * off1R, c1R, 1.0f, 1.0f);
        batch.vertex(p1x + sx * off1L, p1y + sy * off1L, p1z + sz * off1L, c1L, 0.0f, 1.0f);
    }

    /** Extrudes the current strip as a 3D closed tubular mesh along parallel-transport frames. */
    int finishTubeStrip(QuadBatch batch, int sides) {
        return finishTubeStrip(batch, sides, 0, null);
    }

    int finishTubeStrip(QuadBatch batch, int sides, int lodSourcePoints, Vector3f forward) {
        if (stripSize < 2) return 0;
        boolean lod = lodSourcePoints > 0 && forward != null && RibbonTubeLod.eligible(
                strip, stripSize, lodSourcePoints, forward.x, forward.y, forward.z);
        int n = Math.clamp(sides, 3, MAX_TUBE_SIDES);
        ensureTubeCircle(n);

        double[] pX = tubePrevX, pY = tubePrevY, pZ = tubePrevZ;
        double[] cX = tubeCurrX, cY = tubeCurrY, cZ = tubeCurrZ;
        int[] pCol = tubePrevCol, cCol = tubeCurrCol;
        double prevTx = 0, prevTy = 0, prevTz = 1;
        float prevV = 0.0f;
        int quads = 0, prevRow = -1, merged = 0;

        for (int row = 0; row < stripSize; row++) {
            int i = row * 7;
            if (!computeStripTangent(row)) {
                if (row > 0) tangent.set(prevTx, prevTy, prevTz);
                else tangent.set(0, 0, 1);
            }
            prevTx = tangent.x;
            prevTy = tangent.y;
            prevTz = tangent.z;

            if (row == 0) {
                if (Math.abs(tangent.y) < 0.95) tangent.cross(0, 1, 0, side);
                else tangent.cross(1, 0, 0, side);
            } else {
                // Parallel transport (Bishop frame) avoids 180-degree Frenet twist flips on curved paths.
                double proj = previousSide.dot(tangent);
                side.set(previousSide.x - tangent.x * proj,
                        previousSide.y - tangent.y * proj,
                        previousSide.z - tangent.z * proj);
                if (side.lengthSquared() < 1e-10) {
                    if (Math.abs(tangent.y) < 0.95) tangent.cross(0, 1, 0, side);
                    else tangent.cross(1, 0, 0, side);
                }
            }
            side.normalize();
            previousSide.set(side); // Save the untwisted frame so twist is not accumulated per row.
            // Transport through every original row. Only omit extrusion of redundant generated
            // midpoints; keep every source ring and all rows in the first and last source spans.
            if (lod && (row & 1) != 0 && row > 1 && row < stripSize - 2
                    && RibbonTubeLod.redundant(row, strip, stripColors, stripDist, stripTwistRadians, stripTileLength)) {
                continue;
            }
            twistStripSide(row);
            tangent.cross(side, tubeBinormal).normalize();

            double cx = strip[i], cy = strip[i + 1], cz = strip[i + 2];
            double radius = Math.max(0.0, strip[i + 3] * 0.5);
            int baseColor = stripColors[row];
            int alpha = baseColor & 0xFF000000;
            int red = (baseColor >>> 16) & 0xFF, green = (baseColor >>> 8) & 0xFF, blue = baseColor & 0xFF;
            for (int j = 0; j < n; j++) {
                double cos = tubeCos[j], sin = tubeSin[j];
                double nx = cos * side.x + sin * tubeBinormal.x;
                double ny = cos * side.y + sin * tubeBinormal.y;
                double nz = cos * side.z + sin * tubeBinormal.z;
                cX[j] = cx + nx * radius;
                cY[j] = cy + ny * radius;
                cZ[j] = cz + nz * radius;
                double ndotl = nx * TUBE_LIGHT_X + ny * TUBE_LIGHT_Y + nz * TUBE_LIGHT_Z;
                double twiceShade = 2.0 * Math.clamp(0.68 + 0.32 * ndotl, 0.25, 1.0);
                cCol[j] = alpha | (roundTubeChannel(red, twiceShade) << 16)
                        | (roundTubeChannel(green, twiceShade) << 8) | roundTubeChannel(blue, twiceShade);
            }
            cX[n] = cX[0];
            cY[n] = cY[0];
            cZ[n] = cZ[0];
            cCol[n] = cCol[0];

            float v = stripV(row);

            if (prevRow >= 0 && (ARGB.alpha(stripColors[prevRow]) > 0 || ARGB.alpha(baseColor) > 0)) {
                if (!canEmitShape(n * 4)) break;
                merged += row - prevRow - 1;
                float uStep = 1.0f / n;
                if (batch.reserveTubeBand(this, n * 4)) {
                    for (int j = 0; j < n; j++) {
                        float u0 = j * uStep;
                        float u1 = (j + 1) * uStep;
                        batch.writeReservedTubeVertex(pX[j], pY[j], pZ[j], pCol[j], u0, prevV);
                        batch.writeReservedTubeVertex(pX[j + 1], pY[j + 1], pZ[j + 1], pCol[j + 1], u1, prevV);
                        batch.writeReservedTubeVertex(cX[j + 1], cY[j + 1], cZ[j + 1], cCol[j + 1], u1, v);
                        batch.writeReservedTubeVertex(cX[j], cY[j], cZ[j], cCol[j], u0, v);
                    }
                    quads += n;
                } else {
                    for (int j = 0; j < n; j++) {
                        float u0 = j * uStep;
                        float u1 = (j + 1) * uStep;
                        batch.vertex(pX[j], pY[j], pZ[j], pCol[j], u0, prevV);
                        batch.vertex(pX[j + 1], pY[j + 1], pZ[j + 1], pCol[j + 1], u1, prevV);
                        batch.vertex(cX[j + 1], cY[j + 1], cZ[j + 1], cCol[j + 1], u1, v);
                        batch.vertex(cX[j], cY[j], cZ[j], cCol[j], u0, v);
                        quads++;
                    }
                }
            }

            double[] tmpX = pX; pX = cX; cX = tmpX;
            double[] tmpY = pY; pY = cY; cY = tmpY;
            double[] tmpZ = pZ; pZ = cZ; cZ = tmpZ;
            int[] tmpCol = pCol; pCol = cCol; cCol = tmpCol;
            prevV = v;
            prevRow = row;
        }
        if (merged != 0) VfxPerfMonitor.noteRibbonLodReduction(merged);
        return quads;
    }

    private void ensureTubeCircle(int sides) {
        if (cachedTubeSides == sides) return;
        cachedTubeSides = sides;
        for (int j = 0; j < sides; j++) {
            double angle = j * Math.TAU / sides;
            tubeCos[j] = Math.cos(angle);
            tubeSin[j] = Math.sin(angle);
        }
        tubeCos[sides] = 1.0;
        tubeSin[sides] = 0.0;
    }

    private boolean computeStripTangent(int row) {
        int i = row * 7;
        int before = Math.max(0, row - 1) * 7;
        int after = Math.min(stripSize - 1, row + 1) * 7;
        tangent.set(strip[after] - strip[before], strip[after + 1] - strip[before + 1], strip[after + 2] - strip[before + 2]);
        if (tangent.lengthSquared() < 1e-12) {
            tangent.set(strip[after] - strip[i], strip[after + 1] - strip[i + 1], strip[after + 2] - strip[i + 2]);
        }
        if (tangent.lengthSquared() < 1e-12) {
            tangent.set(strip[i] - strip[before], strip[i + 1] - strip[before + 1], strip[i + 2] - strip[before + 2]);
        }
        if (tangent.lengthSquared() < 1e-12 && row == 0) {
            for (int k = 1; k < stripSize; k++) {
                int ki = k * 7;
                tangent.set(strip[ki] - strip[i], strip[ki + 1] - strip[i + 1], strip[ki + 2] - strip[i + 2]);
                if (tangent.lengthSquared() >= 1e-12) break;
            }
        }
        if (tangent.lengthSquared() < 1e-12) return false;
        tangent.normalize();
        return true;
    }

    // For nonnegative channel * shade <= 255, truncating at twice the scale
    // preserves the half-bit exactly. Add it before shifting, so even a value
    // one ulp below 0.5 rounds down, just as Math.round(double) does.
    private static int roundTubeChannel(int channel, double twiceShade) {
        return ((int) (channel * twiceShade) + 1) >>> 1;
    }

    private static int shadeTubeVertex(int argb, double shade) {
        double s = Math.clamp(shade, 0.25, 1.0);
        int a = (argb >>> 24) & 0xFF;
        int r = (int) Math.round(((argb >>> 16) & 0xFF) * s);
        int g = (int) Math.round(((argb >>> 8) & 0xFF) * s);
        int b = (int) Math.round((argb & 0xFF) * s);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private int finishGlowStrip(QuadBatch batch, double coreRatio, boolean surfaceAligned) {
        if (!computeStripOffsets(surfaceAligned)) return 0;
        double core = Math.clamp(coreRatio, 0.14, 0.84);
        int quads = 0;
        int cachedRow = -1, halo0 = 0, shoulder0 = 0, spine0 = 0;
        for (int row = 0; row < stripSize - 1; row++) {
            int c0 = stripColors[row], c1 = stripColors[row + 1];
            int a0 = ARGB.alpha(c0), a1 = ARGB.alpha(c1);
            if (a0 == 0 && a1 == 0) continue;

            if (!canEmitShape(6 * 4)) break;
            int corona0 = c0 & 0xFFFFFF;
            int corona1 = c1 & 0xFFFFFF;
            // Reuse the preceding segment endpoint only for an adjacent row. Transparent gaps can skip rows.
            if (cachedRow != row) {
                int r = GLOW_LIFT[(c0 >>> 16) & 255], g = GLOW_LIFT[(c0 >>> 8) & 255], b = GLOW_LIFT[c0 & 255];
                halo0 = (Math.round(a0 * 0.34F) << 24) | glowRgb(r, g, b, 0);
                shoulder0 = (Math.round(a0 * 0.84F) << 24) | glowRgb(r, g, b, 8);
                spine0 = (c0 & 0xFF000000) | glowRgb(r, g, b, 16);
            }
            int r = GLOW_LIFT[(c1 >>> 16) & 255], g = GLOW_LIFT[(c1 >>> 8) & 255], b = GLOW_LIFT[c1 & 255];
            int halo1 = (Math.round(a1 * 0.34F) << 24) | glowRgb(r, g, b, 0);
            int shoulder1 = (Math.round(a1 * 0.84F) << 24) | glowRgb(r, g, b, 8);
            int spine1 = (c1 & 0xFF000000) | glowRgb(r, g, b, 16);

            stripQuad(batch, row, row + 1, -2.4, -1.0, corona0, halo0, corona1, halo1);
            stripQuad(batch, row, row + 1, -1.0, -core, halo0, shoulder0, halo1, shoulder1);
            stripQuad(batch, row, row + 1, -core, 0.0, shoulder0, spine0, shoulder1, spine1);
            stripQuad(batch, row, row + 1, 0.0, core, spine0, shoulder0, spine1, shoulder1);
            stripQuad(batch, row, row + 1, core, 1.0, shoulder0, halo0, shoulder1, halo1);
            stripQuad(batch, row, row + 1, 1.0, 2.4, halo0, corona0, halo1, corona1);
            halo0 = halo1;
            shoulder0 = shoulder1;
            spine0 = spine1;
            cachedRow = row + 1;
            quads += 6;
        }
        return quads;
    }

    // One entry per 8-bit channel: halo in the low byte, shoulder in the next, then spine.
    // Generate with Minecraft's lerp so channel rounding stays identical.
    private static final int[] GLOW_LIFT = glowLift();

    private static int[] glowLift() {
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) {
            table[i] = (ARGB.srgbLerp(0.06F, i, 255) & 255)
                    | ((ARGB.srgbLerp(0.46F, i, 255) & 255) << 8)
                    | ((ARGB.srgbLerp(0.92F, i, 255) & 255) << 16);
        }
        return table;
    }

    private static int glowRgb(int r, int g, int b, int shift) {
        return (((r >>> shift) & 255) << 16) | (((g >>> shift) & 255) << 8) | ((b >>> shift) & 255);
    }

    private boolean computeStripOffsets(boolean surfaceAligned) {
        if (stripSize < 2) return false;
        for (int row = 0; row < stripSize; row++) {
            int i = row * 7, before = Math.max(0, row - 1) * 7, after = Math.min(stripSize - 1, row + 1) * 7;
            tangent.set(strip[after] - strip[before], strip[after + 1] - strip[before + 1], strip[after + 2] - strip[before + 2]);
            if (tangent.lengthSquared() < 1e-12) {
                tangent.set(strip[after] - strip[i], strip[after + 1] - strip[i + 1], strip[after + 2] - strip[i + 2]);
            }
            tangent.normalize();
            if (surfaceAligned) {
                int ni = row * 3;
                tangent.cross(stripNormals[ni], stripNormals[ni + 1], stripNormals[ni + 2], side);
            } else {
                tangent.cross(-strip[i], -strip[i + 1], -strip[i + 2], side);
            }
            if (side.lengthSquared() < 1e-12) {
                if (Math.abs(tangent.y) < .95) tangent.cross(0, 1, 0, side);
                else tangent.cross(1, 0, 0, side);
            }
            side.normalize();
            if (row > 0 && side.dot(previousSide) < 0) side.negate();
            previousSide.set(side);
            twistStripSide(row);
            double half = strip[i + 3] * .5;
            strip[i + 4] = side.x * half;
            strip[i + 5] = side.y * half;
            strip[i + 6] = side.z * half;
        }
        return true;
    }

    private void twistStripSide(int row) {
        if (stripTwistRadians == 0) return;
        double radians = stripDist[row] * stripTwistRadians;
        double c = Math.cos(radians), s = Math.sin(radians);
        tangent.cross(side, tubeBinormal);
        side.set(side.x * c + tubeBinormal.x * s, side.y * c + tubeBinormal.y * s,
                side.z * c + tubeBinormal.z * s);
    }

    private float stripV(int row) {
        if (stripBoundedSlashUv) return (float) (stripDist[row] / (stripDist[row] + 3.0));
        float base = stripTileLength > 1e-4f
                ? (float) (stripDist[row] / stripTileLength)
                : (float) row / (stripSize - 1);
        // Do not wrap each vertex: interpolation across an integer boundary must flow forward.
        return stripUvOffset == 0 ? base : base + stripUvOffset;
    }

    private void edge(QuadBatch batch, int row, int sign) {
        int i = row * 7;
        float v = stripV(row);
        batch.vertex(strip[i] + sign * strip[i + 4], strip[i + 1] + sign * strip[i + 5],
                strip[i + 2] + sign * strip[i + 6], stripColors[row], sign < 0 ? 0 : 1, v);
    }

    private void stripQuad(QuadBatch batch, int r0, int r1, double fL, double fR, int c0L, int c0R, int c1L, int c1R) {
        stripVertex(batch, r0, fL, c0L);
        stripVertex(batch, r0, fR, c0R);
        stripVertex(batch, r1, fR, c1R);
        stripVertex(batch, r1, fL, c1L);
    }

    private void stripVertex(QuadBatch batch, int row, double fraction, int color) {
        int i = row * 7;
        batch.vertex(strip[i] + fraction * strip[i + 4], strip[i + 1] + fraction * strip[i + 5],
                strip[i + 2] + fraction * strip[i + 6], color, 0, 0);
    }

    private static int withAlpha(int argb, int alpha) {
        return (Math.clamp(alpha, 0, 255) << 24) | (argb & 0xFFFFFF);
    }

    void beam(QuadBatch batch, double x, double y, double z,
              double fx, double fy, double fz, double width, double length, int color) {
        int baseAlpha = ARGB.alpha(color);
        if (width <= 0 || length <= 0 || baseAlpha == 0) return;
        if (!canEmitShape((BEAM_RINGS - 1) * BEAM_SIDES * 4)) return;
        double fLen = Math.hypot(Math.hypot(fx, fy), fz);
        if (fLen < 1e-12) return;
        fx /= fLen; fy /= fLen; fz /= fLen;

        tangent.set(fx, fy, fz);
        if (Math.abs(fy) < 0.95) side.set(0, 1, 0);
        else side.set(1, 0, 0);
        side.cross(tangent, previousSide).normalize(); // U unit axis
        tangent.cross(previousSide, side); // V unit axis (U x V = F)
        double ux = previousSide.x, uy = previousSide.y, uz = previousSide.z;
        double vx = side.x, vy = side.y, vz = side.z;

        double ax = x - camera.x, ay = y - camera.y, az = z - camera.z;
        double radius = width * 0.5;
        double capR = Math.min(radius, length * 0.45);
        double normalRatio = radius / Math.max(capR, 1e-12);
        double bodySpan = length - capR * 2.0;
        int opaqueWhite = (color & 0xFF000000) | 0xFFFFFF;

        for (int r = 0; r < BEAM_RINGS; r++) {
            double axial, rad, nr, nf;
            if (r <= BEAM_CAP_RINGS) {
                double sa = BEAM_CAP_SIN[r], ca = BEAM_CAP_COS[r];
                axial = capR * (1.0 - ca);
                rad = radius * sa;
                nr = sa;
                nf = -ca * normalRatio;
            } else if (r <= BEAM_CAP_RINGS + BEAM_BODY_SEGMENTS) {
                axial = capR + bodySpan * ((double) (r - BEAM_CAP_RINGS) / BEAM_BODY_SEGMENTS);
                rad = radius;
                nr = 1.0;
                nf = 0.0;
            } else {
                int rev = BEAM_RINGS - 1 - r;
                double sa = BEAM_CAP_SIN[rev], ca = BEAM_CAP_COS[rev];
                axial = length - capR + capR * ca;
                rad = radius * sa;
                nr = sa;
                nf = ca * normalRatio;
            }

            double nLen = Math.hypot(nr, nf);
            if (nLen > 1e-12) {
                nr /= nLen;
                nf /= nLen;
            }

            double cx = ax + fx * axial, cy = ay + fy * axial, cz = az + fz * axial;
            int rowBase = r * BEAM_RING_STRIDE;
            for (int j = 0; j < BEAM_RING_STRIDE; j++) {
                double c = BEAM_CIRCLE[j * 2], s = BEAM_CIRCLE[j * 2 + 1];
                double rdx = ux * c + vx * s, rdy = uy * c + vy * s, rdz = uz * c + vz * s;
                double px = cx + rdx * rad, py = cy + rdy * rad, pz = cz + rdz * rad;
                double nx = rdx * nr + fx * nf, ny = rdy * nr + fy * nf, nz = rdz * nr + fz * nf;
                double camDist = Math.hypot(Math.hypot(px, py), pz);
                double facing = camDist < 1e-6 ? 1.0 : Math.clamp(-(nx * px + ny * py + nz * pz) / camDist, 0.0, 1.0);
                double limb = facing * facing;
                int alpha = (int) Math.round(baseAlpha * limb);
                int rgb = ARGB.srgbLerp((float) (0.58 * limb * limb), color, opaqueWhite);

                int idx = rowBase + j;
                beamPx[idx] = px;
                beamPy[idx] = py;
                beamPz[idx] = pz;
                beamCol[idx] = (alpha << 24) | (rgb & 0xFFFFFF);
            }
        }

        for (int r = 0; r < BEAM_RINGS - 1; r++) {
            int r0 = r * BEAM_RING_STRIDE;
            int r1 = r0 + BEAM_RING_STRIDE;
            for (int j = 0; j < BEAM_SIDES; j++) {
                int i0 = r0 + j, i1 = i0 + 1, i2 = r1 + j + 1, i3 = r1 + j;
                batch.vertex(beamPx[i0], beamPy[i0], beamPz[i0], beamCol[i0], 0, 0);
                batch.vertex(beamPx[i1], beamPy[i1], beamPz[i1], beamCol[i1], 0, 0);
                batch.vertex(beamPx[i2], beamPy[i2], beamPz[i2], beamCol[i2], 0, 0);
                batch.vertex(beamPx[i3], beamPy[i3], beamPz[i3], beamCol[i3], 0, 0);
            }
        }
        beamQuads += (BEAM_RINGS - 1) * BEAM_SIDES;
    }

    void mesh(QuadBatch batch, ObjMesh mesh,
              double x, double y, double z,
              double sx, double sy, double sz,
              double[] basis, int offset,
              int tintArgb, double shading, double rimStrength, boolean additive) {
        mesh(batch, mesh, x, y, z, sx, sy, sz, basis, offset, tintArgb, shading, rimStrength, additive, 0f, 0f);
    }

    void mesh(QuadBatch batch, ObjMesh mesh,
              double x, double y, double z,
              double sx, double sy, double sz,
              double[] basis, int offset,
              int tintArgb, double shading, double rimStrength, boolean additive,
              float uvOffsetU, float uvOffsetV) {
        mesh(batch, mesh, x, y, z, sx, sy, sz, basis, offset, tintArgb, shading, rimStrength, additive,
                uvOffsetU, uvOffsetV, 1.0f, 1.0f);
    }

    void mesh(QuadBatch batch, ObjMesh mesh,
              double x, double y, double z,
              double sx, double sy, double sz,
              double[] basis, int offset,
              int tintArgb, double shading, double rimStrength, boolean additive,
              float uvOffsetU, float uvOffsetV, float uvScaleU, float uvScaleV) {
        int quads = mesh != null ? mesh.quadCount() : 0;
        int alphaByte = ARGB.alpha(tintArgb);
        if (quads == 0 || alphaByte == 0 || Math.abs(sx) < 1e-6 || Math.abs(sy) < 1e-6 || Math.abs(sz) < 1e-6) {
            return;
        }
        if (!canEmitShape(quads * 4)) return;
        double ox = x - camera.x, oy = y - camera.y, oz = z - camera.z;
        double b0 = basis[offset], b1 = basis[offset + 1], b2 = basis[offset + 2];
        double b3 = basis[offset + 3], b4 = basis[offset + 4], b5 = basis[offset + 5];
        double b6 = basis[offset + 6], b7 = basis[offset + 7], b8 = basis[offset + 8];
        double isx = 1.0 / sx, isy = 1.0 / sy, isz = 1.0 / sz;
        boolean flipWinding = (sx * sy * sz) < 0.0;

        float tintA = alphaByte / 255.0f;
        float tintR = ARGB.red(tintArgb) / 255.0f;
        float tintG = ARGB.green(tintArgb) / 255.0f;
        float tintB = ARGB.blue(tintArgb) / 255.0f;
        float shadeMix = (float) Math.clamp(shading, 0.0, 1.0);
        float rim = (float) Math.max(0.0, rimStrength);

        float[] positions = mesh.positions();
        float[] normals = mesh.normals();
        float[] uvs = mesh.uvs();
        float[] colors = mesh.colors();

        for (int q = 0; q < quads; q++) {
            int baseV = q * 4;
            for (int k = 0; k < 4; k++) {
                int vIdx = baseV + (flipWinding && (k & 1) == 1 ? (4 - k) : k);
                int pOff = vIdx * 3;
                int uOff = vIdx * 2;
                double lx = positions[pOff] * sx;
                double ly = positions[pOff + 1] * sy;
                double lz = positions[pOff + 2] * sz;
                double px = ox + b0 * lx + b3 * ly + b6 * lz;
                double py = oy + b1 * lx + b4 * ly + b7 * lz;
                double pz = oz + b2 * lx + b5 * ly + b8 * lz;

                double nlx = normals[pOff] * isx;
                double nly = normals[pOff + 1] * isy;
                double nlz = normals[pOff + 2] * isz;
                double wx = b0 * nlx + b3 * nly + b6 * nlz;
                double wy = b1 * nlx + b4 * nly + b7 * nlz;
                double wz = b2 * nlx + b5 * nly + b8 * nlz;
                if (flipWinding) {
                    wx = -wx;
                    wy = -wy;
                    wz = -wz;
                }
                int vColor = shadeMeshVertex(px, py, pz, wx, wy, wz,
                        tintR * colors[pOff], tintG * colors[pOff + 1], tintB * colors[pOff + 2],
                        tintA, shadeMix, rim, additive);
                batch.vertex(px, py, pz, vColor,
                        uvs[uOff] * uvScaleU + uvOffsetU,
                        uvs[uOff + 1] * uvScaleV + uvOffsetV);
            }
        }
        meshQuads += quads;
    }

    private static int shadeMeshVertex(
            double px, double py, double pz,
            double wx, double wy, double wz,
            float baseR, float baseG, float baseB,
            float tintA, float shadeMix, float rimStrength, boolean additive
    ) {
        double nLenSq = wx * wx + wy * wy + wz * wz;
        float nx = 0f, ny = 1f, nz = 0f;
        if (nLenSq > 1e-12) {
            double invN = 1.0 / Math.sqrt(nLenSq);
            nx = (float) (wx * invN);
            ny = (float) (wy * invN);
            nz = (float) (wz * invN);
        }
        double vLenSq = px * px + py * py + pz * pz;
        float vx = 0f, vy = 0f, vz = 1f;
        if (vLenSq > 1e-12) {
            double invV = 1.0 / Math.sqrt(vLenSq);
            vx = (float) (-px * invV);
            vy = (float) (-py * invV);
            vz = (float) (-pz * invV);
        }

        float ndl = nx * 0.4214f + ny * 0.8227f + nz * 0.3813f;
        float key = Math.max(0f, ndl * 0.65f + 0.35f);
        float sky = (ny * 0.5f + 0.5f) * 0.22f;
        float bounce = Math.max(0f, -ndl) * 0.14f;
        float rawLight = 0.26f + key * 0.68f + sky + bounce;
        float lit = 1.0f + (rawLight - 1.0f) * shadeMix;

        float hx = 0.4214f + vx, hy = 0.8227f + vy, hz = 0.3813f + vz;
        float hLenSq = hx * hx + hy * hy + hz * hz;
        float spec = 0f;
        if (hLenSq > 1e-6f) {
            float invH = (float) (1.0 / Math.sqrt(hLenSq));
            float ndh = Math.max(0f, nx * (hx * invH) + ny * (hy * invH) + nz * (hz * invH));
            float s2 = ndh * ndh;
            float s4 = s2 * s2;
            spec = (s4 * s4 * s4) * 0.28f * shadeMix;
        }

        float ndv = Math.clamp(Math.abs(nx * vx + ny * vy + nz * vz), 0f, 1f);
        float oneMinusNdv = 1.0f - ndv;
        float fresnel = oneMinusNdv * oneMinusNdv;
        float rimBoost = fresnel * rimStrength * 0.50f;
        if (additive) {
            float edgeAlpha = rimStrength > 0.0f
                    ? Math.min(1.0f, 0.42f + fresnel * (0.45f + rimStrength * 0.65f))
                    : 1.0f;
            return color(tintA * edgeAlpha, baseR * lit + spec + rimBoost,
                    baseG * lit + spec + rimBoost, baseB * lit + spec + rimBoost);
        }
        return color(tintA,
                baseR * lit + spec + rimBoost * (0.5f + 0.5f * baseR),
                baseG * lit + spec + rimBoost * (0.5f + 0.5f * baseG),
                baseB * lit + spec + rimBoost * (0.5f + 0.5f * baseB));
    }

    /** Fade around the baked OBJ foot. Keep the authored blend for both batching and rim shading. */
    void meshDissolveFallback(ObjMesh mesh, Identifier texture, double x, double y, double z,
                              double sx, double sy, double sz, double[] basis, int offset, int tintArgb,
                              double shading, double rimStrength, boolean additive,
                              float uvOffsetU, float uvOffsetV, float dissolve) {
        double visible = 1.0 - Math.clamp(dissolve, 0.0f, 1.0f);
        int alpha = (int) Math.round(ARGB.alpha(tintArgb) * visible);
        if (alpha == 0) return;
        // With no meaningful vertical extent the GPU only fades; match that on the fallback.
        double nextSy = mesh.inverseHeight() > 0 ? sy * visible : sy;
        double localShift = (sy - nextSy) * mesh.minY();
        mesh(batch(texture, additive), mesh,
                x + basis[offset + 3] * localShift, y + basis[offset + 4] * localShift,
                z + basis[offset + 5] * localShift,
                sx, nextSy, sz, basis, offset, (tintArgb & 0x00ffffff) | (alpha << 24),
                shading, rimStrength, additive, uvOffsetU, uvOffsetV);
    }

    void gpuMesh(
            ObjMesh mesh, Identifier texture,
            double x, double y, double z,
            double sx, double sy, double sz,
            double[] basis, int offset,
            int tintArgb, double shading, double rimStrength, boolean additive,
            float uvOffsetU, float uvOffsetV, float uvScaleU, float uvScaleV
    ) {
        gpuMesh(mesh, texture, x, y, z, sx, sy, sz, basis, offset, tintArgb, shading, rimStrength, additive,
                uvOffsetU, uvOffsetV, uvScaleU, uvScaleV, 0.0f, null);
    }

    void gpuMesh(
            ObjMesh mesh, Identifier texture,
            double x, double y, double z, double sx, double sy, double sz, double[] basis, int offset,
            int tintArgb, double shading, double rimStrength, boolean additive,
            float uvOffsetU, float uvOffsetV, float uvScaleU, float uvScaleV,
            float dissolve, dev.runrender.model.VisualSpec.Mesh dissolveSpec
    ) {
        int quads = mesh != null ? mesh.quadCount() : 0;
        int alphaByte = ARGB.alpha(tintArgb);
        if (quads == 0 || alphaByte == 0 || dissolve >= 1.0f
                || Math.abs(sx) < 1e-6 || Math.abs(sy) < 1e-6 || Math.abs(sz) < 1e-6) {
            return;
        }
        if (gpuMeshDrawCount >= MAX_GPU_MESH_DRAWS_PER_EFFECT || (frame != null && !frame.tryGpuMesh(quads))) {
            droppedVertices += quads * 4;
            return;
        }
        if (gpuMeshDrawCount == gpuMeshDraws.length) {
            int oldLen = gpuMeshDraws.length;
            gpuMeshDraws = Arrays.copyOf(gpuMeshDraws, oldLen * 2);
            for (int i = oldLen; i < gpuMeshDraws.length; i++) {
                gpuMeshDraws[i] = new GpuMeshDraw();
            }
        }
        GpuMeshDraw draw = gpuMeshDraws[gpuMeshDrawCount++];
        draw.mesh = mesh;
        draw.texture = texture;
        draw.relX = (float) (x - camera.x);
        draw.relY = (float) (y - camera.y);
        draw.relZ = (float) (z - camera.z);
        draw.sx = sx;
        draw.sy = sy;
        draw.sz = sz;
        for (int k = 0; k < 9; k++) {
            draw.basis[k] = (float) basis[offset + k];
        }
        draw.argb = tintArgb;
        draw.shading = (float) Math.clamp(shading, 0.0, 1.0);
        draw.rimStrength = (float) Math.max(0.0, rimStrength);
        draw.additive = additive;
        draw.uvOffsetU = uvOffsetU;
        draw.uvOffsetV = uvOffsetV;
        draw.uvScaleU = uvScaleU;
        draw.uvScaleV = uvScaleV;
        draw.dissolve = dissolveSpec == null ? 0.0f : Math.max(0.0f, dissolve);
        draw.dissolveSpec = dissolveSpec;
        meshQuads += quads;
        gpuMeshQuads += quads;
        if (texture != null) {
            gpuTexturedQuads += quads;
        }
    }

    int gpuMeshDrawCount() {
        return gpuMeshDrawCount;
    }

    GpuMeshDraw gpuMeshDraw(int index) {
        return gpuMeshDraws[index];
    }

    static final class GpuMeshDraw {
        ObjMesh mesh;
        Identifier texture;
        float relX, relY, relZ;
        double sx, sy, sz;
        final float[] basis = new float[9];
        int argb;
        float shading;
        float rimStrength;
        boolean additive;
        float uvOffsetU, uvOffsetV;
        float uvScaleU, uvScaleV;
        float dissolve;
        dev.runrender.model.VisualSpec.Mesh dissolveSpec;
    }

    void distortion(
            double x, double y, double z,
            double sx, double sy, double sz,
            double[] basis, int offset,
            int tintArgb, double minRadius, double maxRadius,
            double thicknessRatio, double strength, int facets, boolean cameraFacing,
            double age, double duration
    ) {
        float relX = (float) (x - camera.x), relY = (float) (y - camera.y), relZ = (float) (z - camera.z);
        if (!DistortionPipeline.isVisibleWave(tintArgb, relX, relY, relZ,
                sx, sy, sz, minRadius, maxRadius, thicknessRatio, strength, age, duration)) return;
        int segments = Math.clamp(facets, 8, 64);
        if (frame != null && !frame.tryDistortion(segments * 2)) {
            droppedVertices += segments * 8;
            return;
        }
        if (distortionDrawCount == distortionDraws.length) {
            int oldLen = distortionDraws.length;
            distortionDraws = Arrays.copyOf(distortionDraws, oldLen * 2);
            for (int i = oldLen; i < distortionDraws.length; i++) {
                distortionDraws[i] = new DistortionDraw();
            }
        }
        DistortionDraw draw = distortionDraws[distortionDrawCount++];
        draw.relX = relX;
        draw.relY = relY;
        draw.relZ = relZ;
        draw.sx = sx;
        draw.sy = sy;
        draw.sz = sz;
        for (int k = 0; k < 9; k++) {
            draw.basis[k] = (float) basis[offset + k];
        }
        draw.argb = tintArgb;
        draw.minRadius = minRadius;
        draw.maxRadius = maxRadius;
        draw.thicknessRatio = thicknessRatio;
        draw.strength = strength;
        draw.facets = segments;
        draw.cameraFacing = cameraFacing;
        draw.age = age;
        draw.duration = duration;
        distortionQuads += draw.facets * 2;
    }

    int distortionDrawCount() {
        return distortionDrawCount;
    }

    DistortionDraw distortionDraw(int index) {
        return distortionDraws[index];
    }

    static final class DistortionDraw {
        float relX, relY, relZ;
        double sx, sy, sz;
        final float[] basis = new float[9];
        int argb;
        double minRadius, maxRadius, thicknessRatio, strength;
        int facets;
        boolean cameraFacing;
        double age, duration;
    }

    /** Reused with its frame-ring slot. A uniform pass needs only one collector node and pose copy. */
    static final class FrameList extends ArrayList<VfxGeometry> implements SubmitNodeCollector.CustomGeometryRenderer {
        private static final long serialVersionUID = 1L;
        private transient RenderType sharedType;

        void submit(SubmitCustomGeometryEvent event) {
            sharedType = null;
            if (!ShaderPackCompat.useCustomGpuPipelines()) {
                for (int i = 0; i < size(); i++) get(i).submit(event);
                return;
            }
            for (int i = 0; i < size(); i++) {
                for (QuadBatch batch : get(i).drawBatches()) {
                    if (batch.vertexCount == 0) continue;
                    if (sharedType == null) sharedType = batch.renderType;
                    else if (sharedType != batch.renderType) {
                        // Preserve material transitions and their original blend order.
                        for (int j = 0; j < size(); j++) get(j).submit(event);
                        return;
                    }
                }
            }
            if (sharedType != null) {
                event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), sharedType, this);
            }
        }

        @Override
        public void render(PoseStack.Pose pose, VertexConsumer vertices) {
            for (int i = 0; i < size(); i++) {
                for (QuadBatch batch : get(i).drawBatches()) {
                    if (batch.vertexCount > 0 && batch.renderType == sharedType) batch.render(pose, vertices);
                }
            }
        }

        @Override
        public void clear() {
            sharedType = null;
            super.clear();
        }
    }

    void submit(SubmitCustomGeometryEvent event) {
        boolean vanilla = !ShaderPackCompat.useCustomGpuPipelines();
        for (QuadBatch batch : drawBatches()) {
            if (batch.vertexCount == 0) continue;
            if (vanilla) {
                // Iris recognizes the entity pipeline but not debug_quads or our color-only pipelines.
                RenderType type = batch.renderType(true);
                if (type == null) {
                    GpuMeshCache.ensureWhiteTexture(Minecraft.getInstance());
                    type = VANILLA_COLOR;
                }
                event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), type, batch.vanillaRenderer);
            } else {
                event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), batch.renderType, batch);
            }
        }
    }

    void appendBasisAxisMarker(
            double x, double y, double z,
            double rx, double ry, double rz,
            double ux, double uy, double uz,
            double fx, double fy, double fz,
            double len
    ) {
        var batch = batch(null);
        beginStrip();
        stripPoint(x, y, z, 0.025, 0xFFE89E99);
        stripPoint(x + rx * len, y + ry * len, z + rz * len, 0.025, 0xFFE89E99);
        finishStrip(batch);

        beginStrip();
        stripPoint(x, y, z, 0.025, 0xFFA0D4AA);
        stripPoint(x + ux * len, y + uy * len, z + uz * len, 0.025, 0xFFA0D4AA);
        finishStrip(batch);

        beginStrip();
        stripPoint(x, y, z, 0.025, 0xFF9BBFEC);
        stripPoint(x + fx * len, y + fy * len, z + fz * len, 0.025, 0xFF9BBFEC);
        finishStrip(batch);
    }

    static int color(double alpha, double red, double green, double blue) {
        return ARGB.colorFromFloat((float) Math.clamp(alpha, 0, 1), (float) Math.clamp(red, 0, 1),
                (float) Math.clamp(green, 0, 1), (float) Math.clamp(blue, 0, 1));
    }

    static final class QuadBatch implements SubmitNodeCollector.CustomGeometryRenderer {
        private final VfxGeometry owner;
        private final RenderType renderType;

        RenderType renderType() {
            return renderType;
        }
        RenderType renderType(boolean vanilla) {
            return vanilla ? vanillaType : renderType;
        }
        int vertexCount() {
            return vertexCount;
        }
        private final boolean textured;
        private final RenderType vanillaType;
        // Capture the vertex layout on submission. A shader toggle can happen before deferred drawing.
        private final SubmitNodeCollector.CustomGeometryRenderer vanillaRenderer =
                (pose, vertices) -> writeVertices(pose, vertices, true);
        private final Vector3f position = new Vector3f(), normal = new Vector3f();
        private float[] data = new float[64 * 5];
        private int[] colors = new int[64];
        private int vertexCount;
        private boolean droppingQuad;

        private QuadBatch(VfxGeometry owner, Identifier texture) {
            this.owner = owner;
            this.textured = texture != null;
            this.renderType = textured ? RenderTypes.entityTranslucentEmissive(texture) : RenderTypes.debugQuads();
            this.vanillaType = textured ? renderType : null;
        }

        private QuadBatch(VfxGeometry owner, RenderType customType) {
            this(owner, customType, null);
        }

        private QuadBatch(VfxGeometry owner, RenderType customType, RenderType vanillaType) {
            this.owner = owner;
            this.textured = vanillaType != null;
            this.vanillaType = vanillaType;
            this.renderType = customType;
        }

        private void vertex(double x, double y, double z, int color, float u, float v) {
            if (owner != null) {
                if ((vertexCount & 3) == 0) {
                    droppingQuad = owner.batchVertices + 4 > MAX_VERTICES_PER_EFFECT
                            || (owner.frame != null && !owner.frame.tryVertices(4));
                }
                if (droppingQuad) {
                    owner.droppedVertices++;
                    return;
                }
                owner.batchVertices++;
            }
            if (vertexCount == colors.length) {
                colors = Arrays.copyOf(colors, colors.length * 2);
                data = Arrays.copyOf(data, colors.length * 5);
            }
            int i = vertexCount * 5;
            data[i] = (float) x;
            data[i + 1] = (float) y;
            data[i + 2] = (float) z;
            data[i + 3] = u;
            data[i + 4] = v;
            colors[vertexCount++] = color;
        }

        // The caller has already preflighted the entire band on this geometry.
        // Do not bypass the per-quad path if the batch belongs to another owner or
        // has an incomplete quad. A reserved band must be written in full.
        private boolean reserveTubeBand(VfxGeometry expectedOwner, int vertices) {
            if (owner != expectedOwner || (vertexCount & 3) != 0
                    || owner.batchVertices + vertices > MAX_VERTICES_PER_EFFECT) return false;
            if (owner.frame != null && !owner.frame.tryVertices(vertices)) return false;
            int needed = vertexCount + vertices;
            if (needed > colors.length) {
                int capacity = colors.length * 2;
                while (capacity < needed) capacity *= 2;
                colors = Arrays.copyOf(colors, capacity);
                data = Arrays.copyOf(data, capacity * 5);
            }
            owner.batchVertices += vertices;
            droppingQuad = false;
            return true;
        }

        private void writeReservedTubeVertex(double x, double y, double z, int color, float u, float v) {
            int i = vertexCount * 5;
            data[i] = (float) x;
            data[i + 1] = (float) y;
            data[i + 2] = (float) z;
            data[i + 3] = u;
            data[i + 4] = v;
            colors[vertexCount++] = color;
        }

        @Override
        public void render(PoseStack.Pose pose, VertexConsumer vertices) {
            writeVertices(pose, vertices, textured);
        }

        private void writeVertices(PoseStack.Pose pose, VertexConsumer vertices, boolean textured) {
            long heapStart = VfxPerfMonitor.beginHeapSample();
            long vertexStart = VfxPerfMonitor.beginVertexWrite();
            if (textured) pose.transformNormal(0, 1, 0, normal);
            for (int row = 0; row < vertexCount; row++) {
                int i = row * 5;
                pose.pose().transformPosition(data[i], data[i + 1], data[i + 2], position);
                var vertex = vertices.addVertex(position.x, position.y, position.z).setColor(colors[row]);
                if (textured) {
                    vertex.setUv(data[i + 3], data[i + 4]).setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(0x00F000F0).setNormal(normal.x, normal.y, normal.z);
                }
            }
            if (vertexStart != 0L) VfxPerfMonitor.endVertexWrite(vertexStart, vertexCount, textured);
            VfxPerfMonitor.HeapStage.DRAW.finish(heapStart);
        }
    }
}
