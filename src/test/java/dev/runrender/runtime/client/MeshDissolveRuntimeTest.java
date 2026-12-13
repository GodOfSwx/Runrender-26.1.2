package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VisualSpec;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class MeshDissolveRuntimeTest {
    private static final double[] IDENTITY = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    private static final String INLINE_MESH_PATH = "models/vfx/inline_crystal.obj";
    private static final Identifier INLINE_MESH_ID = Identifier.parse("runrender:" + INLINE_MESH_PATH);
    private static final String INLINE_OBJ = """
            v -0.5 0.24 -0.5
            v  0.5 0.24 -0.5
            v  0.5 2.26 -0.5
            v -0.5 2.26 -0.5
            f 1 2 3 4
            """;

    @AfterEach
    void clearCache() {
        ObjMeshCache.clear();
    }

    @Test
    void vanillaFallbackScalesAboutOffsetFootAlongRotatedLocalY() {
        ObjMesh mesh = ObjMesh.parse("""
                v 0 2 0
                v 1 2 0
                v 1 4 0
                v 0 4 0
                v 0 -100 0
                f 1 2 3 4
                """, null, false);
        assertEquals(2.0f, mesh.minY()); // the unattached vertex cannot move the foot
        assertEquals(0.5f, mesh.inverseHeight());
        VfxGeometry geometry = new VfxGeometry(123);
        geometry.begin(camera());
        double[] localYToWorldX = {0, -1, 0, 1, 0, 0, 0, 0, 1};
        geometry.meshDissolveFallback(mesh, null, 20, 0, 0, 1, 2, 1, localYToWorldX, 0,
                0xffffffff, 0.75, 0.4, false, 0, 0, 0.75f);
        var batch = geometry.batch(null, false);
        assertSame(RenderTypes.debugQuads(), batch.renderType());
        Bounds capture = capture(batch);
        assertEquals(4, capture.count);
        assertEquals(24.0f, capture.minX, 1e-6f);
        assertEquals(25.0f, capture.maxX, 1e-6f);
        assertEquals(64, capture.minAlpha);

        geometry.begin(camera());
        geometry.meshDissolveFallback(mesh, null, 20, 0, 0, 1, 2, 1, localYToWorldX, 0,
                0xffffffff, 0.75, 0.4, false, 0, 0, 1f);
        assertEquals(0, geometry.meshQuads);
    }

    @Test
    void flatFallbackFadesWithoutMovingOrScalingFoot() {
        ObjMesh flat = ObjMesh.parse("""
                v 0 -2 0
                v 1 -2 0
                v 1 -2 1
                v 0 -2 1
                f 1 2 3 4
                """, null, false);
        assertEquals(0.0f, flat.inverseHeight());
        VfxGeometry geometry = new VfxGeometry(123);
        geometry.begin(camera());
        geometry.meshDissolveFallback(flat, null, 0, 7, 0, 1, 2, 1, IDENTITY, 0,
                0xffffffff, 0.75, 0.4, false, 0, 0, 0.5f);
        Bounds captured = capture(geometry.batch(null, false));
        assertEquals(4, captured.count);
        assertEquals(3.0f, captured.minY, 1e-6f);
        assertEquals(128, captured.minAlpha);
    }

    @Test
    void vanillaAdditiveCurveStartsLikeOrdinaryMeshThenFadesAndClears() {
        ObjMeshCache.putForTest(INLINE_MESH_ID, false, ObjMesh.parse(INLINE_OBJ, null, false));
        String json = """
                {"vdf_version":2,"id":"test:glow","phases":{"main":{"duration":2,"elements":[
                  {"id":"glow","duration":2,"material":{"blend":"ADDITIVE","color":[0.2,0.5,0.8,1]},
                   "mesh":{"resource":"runrender:models/vfx/inline_crystal.obj","rimStrength":0.6,
                           "dissolveOverLife":[[0,0],[0.5,1],[1,1]]}}
                ]}}}
                """;
        var camera = camera();
        camera.pos = new Vec3(0, 0, -5);
        var plain = playback("glow", VdfJsonReader.load(json.replace("[[0,0],[0.5,1],[1,1]]", "0")));
        var reference = capture(plain.extract(camera, 1, false).meshBatch(null, true));
        assertEquals(4, reference.count);
        assertTrue(reference.minAlpha > 0 && reference.minAlpha < 255, "Rim attenuates face-on additive alpha");

        var effect = playback("glow", VdfJsonReader.load(json));
        var initial = effect.extract(camera, 1, false);
        var start = capture(initial.meshBatch(null, true));
        assertEquals(4, start.count, "An animated dissolve must preserve additive routing even at progress zero");
        assertEquals(0, capture(initial.batch(null, false)).count);
        assertEquals(reference.firstTint, start.firstTint, "Use the same additive rim shading");
        for (int i = 0; i < 10; i++) assertTrue(effect.tick(null));
        var gpu = effect.extract(camera, 1, true);
        assertTrue(gpu.gpuMeshDraw(0).additive);
        assertEquals(0.5f, gpu.gpuMeshDraw(0).dissolve, 1e-6f);
        var mid = capture(effect.extract(camera, 1, false).meshBatch(null, true));
        assertEquals(4, mid.count);
        assertEquals(reference.minY, mid.minY, 1e-6f);
        assertEquals((reference.minY + reference.maxY) / 2, mid.maxY, 1e-6f);
        assertEquals(0.5 * reference.minAlpha, mid.minAlpha, 1.0);
        for (int i = 0; i < 10; i++) assertTrue(effect.tick(null));
        assertFalse(effect.extract(camera, 1, false).hasGeometry());
        assertFalse(effect.extract(camera, 1, true).hasGeometry());
    }

    @Test
    void sameTextureDissolvesSubmitTranslucentBeforeAdditive() {
        ObjMeshCache.putForTest(INLINE_MESH_ID, false, ObjMesh.parse(INLINE_OBJ, null, false));
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:layers","phases":{"main":{"duration":1,"elements":[
                  {"id":"light","material":{"blend":"ADDITIVE","texture":"test:glow.png"},
                   "mesh":{"resource":"runrender:models/vfx/inline_crystal.obj","dissolveOverLife":0.5}},
                  {"id":"glass","material":{"blend":"ALPHA","texture":"test:glow.png"},
                   "mesh":{"resource":"runrender:models/vfx/inline_crystal.obj","dissolveOverLife":0.5}}
                ]}}}
                """);
        var texture = Identifier.parse("test:glow.png");
        var effect = playback("layers", def);
        var camera = camera();
        camera.pos = new Vec3(0, 0, -5);
        var gpu = effect.extract(camera, 1, true);
        assertEquals(2, gpu.gpuMeshDrawCount());
        assertTrue(gpu.gpuMeshDraw(0).additive);
        assertFalse(gpu.gpuMeshDraw(1).additive);

        var vanilla = effect.extract(camera, 1, false);
        assertEquals(2, vanilla.texturedQuads());
        var order = new ArrayList<RenderType>();
        var collector = new SubmitNodeStorage() {
            @Override public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
                order.add(type);
            }
        };
        vanilla.submit(new SubmitCustomGeometryEvent(null, collector, new PoseStack(), List.of()));
        var glass = vanilla.batch(texture, false);
        var light = vanilla.meshBatch(texture, true);
        assertEquals(List.of(glass.renderType(), light.renderType()), order);
        assertEquals(4, capture(glass).count);
        assertEquals(128, capture(glass).minAlpha);
        var additive = capture(light);
        assertEquals(4, additive.count);
        assertTrue(additive.minAlpha > 0 && additive.minAlpha < 128, "Apply the additive rim after fading");
    }

    @Test
    void sameBakedCrystalUsesDifferentUniformsAndClearsOldDrawSlots() {
        ObjMesh crystal = ObjMesh.parse(INLINE_OBJ, null, false);
        ObjMeshCache.putForTest(INLINE_MESH_ID, false, crystal);
        var riseDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:crystal_rise",
                  "phases": {
                    "main": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "main",
                          "duration": 2.0,
                          "mesh": {
                            "resource": "runrender:models/vfx/inline_crystal.obj",
                            "dissolveOverLife": [[0.0, 1.0], [1.0, 0.0]],
                            "dissolveEdgeWidth": 0.075,
                            "dissolveEdgeColor": [0.70, 0.97, 1.0],
                            "dissolveScale": 4.6
                          }
                        },
                        {
                          "id": "side",
                          "duration": 2.0,
                          "mesh": {
                            "resource": "runrender:models/vfx/inline_crystal.obj",
                            "dissolveOverLife": [[0.0, 1.0], [1.0, 0.0]],
                            "dissolveEdgeWidth": 0.075,
                            "dissolveEdgeColor": [0.70, 0.97, 1.0],
                            "dissolveScale": 6.2
                          }
                        },
                        {
                          "id": "accent",
                          "duration": 2.0,
                          "mesh": {
                            "resource": "runrender:models/vfx/inline_crystal.obj",
                            "dissolveOverLife": [[0.0, 1.0], [1.0, 0.0]],
                            "dissolveScale": 3.4
                          }
                        }
                      ]
                    }
                  }
                }
                """);
        var erodeDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:crystal_erosion",
                  "phases": {
                    "main": {
                      "duration": 2.4,
                      "elements": [
                        { "id": "a", "duration": 2.4, "mesh": { "resource": "runrender:models/vfx/inline_crystal.obj", "dissolveOverLife": [[0.0, 0.0], [0.95, 1.0], [1.0, 1.0]] } },
                        { "id": "b", "duration": 2.4, "mesh": { "resource": "runrender:models/vfx/inline_crystal.obj", "dissolveOverLife": [[0.0, 0.0], [0.95, 1.0], [1.0, 1.0]] } },
                        { "id": "c", "duration": 2.4, "mesh": { "resource": "runrender:models/vfx/inline_crystal.obj", "dissolveOverLife": [[0.0, 0.0], [0.95, 1.0], [1.0, 1.0]] } }
                      ]
                    }
                  }
                }
                """);

        VfxPlayback rise = playback("crystal_rise", riseDef);
        assertEquals(0, rise.extract(camera(), 1, true).gpuMeshDrawCount());
        for (int i = 0; i < 18; i++) assertTrue(rise.tick(null));

        VfxGeometry geometry = rise.extract(camera(), 1, true);
        assertEquals(3, geometry.gpuMeshDrawCount());
        var main = geometry.gpuMeshDraw(0);
        var side = geometry.gpuMeshDraw(1);
        assertSame(crystal, main.mesh);
        assertSame(main.mesh, side.mesh);
        assertTrue(main.dissolve > 0 && main.dissolve < 1);
        assertNotEquals(main.dissolveSpec.dissolveScale(), side.dissolveSpec.dissolveScale());
        assertEquals(0.24f, crystal.minY(), 1e-6f);
        assertEquals(1.0f / (2.26f - 0.24f), crystal.inverseHeight(), 1e-6f);
        assertEquals(176, GpuMeshCache.MESH_PARAMS_UBO_SIZE);

        ByteBuffer storage = ByteBuffer.allocateDirect(8 + GpuMeshCache.MESH_PARAMS_UBO_SIZE)
                .order(ByteOrder.nativeOrder());
        int base = 8;
        storage.position(base);
        GpuMeshCache.packMeshParamsForTest(main, storage);
        assertEquals(storage.capacity(), storage.position());
        assertEquals(main.dissolve, storage.getFloat(base + 144));
        assertEquals(crystal.minY(), storage.getFloat(base + 148));
        assertEquals(crystal.inverseHeight(), storage.getFloat(base + 152));
        assertEquals(0.075f, storage.getFloat(base + 156));
        assertEquals(0.70f, storage.getFloat(base + 160));
        assertEquals(0.97f, storage.getFloat(base + 164));
        assertEquals(1.0f, storage.getFloat(base + 168));
        assertEquals(4.6f, storage.getFloat(base + 172));

        var erode = playback("crystal_erosion", erodeDef);
        geometry = erode.extract(camera(), 1, true);
        assertEquals(3, geometry.gpuMeshDrawCount());
        assertEquals(0.0f, geometry.gpuMeshDraw(0).dissolve);
        for (int i = 0; i < 47; i++) assertTrue(erode.tick(null));
        assertEquals(0, erode.extract(camera(), 1, true).gpuMeshDrawCount());

        VfxGeometry recycled = rise.extract(camera(), 1, true);
        var slot = recycled.gpuMeshDraw(0);
        recycled.begin(camera());
        recycled.gpuMesh(crystal, null, 0, 0, 0, 1, 1, 1, IDENTITY, 0,
                0xffffffff, 0.7, 0.5, false, 0, 0, 1, 1);
        assertSame(slot, recycled.gpuMeshDraw(0));
        assertNull(slot.dissolveSpec);
        storage.position(base);
        GpuMeshCache.packMeshParamsForTest(slot, storage);
        for (int i = 144; i < 176; i += 4) assertEquals(0.0f, storage.getFloat(base + i));
    }

    @Test
    void proceduralMeshUsesBothRoutes() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:procedural_dissolve","phases":{"main":{"duration":1,
                  "elements":[{"id":"cube","duration":1,"mesh":{"shape":"CUBE","dissolveOverLife":0.5}}]
                }}}
                """);
        var mesh = (VisualSpec.Mesh) def.phases().get("main").elements().getFirst().visual();
        assertTrue(mesh.resource().startsWith("runrender:procedural/cube"));
        VfxPlayback playback = playback("procedural_dissolve", def);
        VfxGeometry gpu = playback.extract(camera(), 1, true);
        assertEquals(1, gpu.gpuMeshDrawCount());
        assertEquals(0.5f, gpu.gpuMeshDraw(0).dissolve);
        assertEquals(-0.5f, gpu.gpuMeshDraw(0).mesh.minY());

        VfxGeometry vanilla = playback.extract(camera(), 1, false);
        assertEquals(0, vanilla.gpuMeshDrawCount());
        assertEquals(6, vanilla.meshQuads);
        var captured = capture(vanilla.batch(null, false));
        assertEquals(-0.5f, captured.minY, 1e-6f);
        assertEquals(0.0f, captured.maxY, 1e-6f);
        assertEquals(128, captured.minAlpha);
    }

    private static VfxPlayback playback(String name, dev.runrender.model.SkillDefinition def) {
        return new VfxPlayback(501L, Identifier.parse("test:" + name), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
    }

    private static CameraRenderState camera() {
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        return camera;
    }

    private static Bounds capture(VfxGeometry.QuadBatch batch) {
        var capture = new Bounds();
        batch.render(new PoseStack().last(), capture);
        return capture;
    }

    private static final class Bounds implements VertexConsumer {
        int count;
        int minAlpha = 255;
        int firstTint;
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            count++;
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            minAlpha = Math.min(minAlpha, a);
            return this;
        }
        @Override public VertexConsumer setColor(int argb) {
            if (count == 1) firstTint = argb;
            minAlpha = Math.min(minAlpha, ARGB.alpha(argb));
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
