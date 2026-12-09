package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class MeshGeometryTest {
    @AfterEach
    void tearDown() {
        ObjMeshCache.clear();
    }

    @Test
    void parsesTrianglesQuadsNgonsNegativeIndicesMtlAndAutoNormals() {
        String mtl = """
                newmtl azure
                Kd 0.2 0.6 1.0
                """;
        String obj = """
                mtllib sample.mtl
                v 0 0 0
                v 1 0 0
                v 1 1 0
                v 0 1 0
                v -0.5 0.5 0
                vt 0.0 0.25
                vt 1.0 0.75
                usemtl azure
                f 1/1 2/2 3/2 4/1
                f -5 -4 -3
                f 1 2 3 4 5
                """;
        ObjMesh unflipped = ObjMesh.parse(obj, mtl, false);
        assertEquals(4, unflipped.quadCount()); // 1 quad + 1 tri (deg quad) + 1 pentagon paired into 2 quads
        assertEquals(0.25f, unflipped.uvs()[1], 1e-5f);
        assertEquals(0.0f, unflipped.normals()[0], 1e-5f);
        assertEquals(0.0f, unflipped.normals()[1], 1e-5f);
        assertEquals(1.0f, unflipped.normals()[2], 1e-5f);
        assertEquals(0.2f, unflipped.colors()[0], 1e-5f);
        assertEquals(0.6f, unflipped.colors()[1], 1e-5f);
        assertEquals(1.0f, unflipped.colors()[2], 1e-5f);

        ObjMesh flipped = ObjMesh.parse(obj, mtl, true);
        assertEquals(0.75f, flipped.uvs()[1], 1e-5f);
        assertEquals("sample.mtl", ObjMesh.extractFirstMtllib(obj));
    }

    @Test
    void detailedObjLoadsAndSplitsSolidVsAdditivePasses() {
        String objText = buildCylinderGridObj(16, 16, false);
        String mtlText = """
                newmtl blade_mat
                Kd 0.8 0.9 1.0
                """;
        String vdfJson = """
                {
                  "vdf_version": 2,
                  "id": "test:sword",
                  "phases": {
                    "pose": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "solid_mesh",
                          "duration": 2.0,
                          "material": { "color": [1.0, 1.0, 1.0, 1.0], "blend": "ALPHA" },
                          "mesh": { "resource": "test:blade.obj", "shading": 0.72, "rimStrength": 0.45 }
                        },
                        {
                          "id": "aura_mesh",
                          "duration": 2.0,
                          "scale": [1.08, 1.08, 1.08],
                          "material": { "color": [0.35, 0.85, 1.0, 0.45], "blend": "ADDITIVE" },
                          "mesh": { "resource": "test:blade.obj", "shading": 0.0, "rimStrength": 1.2 }
                        }
                      ]
                    }
                  }
                }
                """;

        ObjMesh swordMesh = ObjMesh.parse(objText, mtlText, false);
        assertTrue(swordMesh.quadCount() >= 200, "Expected detailed mesh quads, got " + swordMesh.quadCount());
        ObjMeshCache.putForTest(Identifier.parse("test:blade.obj"), false, swordMesh);

        var def = VdfJsonReader.load(vdfJson);
        var playback = new VfxPlayback(7L, Identifier.parse("test:sword"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 6; i++) {
            assertTrue(playback.tick(null));
        }

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 1.5, -4.0)), 1.0F);
        assertEquals(swordMesh.quadCount() * 2, extracted.meshQuads);
        assertEquals(0, extracted.texturedQuads());

        List<Integer> solidColors = captureVertexColors(extracted.meshBatch(null, false));
        List<Integer> additiveColors = captureVertexColors(extracted.meshBatch(null, true));
        assertEquals(swordMesh.quadCount() * 4, solidColors.size());
        assertFalse(additiveColors.isEmpty());
        long distinctRgb = solidColors.stream().map(c -> c & 0xFFFFFF).distinct().count();
        assertTrue(distinctRgb > 8, "Expected multi-faceted directional + Fresnel shading, distinctRgb=" + distinctRgb);
    }

    @Test
    void texturedMeshRoutesToTexturedBatchAndPreservesNegativeScaleWinding() {
        ObjMesh tri = ObjMesh.parse("""
                v 0 0 0
                v 1 0 0
                v 0 1 0
                vt 0 0
                vt 1 0
                vt 0 1
                f 1/1 2/2 3/3
                """, null, false);
        ObjMeshCache.putForTest(Identifier.parse("runrender:blade_tri"), false, tri);

        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:tex_mesh",
                  "phases": {
                    "cast": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "blade",
                        "scale": [-1.0, 1.0, 1.0],
                        "material": { "color": [1, 1, 1, 1], "texture": "runrender:textures/vfx/beam.png" },
                        "mesh": { "resource": "runrender:blade_tri", "shading": 0.6, "rimStrength": 0.4 }
                      }]
                    }
                  }
                }
                """);
        var playback = new VfxPlayback(8L, Identifier.parse("test:tex_mesh"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(playback.tick(null));

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 0, -4)), 1.0F);
        assertEquals(1, extracted.meshQuads);
        assertEquals(1, extracted.texturedQuads());
    }

    @Test
    void texturedTriangleMeshLoadsMtlTextureMappingAndDeduplicatesGpuVertices() {
        String objText = buildCylinderGridObj(12, 12, true);
        String mtlText = """
                newmtl sword_tex
                Kd 1.0 1.0 1.0
                map_Kd blade-texture.png
                """;
        String vdfJson = """
                {
                  "vdf_version": 2,
                  "id": "test:textured_blade",
                  "phases": {
                    "pose": {
                      "duration": 2.0,
                      "elements": [{
                        "id": "blade",
                        "duration": 2.0,
                        "material": { "color": [1.0, 1.0, 1.0, 1.0], "blend": "ALPHA" },
                        "mesh": { "resource": "test:textured_blade.obj", "shading": 0.65, "rimStrength": 0.42, "flipV": true }
                      }]
                    }
                  }
                }
                """;

        ObjMesh mesh = ObjMesh.parse(objText, mtlText, true);
        assertEquals(12 * 12 * 2, mesh.quadCount());
        assertEquals(12 * 12 * 2, mesh.triangleCount());
        assertTrue(mesh.gpuVertexCount() < mesh.triangleCount() * 2,
                "Expected shared GPU vertex deduplication, got " + mesh.gpuVertexCount());
        assertEquals(mesh.triangleCount() * 3, mesh.triIndices().length);
        for (int index : mesh.triIndices()) {
            assertTrue(index >= 0 && index < mesh.gpuVertexCount());
        }
        assertEquals("blade-texture.png", mesh.defaultTextureMap());
        assertEquals(Identifier.parse("test:textures/vfx/blade-texture.png"),
                ObjMeshCache.resolveDefaultTexture(null, Identifier.parse("test:models/vfx/textured_blade.obj"),
                        mesh.defaultTextureMap()));
        ObjMeshCache.putForTest(Identifier.parse("test:textured_blade.obj"), true, mesh);

        var def = VdfJsonReader.load(vdfJson);
        var playback = new VfxPlayback(9L, Identifier.parse("test:textured_blade"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 6; i++) {
            assertTrue(playback.tick(null));
        }

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 1.5, -4.0)), 1.0F);
        assertEquals(mesh.quadCount(), extracted.meshQuads);
        assertEquals(mesh.quadCount(), extracted.texturedQuads());

        // Verify VfxGeometry GPU static mesh queue telemetry & slot reuse across frames
        double[] idBasis = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        VfxGeometry gpuGeom = new VfxGeometry(77L);
        Identifier tex = Identifier.parse("test:textures/vfx/blade-texture.png");
        gpuGeom.begin(cameraAt(new Vec3(1000, 64, -1000)));
        gpuGeom.gpuMesh(mesh, tex, 1000, 64, -996, 2.85, 2.85, 2.85, idBasis, 0, 0xFFFFFFFF, 0.65, 0.42, false, 0f, 0f, 1f, 1f);
        assertEquals(1, gpuGeom.gpuMeshDrawCount());
        assertEquals(mesh.quadCount(), gpuGeom.meshQuads);
        assertEquals(mesh.quadCount(), gpuGeom.texturedQuads());
        assertTrue(gpuGeom.hasGeometry());
        assertEquals(0f, gpuGeom.gpuMeshDraw(0).relX, 1e-4f);
        assertEquals(4f, gpuGeom.gpuMeshDraw(0).relZ, 1e-4f);
        gpuGeom.begin(cameraAt(Vec3.ZERO));
        assertEquals(0, gpuGeom.gpuMeshDrawCount());
        assertFalse(gpuGeom.hasGeometry());
    }

    @Test
    void gpuMeshParamsUniformPacksContinuousShadingRimAdditiveAndReflectionNormals() {
        VfxGeometry.GpuMeshDraw draw = new VfxGeometry.GpuMeshDraw();
        draw.basis[0] = 1f; draw.basis[4] = 1f; draw.basis[8] = 1f;
        draw.relX = 1.5f; draw.relY = -0.5f; draw.relZ = 4.0f;
        draw.sx = -2.0; draw.sy = 4.0; draw.sz = 2.0; // negative determinant flips normal matrix sign
        draw.shading = 0.2f;
        draw.rimStrength = 0.42f;
        draw.additive = false;

        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(GpuMeshCache.MESH_PARAMS_UBO_SIZE)
                .order(java.nio.ByteOrder.nativeOrder());
        GpuMeshCache.packMeshParamsForTest(draw, buf);
        // Offset 0..63: WorldMat (col3 = relPos at offsets 48,52,56)
        assertEquals(1.5f, buf.getFloat(48), 1e-5f);
        assertEquals(-0.5f, buf.getFloat(52), 1e-5f);
        assertEquals(4.0f, buf.getFloat(56), 1e-5f);
        // Offset 64..127: NormalMat (flip / scale -> (-1/-2 = +0.5, -1/4 = -0.25, -1/2 = -0.5))
        assertEquals(0.5f, buf.getFloat(64), 1e-5f);
        assertEquals(-0.25f, buf.getFloat(84), 1e-5f);
        assertEquals(-0.5f, buf.getFloat(104), 1e-5f);
        // Offset 128..143: ShadingParams vec4 (shading, rimStrength, additive, 0)
        assertEquals(0.2f, buf.getFloat(128), 1e-5f);
        assertEquals(0.42f, buf.getFloat(132), 1e-5f);
        assertEquals(0.0f, buf.getFloat(136), 1e-5f);

        draw.shading = 0.9f;
        draw.rimStrength = 1.6f;
        draw.additive = true;
        buf.clear();
        GpuMeshCache.packMeshParamsForTest(draw, buf);
        assertEquals(0.9f, buf.getFloat(128), 1e-5f);
        assertEquals(1.6f, buf.getFloat(132), 1e-5f);
        assertEquals(1.0f, buf.getFloat(136), 1e-5f);
    }

    @Test
    void debrisChunksAndUvScrollingWindExtractWithoutExternalAsset() {
        String rockObj = buildCylinderGridObj(4, 5, false);
        String rockMtl = """
                newmtl rock_mat
                Kd 0.55 0.50 0.45
                """;
        String windObj = buildCylinderGridObj(6, 12, false);

        ObjMesh rockMesh = ObjMesh.parse(rockObj, rockMtl, false);
        ObjMesh windMesh = ObjMesh.parse(windObj, null, false);
        assertEquals(20, rockMesh.quadCount());
        assertEquals(72, windMesh.quadCount());
        ObjMeshCache.putForTest(Identifier.parse("test:debris_rock.obj"), false, rockMesh);
        ObjMeshCache.putForTest(Identifier.parse("test:wind_shell.obj"), false, windMesh);

        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:debris_and_wind",
                  "phases": {
                    "burst": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "wind_shell",
                          "material": { "color": [0.8, 0.95, 1.0, 0.8], "texture": "runrender:textures/vfx/wind_streak.png", "blend": "ADDITIVE" },
                          "mesh": { "resource": "test:wind_shell.obj", "uvScroll": [2.5, 0.0] }
                        },
                        {
                          "id": "debris",
                          "material": { "texture": "runrender:textures/vfx/tiles_2x2.png" },
                          "emit": {
                            "burst": 12,
                            "motion": { "shape": "RING", "spread": [0.5, 0.1, 0.5], "vel": [0, 3, 0], "radialSpeed": 2.5, "accel": [0, -14, 0], "spinSpeed": 6.0, "turbulence": 1.2, "seed": 91, "bounce": { "groundY": 0.0 } },
                            "particle": {
                              "capacity": 16, "lifetime": 1.5, "tiles": 2,
                              "sizeOverLife": [[0, 0.3], [1, 0.3]], "alphaOverLife": [[0, 1], [1, 1]],
                              "mesh": { "resource": "test:debris_rock.obj" }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """);
        var playback = new VfxPlayback(11L, Identifier.parse("test:debris_and_wind"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 6; i++) {
            assertTrue(playback.tick(null));
        }

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 1.5, -4.0)), 1.0F);
        assertEquals(12 * 20 + 72, extracted.meshQuads);
        assertEquals(12, extracted.particles);
        assertEquals(12 * 20 + 72, extracted.texturedQuads());

        var gpu = playback.extract(cameraAt(new Vec3(0, 1.5, -4.0)), 1.0F, true);
        assertEquals(13, gpu.gpuMeshDrawCount());
        assertEquals(0.75f, gpu.gpuMeshDraw(0).uvOffsetU, 1e-5f);
        assertEquals(1.0f, gpu.gpuMeshDraw(0).uvScaleU);
        var atlas = Identifier.parse("runrender:textures/vfx/tiles_2x2.png");
        boolean hasFlippedTile = false;
        for (int i = 1; i < gpu.gpuMeshDrawCount(); i++) {
            var draw = gpu.gpuMeshDraw(i);
            assertSame(rockMesh, draw.mesh);
            assertEquals(atlas, draw.texture);
            assertEquals(0.3, draw.sx, 1e-6);
            assertEquals(0.5f, Math.abs(draw.uvScaleU));
            assertEquals(0.5f, Math.abs(draw.uvScaleV));
            float minU = Math.min(draw.uvOffsetU, draw.uvOffsetU + draw.uvScaleU);
            float minV = Math.min(draw.uvOffsetV, draw.uvOffsetV + draw.uvScaleV);
            assertTrue(minU == 0.0f || minU == 0.5f);
            assertTrue(minV == 0.0f || minV == 0.5f);
            hasFlippedTile |= draw.uvScaleU < 0.0f || draw.uvScaleV < 0.0f;
        }
        assertTrue(hasFlippedTile);
    }

    @Test
    void velocityConeUsesFullBasisForCpuAndGpuWithUniformScale() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:velocity_cone",
                  "phases": {"cast": {"duration": 1.0, "elements": [{
                    "id": "shard",
                    "material": {"color": [1, 1, 1, 1], "blend": "ALPHA"},
                    "emit": {
                      "burst": 1,
                      "motion": {"vel": [0.6, 0.6, 0.0], "seed": 7},
                      "particle": {
                        "capacity": 2, "lifetime": 0.9,
                        "sizeOverLife": [[0, 0.6], [1, 0.6]],
                        "alphaOverLife": [[0, 1], [1, 1]],
                        "mesh": {"shape": "CONE", "facets": 8, "orientation": "VELOCITY"}
                      }
                    }
                  }]}}
                }
                """);
        var playback = new VfxPlayback(31L, Identifier.parse("test:velocity_cone"), def, null,
                false, -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(playback.tick(null));
        CameraRenderState camera = cameraAt(Vec3.ZERO);

        VfxGeometry cpu = playback.extract(camera, 1.0f, false);
        assertEquals(1, cpu.particles);
        assertTrue(cpu.meshQuads > 0);
        List<double[]> vertices = captureVertexPositions(cpu.meshBatch(null, false));
        assertFalse(vertices.isEmpty());

        VfxGeometry gpu = playback.extract(camera, 1.0f, true);
        assertEquals(1, gpu.gpuMeshDrawCount());
        VfxGeometry.GpuMeshDraw draw = gpu.gpuMeshDraw(0);
        assertEquals(draw.sx, draw.sy, 1e-12);
        assertEquals(draw.sy, draw.sz, 1e-12);
        assertEquals(Math.sqrt(0.5), draw.basis[3], 2e-4);
        assertEquals(Math.sqrt(0.5), draw.basis[4], 2e-4);
        assertEquals(0.0, draw.basis[5], 2e-4);
        assertEquals(1.0, determinant(draw.basis), 2e-4);

        double maxAxial = Double.NEGATIVE_INFINITY;
        double minAxial = Double.POSITIVE_INFINITY;
        double maxRadial = 0.0;
        for (double[] vertex : vertices) {
            double dx = vertex[0] - draw.relX, dy = vertex[1] - draw.relY, dz = vertex[2] - draw.relZ;
            double axial = (dx + dy) / Math.sqrt(2.0);
            double radial = Math.sqrt(Math.max(0.0, dx * dx + dy * dy + dz * dz - axial * axial));
            maxAxial = Math.max(maxAxial, axial);
            minAxial = Math.min(minAxial, axial);
            maxRadial = Math.max(maxRadial, radial);
        }
        assertEquals(draw.sy * 0.5, maxAxial, 0.02, "CPU cone apex uses the forward scale");
        assertEquals(-draw.sy * 0.5, minAxial, 0.02, "CPU cone base uses the same forward scale");
        assertEquals(draw.sx * 0.5, maxRadial, 0.02, "CPU cone radius uses the same transverse scale");
    }

    @Test
    void allProceduralShapesResolveAndGenerateNonEmptyOutwardGeometry() {
        String[] names = {"cube", "pyramid", "sphere", "cone", "cylinder", "torus", "arc_blade", "ring_shell"};
        for (String name : names) {
            Identifier id = Identifier.parse("runrender:procedural/" + name);
            assertTrue(ProceduralMesh3D.isProcedural(id), "Expected procedural id: " + id);
            ObjMesh mesh = ObjMeshCache.resolve(null, id, false);
            assertTrue(mesh.quadCount() >= 4, "Expected quads >= 4 for " + name + ", got " + mesh.quadCount());
            assertTrue(mesh.triangleCount() >= 4, "Expected tris >= 4 for " + name + ", got " + mesh.triangleCount());

            float[] normals = mesh.normals();
            int nVerts = normals.length / 3;
            assertTrue(nVerts > 0, "Expected normals for " + name);
            for (int v = 0; v < nVerts; v++) {
                float nx = normals[v * 3];
                float ny = normals[v * 3 + 1];
                float nz = normals[v * 3 + 2];
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                assertEquals(1.0f, len, 1e-3f, "Normal must be unit length for " + name);
            }
        }
    }

    @Test
    void tubeRibbonEmits3DTubularQuadsDirectlyAndThroughPlayback() {
        VfxGeometry geom = new VfxGeometry(1L);
        geom.begin(cameraAt(Vec3.ZERO));
        var batch = geom.batch(null, false);
        geom.beginStrip(1.0f);
        for (int i = 0; i < 6; i++) {
            double t = i / 5.0 * Math.PI;
            geom.stripPoint(Math.sin(t) * 2.0, t * 0.4, Math.cos(t) * 2.0, 0.5, 0xFF40D0FF, 0, 1, 0, i * 0.6);
        }
        int emittedQuads = geom.finishTubeStrip(batch, 8);
        assertEquals(5 * 8, emittedQuads);

        List<Integer> directColors = captureVertexColors(batch);
        assertEquals(40 * 4, directColors.size());
        long distinctShades = directColors.stream().map(c -> c & 0xFFFFFF).distinct().count();
        assertTrue(distinctShades >= 4, "Tube circumference should have 3D shading variation, got " + distinctShades);

        String tubeVdf = """
                {
                  "vdf_version": 2,
                  "id": "test:tube_ribbon",
                  "phases": {
                    "cast": {
                      "duration": 1.6,
                      "elements": [{
                        "id": "helix_tube",
                        "duration": 1.6,
                        "path": { "kind": "HELIX", "space": "LOCAL", "center": [0, 0, 0], "axis": "Y", "startRadius": 1.0, "endRadius": 0.4, "height": 2.0, "turns": 2.0 },
                        "material": { "color": [0.4, 0.9, 1.0, 1.0], "blend": "ADDITIVE" },
                        "ribbon": { "facing": "TUBE", "tubeSides": 6, "maxPoints": 48, "spacing": 0.04, "lifetime": 0.8 }
                      }]
                    }
                  }
                }
                """;
        var def = VdfJsonReader.load(tubeVdf);
        var playback = new VfxPlayback(9L, Identifier.parse("test:tube_ribbon"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 10; i++) {
            assertTrue(playback.tick(null));
        }
        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 1.5, -4.0)), 1.0F);
        assertTrue(extracted.ribbonQuads >= 6, "Expected extruded 3D tube quads from playback, got " + extracted.ribbonQuads);
        assertEquals(0, extracted.ribbonQuads % 6, "6-sided tube ribbon quads must be multiple of 6");
    }

    private static String buildCylinderGridObj(int rings, int sides, boolean triangulate) {
        StringBuilder sb = new StringBuilder();
        sb.append("usemtl ").append(triangulate ? "sword_tex" : "blade_mat").append('\n');
        int rows = rings + 1;
        for (int r = 0; r < rows; r++) {
            double t = (double) r / rings;
            double rad = 0.25 + 0.55 * Math.sin(t * Math.PI);
            double y = (t - 0.5) * 2.5;
            for (int s = 0; s < sides; s++) {
                double a = (s * Math.TAU) / sides;
                double cx = Math.cos(a), cz = Math.sin(a);
                sb.append("v ").append(rad * cx).append(' ').append(y).append(' ').append(rad * cz).append('\n');
                sb.append("vt ").append((double) s / sides).append(' ').append(t).append('\n');
                sb.append("vn ").append(cx).append(" 0 ").append(cz).append('\n');
            }
        }
        for (int r = 0; r < rings; r++) {
            for (int s = 0; s < sides; s++) {
                int ns = (s + 1) % sides;
                int v00 = r * sides + s + 1;
                int v01 = r * sides + ns + 1;
                int v10 = (r + 1) * sides + s + 1;
                int v11 = (r + 1) * sides + ns + 1;
                if (triangulate) {
                    sb.append("f ").append(v00).append('/').append(v00).append('/').append(v00).append(' ')
                      .append(v01).append('/').append(v01).append('/').append(v01).append(' ')
                      .append(v11).append('/').append(v11).append('/').append(v11).append('\n');
                    sb.append("f ").append(v00).append('/').append(v00).append('/').append(v00).append(' ')
                      .append(v11).append('/').append(v11).append('/').append(v11).append(' ')
                      .append(v10).append('/').append(v10).append('/').append(v10).append('\n');
                } else {
                    sb.append("f ").append(v00).append('/').append(v00).append('/').append(v00).append(' ')
                      .append(v01).append('/').append(v01).append('/').append(v01).append(' ')
                      .append(v11).append('/').append(v11).append('/').append(v11).append(' ')
                      .append(v10).append('/').append(v10).append('/').append(v10).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static CameraRenderState cameraAt(Vec3 pos) {
        var state = new CameraRenderState();
        state.pos = pos;
        state.orientation = new Quaternionf();
        return state;
    }

    private static List<Integer> captureVertexColors(VfxGeometry.QuadBatch batch) {
        List<Integer> colors = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) {
                colors.add(ARGB.color(a, r, g, b));
                return this;
            }
            @Override public VertexConsumer setColor(int color) { colors.add(color); return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        return colors;
    }

    private static List<double[]> captureVertexPositions(VfxGeometry.QuadBatch batch) {
        List<double[]> positions = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) {
                positions.add(new double[] {x, y, z});
                return this;
            }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setColor(int color) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        return positions;
    }

    private static double determinant(float[] basis) {
        double cx = basis[4] * basis[8] - basis[5] * basis[7];
        double cy = basis[5] * basis[6] - basis[3] * basis[8];
        double cz = basis[3] * basis[7] - basis[4] * basis[6];
        return basis[0] * cx + basis[1] * cy + basis[2] * cz;
    }
}
