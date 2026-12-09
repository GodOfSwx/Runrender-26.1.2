package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.EmitterSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class BuiltinPrimitivesVdfTest {
    private static final List<String> BUILTIN_VDFS = List.of(
            "billboard",
            "plane",
            "radial",
            "beam",
            "ribbon",
            "arc",
            "distortion",
            "volume",
            "mesh",
            "particle_emitter",
            "particle_trail",
            "particle_vortex",
            "particle_bounce",
            "paths",
            "ground_follow",
            "phases_params",
            "shape_3d",
            "arc_blade_3d",
            "tube_3d",
            "shards_velocity_3d",
            "prism_javelin",
            "solaris_beam",
            "void_singularity",
            "wormhole"
    );

    @AfterEach
    void tearDown() {
        ObjMeshCache.clear();
    }

    @Test
    void builtinUnitCubeObjAndSpriteAtlasLoadCleanly() throws Exception {
        String cubeObj = readUtf8("/assets/runrender/models/vfx/unit_cube.obj");
        ObjMesh mesh = ObjMesh.parse(cubeObj, null, false);
        assertEquals(6, mesh.quadCount());
        assertEquals(12, mesh.triangleCount());

        String wormholeObj = readUtf8("/assets/runrender/models/vfx/wormhole_funnel.obj");
        ObjMesh wormholeMesh = ObjMesh.parse(wormholeObj, null, false);
        assertEquals(2880, wormholeMesh.quadCount());
        assertEquals(5760, wormholeMesh.triangleCount());

        try (InputStream gridPng = BuiltinPrimitivesVdfTest.class.getResourceAsStream(
                "/assets/runrender/textures/vfx/wormhole_grid.png")) {
            assertNotNull(gridPng, "Missing wormhole_grid.png");
            byte[] header = gridPng.readNBytes(8);
            assertEquals(8, header.length);
            assertEquals((byte) 0x89, header[0]);
        }

        try (InputStream png = BuiltinPrimitivesVdfTest.class.getResourceAsStream(
                "/assets/runrender/textures/vfx/tiles_2x2.png")) {
            assertNotNull(png, "Missing tiles_2x2.png");
            byte[] header = png.readNBytes(8);
            assertEquals(8, header.length);
            assertEquals((byte) 0x89, header[0]);
            assertEquals((byte) 'P', header[1]);
            assertEquals((byte) 'N', header[2]);
            assertEquals((byte) 'G', header[3]);
        }
    }

    @Test
    void everyBuiltinPrimitiveVdfLoadsValidatesAssetsAndEmitsGeometry() throws Exception {
        String cubeObj = readUtf8("/assets/runrender/models/vfx/unit_cube.obj");
        ObjMesh unitCube = ObjMesh.parse(cubeObj, null, false);
        ObjMeshCache.putForTest(Identifier.parse("runrender:models/vfx/unit_cube.obj"), false, unitCube);
        ObjMeshCache.putForTest(Identifier.parse("runrender:models/vfx/wormhole_funnel.obj"), false,
                ObjMesh.parse(readUtf8("/assets/runrender/models/vfx/wormhole_funnel.obj"), null, false));
        cachePrismJavelin();

        CameraRenderState cam = new CameraRenderState();
        cam.pos = new Vec3(0.0, 0.5, -4.0);
        cam.orientation = new Quaternionf();

        for (String name : BUILTIN_VDFS) {
            String json = readUtf8("/assets/runrender/vdf/" + name + ".vdf.json");
            SkillDefinition def = VdfJsonReader.load(json);
            assertEquals("runrender:" + name, def.id(), "Mismatched VDF id for " + name);

            verifyReferencedAssetsExist(def);

            var playback = new VfxPlayback(
                    1L, Identifier.parse(def.id()), def, null, false, -1, false,
                    Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
            boolean sawGeometry = false;
            for (int tick = 0; tick < 12; tick++) {
                if (!playback.tick(null)) break;
                VfxGeometry geom = playback.extract(cam, 1.0F);
                if (geom.count() > 0) {
                    sawGeometry = true;
                    break;
                }
            }
            assertTrue(sawGeometry, "Expected non-empty geometry count for builtin VDF runrender:" + name);
        }
    }

    @Test
    void prismJavelinUsesForwardMeshAndStartsWakeOnlyInFlight() throws Exception {
        ObjMesh javelin = cachePrismJavelin();
        SkillDefinition def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/prism_javelin.vdf.json"));
        var playback = new VfxPlayback(9L, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(90, 0), Map.of("power", 1.35));
        var cam = new CameraRenderState();
        cam.pos = new Vec3(2, 0.5, -4);
        cam.orientation = new Quaternionf();

        for (int i = 0; i < 5; i++) assertTrue(playback.tick(null));
        var charged = playback.extract(cam, 1.0F, true);
        assertEquals(1, charged.gpuMeshDrawCount());
        assertSame(javelin, charged.gpuMeshDraw(0).mesh);
        assertEquals(0, charged.ribbonQuads);

        playback.signal("release");
        for (int i = 0; i < 5; i++) assertTrue(playback.tick(null));
        assertEquals("flight", playback.currentPhase());
        var flight = playback.extract(cam, 0.75F, true);
        assertEquals(1, flight.gpuMeshDrawCount());
        var draw = flight.gpuMeshDraw(0);
        assertSame(javelin, draw.mesh);
        assertEquals(-1.0, draw.basis[6], 1e-5);
        assertEquals(1.0, draw.sz, 1e-5);
        assertTrue(flight.ribbonQuads > 0);

        playback.signal("hit");
        for (int i = 0; i < 2; i++) assertTrue(playback.tick(null));
        assertEquals("impact", playback.currentPhase());
        assertEquals(19, playback.extract(cam, 1.0F, true).gpuMeshDrawCount());
    }

    @Test
    void phasesParamsRespondsToParamAndSignalTransitions() throws Exception {
        String json = readUtf8("/assets/runrender/vdf/phases_params.vdf.json");
        SkillDefinition def = VdfJsonReader.load(json);
        var playback = new VfxPlayback(
                7L, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertEquals("advance", playback.currentPhase());

        for (int i = 0; i < 21; i++) {
            assertTrue(playback.tick(null));
        }
        assertEquals("hold", playback.currentPhase());

        playback.setParam("scale", 2.0);
        playback.signal("trigger");
        assertTrue(playback.tick(null));
        assertEquals("burst", playback.currentPhase());
    }

    private static ObjMesh cachePrismJavelin() throws Exception {
        String modelPath = "models/vfx/prism_javelin.obj";
        ObjMesh mesh = ObjMesh.parse(readUtf8("/assets/runrender/" + modelPath), null, false);
        assertTrue(mesh.triangleCount() > 0, "The javelin must have renderable faces");
        ObjMeshCache.putForTest(Identifier.fromNamespaceAndPath("runrender", modelPath), false, mesh);
        return mesh;
    }

    private static void verifyReferencedAssetsExist(SkillDefinition def) {
        for (var phase : def.phases().values()) {
            for (var el : phase.elements()) {
                if (el.material() != null && el.material().texture() != null) {
                    assertAssetExists(el.material().texture());
                }
                if (el.visual() instanceof VisualSpec.Mesh mesh) {
                    assertAssetExists(mesh.resource());
                }
                EmitterSpec.Spec emit = el.emitter();
                if (emit != null && emit.mesh() != null) {
                    assertAssetExists(emit.mesh().resource());
                }
            }
        }
    }

    private static void assertAssetExists(String assetId) {
        Identifier id = Identifier.parse(assetId);
        if (ProceduralMesh3D.isProcedural(id)) {
            ObjMesh mesh = ProceduralMesh3D.build(id, false);
            assertTrue(mesh.quadCount() > 0 && mesh.triangleCount() > 0,
                    "Procedural mesh must emit non-empty geometry: " + assetId);
            return;
        }
        String resourcePath = "/assets/" + id.getNamespace() + "/" + id.getPath();
        assertNotNull(
                BuiltinPrimitivesVdfTest.class.getResource(resourcePath),
                "Referenced asset missing on classpath: " + resourcePath);
    }

    private static String readUtf8(String path) throws Exception {
        try (InputStream stream = BuiltinPrimitivesVdfTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing test resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
