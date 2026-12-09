package dev.runrender.runtime.client;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.runrender.runtime.RunRenderMod;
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
    private QuadBatch[] drawOrder;
    private final Vector3f right = new Vector3f(), up = new Vector3f();
    private final Vector3d tangent = new Vector3d(), side = new Vector3d(), previousSide = new Vector3d(), tubeBinormal = new Vector3d();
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
    private float stripTileLength;
    private int stripSize;
    private int totalVertices;
    private int batchVertices;
    private int droppedVertices;

    private GpuMeshDraw[] gpuMeshDraws = new GpuMeshDraw[4];
    private int gpuMeshDrawCount;
    private int gpuTexturedQuads;

    private DistortionDraw[] distortionDraws = new DistortionDraw[4];
    private int distortionDrawCount;

    {
        for (int i = 0; i < gpuMeshDraws.length; i++) {
            gpuMeshDraws[i] = new GpuMeshDraw();
        }
        for (int i = 0; i < distortionDraws.length; i++) {
            distortionDraws[i] = new DistortionDraw();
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
        QuadBatch existing = batches.get(texture);
        if (existing != null) return existing;
        QuadBatch created = new QuadBatch(this, texture);
        batches.put(texture, created);
        return created;
    }

    QuadBatch capsuleBatch(boolean additive) {
        return additive ? untexturedAdditiveCapsule : untexturedAlphaCapsule;
    }

    QuadBatch meshBatch(Identifier texture, boolean additive) {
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

    private QuadBatch createTexturedSolidBatch(Identifier texture) {
        RenderSetup setup = RenderSetup.builder(MESH_TEXTURED_SOLID_PIPELINE)
                .withTexture("Sampler0", texture)
                .useOverlay()
                .createRenderSetup();
        return new QuadBatch(this, RenderType.create("runrender_mesh_textured_solid", setup), true);
    }

    private QuadBatch createTexturedAdditiveBatch(Identifier texture) {
        RenderSetup setup = RenderSetup.builder(MESH_TEXTURED_ADDITIVE_PIPELINE)
                .withTexture("Sampler0", texture)
                .useOverlay()
                .createRenderSetup();
        return new QuadBatch(this, RenderType.create("runrender_mesh_textured_additive", setup), true);
    }

    private QuadBatch[] drawBatches() {
        // Texture maps are append-only for the lifetime of a playback. Keep the blend order on cache growth.
        int size = 5 + meshTexturedSolidBatches.size() + batches.size() + meshTexturedAdditiveBatches.size();
        if (drawOrder == null || drawOrder.length != size) {
            var order = new ArrayList<QuadBatch>(size);
            order.add(untexturedMeshSolid);
            order.addAll(meshTexturedSolidBatches.values());
            order.add(untexturedAlpha);
            order.add(untexturedAlphaCapsule);
            order.addAll(batches.values());
            order.addAll(meshTexturedAdditiveBatches.values());
            order.add(untexturedAdditive);
            order.add(untexturedAdditiveCapsule);
            drawOrder = order.toArray(QuadBatch[]::new);
        }
        return drawOrder;
    }

    void begin(CameraRenderState state) {
        camera = state.pos;
        state.orientation.transform(right.set(1, 0, 0));
        state.orientation.transform(up.set(0, 1, 0));
        for (QuadBatch batch : drawBatches()) {
            batch.vertexCount = 0;
            batch.droppingQuad = false;
        }
        particles = billboards = planeQuads = radialQuads = particleTrailQuads = ribbonQuads = beamQuads = arcQuads = distortionQuads = volumeQuads = meshQuads = 0;
        totalVertices = 0;
        batchVertices = 0;
        droppedVertices = 0;
        gpuMeshDrawCount = 0;
        gpuTexturedQuads = 0;
        distortionDrawCount = 0;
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
        return totalVertices > 0 || batchVertices > 0 || gpuMeshDrawCount > 0 || distortionDrawCount > 0;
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
        double rx = (basis == null ? right.x : basis[offset]) * width * 0.5;
        double ry = (basis == null ? right.y : basis[offset + 1]) * width * 0.5;
        double rz = (basis == null ? right.z : basis[offset + 2]) * width * 0.5;
        double ux = (basis == null ? up.x : basis[offset + 3]) * height * 0.5;
        double uy = (basis == null ? up.y : basis[offset + 4]) * height * 0.5;
        double uz = (basis == null ? up.z : basis[offset + 5]) * height * 0.5;
        x -= camera.x;
        y -= camera.y;
        z -= camera.z;

        var batch = batch(null, additive);
        boolean disc = innerRatio == 0;
        double crest = disc ? 0.47 : innerRatio + (1 - innerRatio) * 0.64;
        int highlight = ARGB.srgbLerp(disc ? 0.85F : 0.48F, argb, (argb & 0xFF000000) | 0xFFFFFF);
        int rimColor = disc ? argb : highlight;
        int fadeColor = rimColor & 0xFFFFFF;
        int innerColor = disc ? highlight : fadeColor;
        for (int i = 0; i < RADIAL_DIRECTIONS.length - 2; i += 2) {
            double c0 = RADIAL_DIRECTIONS[i], s0 = RADIAL_DIRECTIONS[i + 1];
            double c1 = RADIAL_DIRECTIONS[i + 2], s1 = RADIAL_DIRECTIONS[i + 3];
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
        radialQuads += RADIAL_SEGMENTS * 2;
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

    void volumeQuad(QuadBatch batch,
                    float x0, float y0, float z0, int c0,
                    float x1, float y1, float z1, int c1,
                    float x2, float y2, float z2, int c2,
                    float x3, float y3, float z3, int c3) {
        double cx = camera.x, cy = camera.y, cz = camera.z;
        batch.vertex(x0 - cx, y0 - cy, z0 - cz, c0, 0, 0);
        batch.vertex(x1 - cx, y1 - cy, z1 - cz, c1, 1, 0);
        batch.vertex(x2 - cx, y2 - cy, z2 - cz, c2, 1, 1);
        batch.vertex(x3 - cx, y3 - cy, z3 - cz, c3, 0, 1);
        volumeQuads++;
    }

    void beginStrip() {
        beginStrip(0.0f);
    }

    void beginStrip(float tileLength) {
        stripSize = 0;
        stripTileLength = Math.max(0.0f, tileLength);
    }

    void stripPoint(double x, double y, double z, double width, int color) {
        stripPoint(x, y, z, width, color, 0.0f, 1.0f, 0.0f, 0.0);
    }

    void stripPoint(double x, double y, double z, double width, int color, float nx, float ny, float nz) {
        stripPoint(x, y, z, width, color, nx, ny, nz, 0.0);
    }

    void stripPoint(double x, double y, double z, double width, int color, float nx, float ny, float nz, double arcDist) {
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
            strip = Arrays.copyOf(strip, stripColors.length * 7);
            stripNormals = Arrays.copyOf(stripNormals, stripColors.length * 3);
            stripDist = Arrays.copyOf(stripDist, stripColors.length);
        }
        int ni = stripSize * 3;
        stripNormals[ni] = nx;
        stripNormals[ni + 1] = ny;
        stripNormals[ni + 2] = nz;
        stripDist[stripSize] = arcDist;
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
        int quads = 0;
        for (int row = 0; row < stripSize - 1; row++) {
            if (ARGB.alpha(stripColors[row]) == 0 && ARGB.alpha(stripColors[row + 1]) == 0) continue;
            edge(batch, row, -1);
            edge(batch, row, 1);
            edge(batch, row + 1, 1);
            edge(batch, row + 1, -1);
            quads++;
        }
        return quads;
    }

    int finishGlowStrip(QuadBatch batch, double coreRatio) {
        return finishGlowStrip(batch, coreRatio, false);
    }

    int finishSurfaceGlowStrip(QuadBatch batch, double coreRatio) {
        return finishGlowStrip(batch, coreRatio, true);
    }

    /** Extrudes the current strip as a 3D closed tubular mesh along parallel-transport frames. */
    int finishTubeStrip(QuadBatch batch, int sides) {
        if (stripSize < 2) return 0;
        int n = Math.clamp(sides, 3, MAX_TUBE_SIDES);
        ensureTubeCircle(n);

        double[] pX = tubePrevX, pY = tubePrevY, pZ = tubePrevZ;
        double[] cX = tubeCurrX, cY = tubeCurrY, cZ = tubeCurrZ;
        int[] pCol = tubePrevCol, cCol = tubeCurrCol;
        double prevTx = 0, prevTy = 0, prevTz = 1;
        float prevV = 0.0f;
        int quads = 0;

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
            tangent.cross(side, tubeBinormal).normalize();
            previousSide.set(side);

            double cx = strip[i], cy = strip[i + 1], cz = strip[i + 2];
            double radius = Math.max(0.0, strip[i + 3] * 0.5);
            int baseColor = stripColors[row];
            for (int j = 0; j < n; j++) {
                double cos = tubeCos[j], sin = tubeSin[j];
                double nx = cos * side.x + sin * tubeBinormal.x;
                double ny = cos * side.y + sin * tubeBinormal.y;
                double nz = cos * side.z + sin * tubeBinormal.z;
                cX[j] = cx + nx * radius;
                cY[j] = cy + ny * radius;
                cZ[j] = cz + nz * radius;
                double ndotl = nx * TUBE_LIGHT_X + ny * TUBE_LIGHT_Y + nz * TUBE_LIGHT_Z;
                cCol[j] = shadeTubeVertex(baseColor, 0.68 + 0.32 * ndotl);
            }
            cX[n] = cX[0];
            cY[n] = cY[0];
            cZ[n] = cZ[0];
            cCol[n] = cCol[0];

            float v = stripTileLength > 1e-4f
                    ? (float) (stripDist[row] / stripTileLength)
                    : (float) row / (stripSize - 1);

            if (row > 0 && (ARGB.alpha(stripColors[row - 1]) > 0 || ARGB.alpha(baseColor) > 0)) {
                float uStep = 1.0f / n;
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

            double[] tmpX = pX; pX = cX; cX = tmpX;
            double[] tmpY = pY; pY = cY; cY = tmpY;
            double[] tmpZ = pZ; pZ = cZ; cZ = tmpZ;
            int[] tmpCol = pCol; pCol = cCol; cCol = tmpCol;
            prevV = v;
        }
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
        for (int row = 0; row < stripSize - 1; row++) {
            int c0 = stripColors[row], c1 = stripColors[row + 1];
            int a0 = ARGB.alpha(c0), a1 = ARGB.alpha(c1);
            if (a0 == 0 && a1 == 0) continue;

            int corona0 = c0 & 0xFFFFFF;
            int corona1 = c1 & 0xFFFFFF;
            int white0 = (c0 & 0xFF000000) | 0xFFFFFF;
            int white1 = (c1 & 0xFF000000) | 0xFFFFFF;
            int halo0 = withAlpha(ARGB.srgbLerp(0.06F, c0, white0), Math.round(a0 * 0.34F));
            int halo1 = withAlpha(ARGB.srgbLerp(0.06F, c1, white1), Math.round(a1 * 0.34F));
            int shoulder0 = withAlpha(ARGB.srgbLerp(0.46F, c0, white0), Math.round(a0 * 0.84F));
            int shoulder1 = withAlpha(ARGB.srgbLerp(0.46F, c1, white1), Math.round(a1 * 0.84F));
            int spine0 = ARGB.srgbLerp(0.92F, c0, white0);
            int spine1 = ARGB.srgbLerp(0.92F, c1, white1);

            stripQuad(batch, row, row + 1, -2.4, -1.0, corona0, halo0, corona1, halo1);
            stripQuad(batch, row, row + 1, -1.0, -core, halo0, shoulder0, halo1, shoulder1);
            stripQuad(batch, row, row + 1, -core, 0.0, shoulder0, spine0, shoulder1, spine1);
            stripQuad(batch, row, row + 1, 0.0, core, spine0, shoulder0, spine1, shoulder1);
            stripQuad(batch, row, row + 1, core, 1.0, shoulder0, halo0, shoulder1, halo1);
            stripQuad(batch, row, row + 1, 1.0, 2.4, halo0, corona0, halo1, corona1);
            quads += 6;
        }
        return quads;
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
            double half = strip[i + 3] * .5;
            strip[i + 4] = side.x * half;
            strip[i + 5] = side.y * half;
            strip[i + 6] = side.z * half;
        }
        return true;
    }

    private void edge(QuadBatch batch, int row, int sign) {
        int i = row * 7;
        float v = stripTileLength > 1e-4f
                ? (float) (stripDist[row] / stripTileLength)
                : (float) row / (stripSize - 1);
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
        totalVertices += quads * 4;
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

    void gpuMesh(
            ObjMesh mesh, Identifier texture,
            double x, double y, double z,
            double sx, double sy, double sz,
            double[] basis, int offset,
            int tintArgb, double shading, double rimStrength, boolean additive,
            float uvOffsetU, float uvOffsetV, float uvScaleU, float uvScaleV
    ) {
        int quads = mesh != null ? mesh.quadCount() : 0;
        int alphaByte = ARGB.alpha(tintArgb);
        if (quads == 0 || alphaByte == 0 || Math.abs(sx) < 1e-6 || Math.abs(sy) < 1e-6 || Math.abs(sz) < 1e-6) {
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
        meshQuads += quads;
        totalVertices += quads * 4;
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
    }

    void distortion(
            double x, double y, double z,
            double sx, double sy, double sz,
            double[] basis, int offset,
            int tintArgb, double minRadius, double maxRadius,
            double thicknessRatio, double strength, int facets, boolean cameraFacing,
            double age, double duration
    ) {
        if (ARGB.alpha(tintArgb) == 0 || maxRadius <= minRadius || strength <= 1e-4 || duration <= 1e-6) return;
        if (distortionDrawCount == distortionDraws.length) {
            int oldLen = distortionDraws.length;
            distortionDraws = Arrays.copyOf(distortionDraws, oldLen * 2);
            for (int i = oldLen; i < distortionDraws.length; i++) {
                distortionDraws[i] = new DistortionDraw();
            }
        }
        DistortionDraw draw = distortionDraws[distortionDrawCount++];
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
        draw.minRadius = minRadius;
        draw.maxRadius = maxRadius;
        draw.thicknessRatio = thicknessRatio;
        draw.strength = strength;
        draw.facets = Math.clamp(facets, 8, 64);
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

    void submit(SubmitCustomGeometryEvent event) {
        for (QuadBatch batch : drawBatches()) submitBatch(event, batch);
    }

    private static void submitBatch(SubmitCustomGeometryEvent event, QuadBatch batch) {
        if (batch.vertexCount > 0) {
            event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), batch.renderType, batch);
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
        totalVertices += finishStrip(batch) * 4;

        beginStrip();
        stripPoint(x, y, z, 0.025, 0xFFA0D4AA);
        stripPoint(x + ux * len, y + uy * len, z + uz * len, 0.025, 0xFFA0D4AA);
        totalVertices += finishStrip(batch) * 4;

        beginStrip();
        stripPoint(x, y, z, 0.025, 0xFF9BBFEC);
        stripPoint(x + fx * len, y + fy * len, z + fz * len, 0.025, 0xFF9BBFEC);
        totalVertices += finishStrip(batch) * 4;
    }

    static int color(double alpha, double red, double green, double blue) {
        return ARGB.colorFromFloat((float) Math.clamp(alpha, 0, 1), (float) Math.clamp(red, 0, 1),
                (float) Math.clamp(green, 0, 1), (float) Math.clamp(blue, 0, 1));
    }

    static final class QuadBatch implements SubmitNodeCollector.CustomGeometryRenderer {
        private final VfxGeometry owner;
        private final RenderType renderType;
        private final boolean textured;
        private final Vector3f position = new Vector3f(), normal = new Vector3f();
        private float[] data = new float[64 * 5];
        private int[] colors = new int[64];
        private int vertexCount;
        private boolean droppingQuad;

        private QuadBatch(VfxGeometry owner, Identifier texture) {
            this.owner = owner;
            this.textured = texture != null;
            this.renderType = textured ? RenderTypes.entityTranslucentEmissive(texture) : RenderTypes.debugQuads();
        }

        private QuadBatch(VfxGeometry owner, RenderType customType) {
            this(owner, customType, false);
        }

        private QuadBatch(VfxGeometry owner, RenderType customType, boolean textured) {
            this.owner = owner;
            this.textured = textured;
            this.renderType = customType;
        }

        private void vertex(double x, double y, double z, int color, float u, float v) {
            if (owner != null) {
                if ((vertexCount & 3) == 0) {
                    droppingQuad = owner.batchVertices + 4 > MAX_VERTICES_PER_EFFECT;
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

        @Override
        public void render(PoseStack.Pose pose, VertexConsumer vertices) {
            long heapStart = VfxPerfMonitor.beginHeapSample();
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
            VfxPerfMonitor.HeapStage.DRAW.finish(heapStart);
        }
    }
}
