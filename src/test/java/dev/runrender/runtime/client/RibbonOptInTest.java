package dev.runrender.runtime.client;

import com.mojang.blaze3d.systems.SamplerCache;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.VisualSpec.Ribbon.Style;
import dev.runrender.presentation.RibbonSpline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class RibbonOptInTest {
    private static final Identifier TEX = Identifier.fromNamespaceAndPath("runrender", "test/repeat_probe");

    @Test
    void twoOrthogonalCrossPlanesAreIndependentOfCameraAndPreserveEndsUnderCap() {
        Vec3 camera = new Vec3(8, 3, -6);
        var a = cross(Vec3.ZERO, 6);
        var b = cross(camera, 6);
        assertEquals(5 * 8, a.size());
        assertEquals(a.size(), b.size());
        for (int i = 0; i < a.size(); i++) {
            assertTrue(a.get(i).p().distanceTo(b.get(i).p().add(camera)) < 1e-5);
        }
        var axisA = a.get(1).p().subtract(a.get(0).p());
        var axisB = a.get(5).p().subtract(a.get(4).p());
        assertEquals(0, axisA.dot(axisB), 1e-6);
        assertEquals(1, axisA.length(), 1e-6);
        assertEquals(1, axisB.length(), 1e-6);

        int sourceRows = 390;
        var capped = cross(Vec3.ZERO, sourceRows);
        assertEquals((RibbonSpline.MAX_OUTPUT_POINTS - 1) * 8, capped.size());
        assertEquals(0, capped.getFirst().p().z, 1e-5);
        assertEquals(sourceRows - 1, capped.getLast().p().z, 1e-5);
    }

    @Test
    void curvedCrossTransportsFrameWithoutNormalFlips() {
        var g = geometryAt(Vec3.ZERO);
        g.beginAnimatedRibbon(1, 0, 0, 0, false);
        int rows = 43;
        var path = new ArrayList<Vec3>();
        for (int i = 0; i < rows; i++) {
            var p = new Vec3(Math.cos(i * 0.18), 0.13 * i, Math.sin(i * 0.18));
            path.add(p);
            g.stripPoint(p.x, p.y, p.z, 1, 0xFFFFFFFF, 0, 1, 0, i);
        }
        var batch = g.repeatingRibbonBatch(TEX);
        assertEquals(2 * (rows - 1), g.finishCrossStrip(batch));
        var vertices = vertices(batch);
        Vec3 previous = null;
        for (int i = 0; i < rows; i++) {
            int n = i == 0 ? 0 : (i - 1) * 8 + 2;
            Vec3 a = i == 0 ? vertices.get(n + 1).p().subtract(vertices.get(n).p())
                    : vertices.get(n).p().subtract(vertices.get(n + 1).p());
            Vec3 b = i == 0 ? vertices.get(n + 5).p().subtract(vertices.get(n + 4).p())
                    : vertices.get(n + 4).p().subtract(vertices.get(n + 5).p());
            Vec3 tangent = path.get(Math.min(rows - 1, i + 1)).subtract(path.get(Math.max(0, i - 1))).normalize();
            assertEquals(0, a.dot(tangent), 1e-5);
            assertEquals(0, a.dot(b), 1e-5);
            if (previous != null) assertTrue(a.dot(previous) > 0.9);
            previous = a;
        }
    }

    @Test
    void twistIsDegreesPerBlockAndScrollDoesNotWrapEachVertex() {
        var g = geometryAt(Vec3.ZERO);
        g.beginAnimatedRibbon(1, 90, 1, 0.75, false);
        line(g, 3);
        var batch = g.repeatingRibbonBatch(TEX);
        assertSame(RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE, batch.renderType().pipeline());
        assertEquals(2, g.finishSurfaceStrip(batch));
        var vertices = vertices(batch);
        assertEquals(0.5, vertices.get(0).p().x, 1e-6);
        assertEquals(0, vertices.get(0).p().y, 1e-6);
        assertEquals(0.5, vertices.get(3).p().y, 1e-6);
        assertEquals(0, vertices.get(3).p().x, 1e-6);
        assertEquals(0.25, vertices.get(0).v(), 1e-6);
        assertEquals(1.25, vertices.get(3).v(), 1e-6);
        assertEquals(1.25, vertices.get(4).v(), 1e-6);
        assertEquals(2.25, vertices.get(6).v(), 1e-6);

        g.begin(cameraAt(Vec3.ZERO));
        g.beginAnimatedRibbon(1, 90, 1, 1.75, false);
        line(g, 3);
        assertEquals(2, g.finishSurfaceStrip(batch));
        assertEquals(vertices, vertices(batch)); // same geometry and texture phase one cycle later
        g.begin(cameraAt(Vec3.ZERO));
        g.beginAnimatedRibbon(1, 90, 1, 0.75, false);
        line(g, 3);
        assertEquals(8, g.finishTubeStrip(batch, 4));
        var tube = vertices(batch);
        // Tube's first ring starts at -X, second starts at -Y after 90 degrees of twist.
        assertEquals(-0.5, tube.get(0).p().x, 1e-6);
        assertEquals(-0.5, tube.get(3).p().y, 1e-6);
        assertEquals(1.25, tube.get(3).v(), 1e-6);
    }

    @Test
    void repeatingRibbonSelectsRealMinecraftSamplerModes() {
        boolean[] requested = {false};
        VfxGeometry.ribbonRepeatSampler(new SamplerCache() {
            @Override
            public GpuSampler getSampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, boolean mipmaps) {
                assertEquals(AddressMode.CLAMP_TO_EDGE, u);
                assertEquals(AddressMode.REPEAT, v);
                assertEquals(FilterMode.LINEAR, min);
                assertEquals(FilterMode.LINEAR, mag);
                assertFalse(mipmaps);
                requested[0] = true;
                return null;
            }
        });
        assertTrue(requested[0]);
    }

    @Test
    void enhancedAdditiveRibbonsUseCustomAutoButKeepAlphaAndUvOnFallback() {
        var scrolling = additiveRibbon("\"uvScroll\":1");
        var slash = additiveRibbon("\"style\":\"SLASH\"");
        var camera = cameraAt(new Vec3(2, 3, -6));
        try {
            ShaderPackCompat.setMode(ShaderPackCompat.Mode.AUTO);
            ShaderPackCompat.setTestDetectorOverride(() -> false);
            var repeatGeometry = scrolling.extract(camera, 0.6f, false);
            var additiveRepeat = repeatGeometry.repeatingRibbonBatch(TEX, true);
            var alphaRepeat = repeatGeometry.repeatingRibbonBatch(TEX);
            assertNotSame(additiveRepeat, alphaRepeat);
            assertSame(VfxGeometry.MESH_TEXTURED_ADDITIVE_PIPELINE, additiveRepeat.renderType().pipeline());
            assertSame(alphaRepeat.renderType(), additiveRepeat.renderType(true));
            assertSame(RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE, additiveRepeat.renderType(true).pipeline());
            var repeatedVertices = vertices(additiveRepeat);
            assertTrue(repeatedVertices.stream().anyMatch(v -> v.v() > 1));
            assertEquals(0, alphaRepeat.vertexCount());

            // Built-in slash texture is absent headlessly; its untextured route still proves
            // bounded-slash extraction preserves blend. The textured route uses the same batch API.
            var slashGeometry = slash.extract(camera, 0.6f, false);
            var additiveSlash = slashGeometry.batch(null, true);
            var alphaSlash = slashGeometry.batch(null, false);
            assertTrue(additiveSlash.vertexCount() > 0);
            assertEquals(0, alphaSlash.vertexCount());
            assertSame(VfxGeometry.ADDITIVE_COLOR_PIPELINE, additiveSlash.renderType().pipeline());
            var texturedSlash = slashGeometry.batch(RibbonTextures.SLASH, true);
            assertSame(VfxGeometry.MESH_TEXTURED_ADDITIVE_PIPELINE, texturedSlash.renderType().pipeline());
            assertSame(RenderTypes.entityTranslucentEmissive(RibbonTextures.SLASH), texturedSlash.renderType(true));

            for (var mode : ShaderPackCompat.Mode.values()) {
                ShaderPackCompat.setMode(mode);
                ShaderPackCompat.setTestDetectorOverride(() -> mode == ShaderPackCompat.Mode.AUTO);
                scrolling.extract(camera, 0.6f, false);
                slash.extract(camera, 0.6f, false);
                assertEquals(repeatedVertices, vertices(alphaRepeat), "original repeat UVs in " + mode);
                assertEquals(0, additiveRepeat.vertexCount());
                assertTrue(alphaSlash.vertexCount() > 0);
                assertEquals(0, additiveSlash.vertexCount());
            }
        } finally {
            ShaderPackCompat.resetForTest();
        }
    }

    private static VfxPlayback additiveRibbon(String options) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:additive_ribbon","materials":{
                  "flare":{"color":[1,1,1,0.7],"blend":"ADDITIVE","texture":"%s"}},
                 "phases":{"active":{"duration":1.1,"elements":[
                  {"id":"flare","duration":0.9,"material":"flare","path":{"kind":"LINEAR","from":[0,0.5,0],"to":[0,0.5,5]},
                   "ribbon":{"facing":"SURFACE","spacing":0.12,"lifetime":0.6,"tileLength":0.2,%s}}
                 ]}}}
                """.formatted(TEX, options));
        var playback = new VfxPlayback(1, Identifier.parse(def.id()), def, def.initialPhase(), false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 10; i++) assertTrue(playback.tick(null));
        return playback;
    }

    @Test
    void generatedStylesAreDeterministicDistinctAndSeamless() {
        for (Style style : List.of(Style.WIND, Style.FLOW, Style.BEAM)) {
            for (int i = 0; i < 21; i++) {
                double u = i / 20.0;
                assertEquals(RibbonTextures.pixel(style, u, 0), RibbonTextures.pixel(style, u, 1));
                assertEquals(RibbonTextures.pixel(style, u, 0.25), RibbonTextures.pixel(style, u, -1.75));
            }
        }
        assertEquals(RibbonTextures.pixel(Style.FLOW, 0, 0.29), RibbonTextures.pixel(Style.FLOW, 1, 0.29));
        assertEquals(0, ARGB.alpha(RibbonTextures.pixel(Style.WIND, 0, 0.29)));
        assertEquals(0, ARGB.alpha(RibbonTextures.pixel(Style.WIND, 1, 0.29)));
        assertTrue(ARGB.alpha(RibbonTextures.pixel(Style.BEAM, 0.5, 0.29))
                > ARGB.alpha(RibbonTextures.pixel(Style.BEAM, 0.18, 0.29)));
        assertNotEquals(RibbonTextures.pixel(Style.FLOW, 0.48, 0.28), RibbonTextures.pixel(Style.WIND, 0.48, 0.28));
        assertNotEquals(RibbonTextures.pixel(Style.FLOW, 0.48, 0.28), RibbonTextures.pixel(Style.FLOW, 0.48, 0.61));
    }

    @Test
    void crossTubeAndBeamEmitBoundedRibbonGeometryFromHeadlessPlayback() {
        int crossQuads = play("""
                {"vdf_version":2,"id":"test:wind_helix","phases":{"active":{"duration":1.1,"elements":[
                  {"id":"wind","duration":0.9,"path":{"kind":"HELIX","center":[0,0.4,0],"radius":1.4,"height":2.8,"turns":1.5},
                   "ribbon":{"facing":"CROSS","style":"WIND","spacing":0.12,"lifetime":0.6,"widthOverLife":[[0,0.35],[1,0.35]],"subdivisions":2,"uvScroll":1.2,"twistRate":35}}
                ]}}}""", "test:wind_helix");
        assertTrue(crossQuads >= 8);
        assertTrue(crossQuads <= 2 * (RibbonSpline.MAX_OUTPUT_POINTS - 1));
        assertEquals(0, crossQuads % 2);

        int tubeQuads = play("""
                {"vdf_version":2,"id":"test:flame_stream","phases":{"active":{"duration":1.1,"elements":[
                  {"id":"flame","duration":0.9,"path":{"kind":"LINEAR","from":[0,0.5,0],"to":[0,0.5,5.0]},
                   "ribbon":{"facing":"TUBE","tubeSides":8,"style":"FLOW","spacing":0.14,"lifetime":0.6,"widthOverLife":[[0,0.3],[1,0.3]],"subdivisions":2,"uvScroll":-1.5}}
                ]}}}""", "test:flame_stream");
        assertTrue(tubeQuads >= 32);
        assertTrue(tubeQuads <= 8 * (RibbonSpline.MAX_OUTPUT_POINTS - 1));
        assertEquals(0, tubeQuads % 8);

        assertTrue(play("""
                {"vdf_version":2,"id":"test:beam_ribbon","phases":{"active":{"duration":1.1,"elements":[
                  {"id":"beam","duration":0.72,"path":{"kind":"LINEAR","from":[0,0,0],"to":[0,0,4]},
                   "ribbon":{"facing":"SURFACE","style":"BEAM","spacing":0.1,"uvScroll":-0.45,"edgeSoftness":0.4}}
                ]}}}""", "test:beam_ribbon") >= 4);
    }

    private static int play(String json, String id) {
        var def = VdfJsonReader.load(json);
        var p = new VfxPlayback(1, Identifier.parse(id), def, def.initialPhase(), false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 10; i++) assertTrue(p.tick(null));
        return p.extract(cameraAt(new Vec3(2, 3, -6)), 0.6f).ribbonQuads;
    }

    private static List<Sample> cross(Vec3 camera, int rows) {
        var g = geometryAt(camera);
        g.beginAnimatedRibbon(1, 29, 2, 0.27, false);
        line(g, rows);
        var batch = g.repeatingRibbonBatch(TEX);
        assertEquals(2 * Math.min(rows - 1, RibbonSpline.MAX_OUTPUT_POINTS - 1), g.finishCrossStrip(batch));
        return vertices(batch);
    }

    private static void line(VfxGeometry g, int rows) {
        for (int i = 0; i < rows; i++) g.stripPoint(0, 0, i, 1, 0xFFFFFFFF, 0, 1, 0, i);
    }

    private static CameraRenderState cameraAt(Vec3 camera) {
        var state = new CameraRenderState();
        state.pos = camera;
        state.orientation = new Quaternionf();
        return state;
    }

    private static VfxGeometry geometryAt(Vec3 camera) {
        var g = new VfxGeometry(1);
        g.begin(cameraAt(camera));
        return g;
    }

    private record Sample(Vec3 p, float v) {}

    private static List<Sample> vertices(VfxGeometry.QuadBatch batch) {
        List<Sample> out = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            private Vec3 pos;

            @Override public VertexConsumer addVertex(float x, float y, float z) { pos = new Vec3(x, y, z); return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setColor(int color) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { out.add(new Sample(pos, v)); return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        return out;
    }
}
