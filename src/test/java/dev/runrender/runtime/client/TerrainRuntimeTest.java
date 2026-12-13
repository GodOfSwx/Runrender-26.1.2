package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.EmitterSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.simulation.TerrainSample;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class TerrainRuntimeTest {
    // Constructor-free level/cache tokens exercise the actual Minecraft probe without a client renderer.
    private static final class ProbeLevel extends ClientLevel {
        ProbeChunks chunks;
        private ProbeLevel() { super(null, null, null, null, 0, 0, null, false, 0, 0); }
        @Override public ClientChunkCache getChunkSource() { return chunks; }
    }

    private static final class ProbeChunks extends ClientChunkCache {
        boolean fail;
        private ProbeChunks() { super(null, 0); }
        @Override public boolean hasChunk(int x, int z) {
            if (fail) throw new IllegalStateException("probe interrupted");
            return false;
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void minecraftProbeDoesNotRetainTheLastLevelBetweenCalls(boolean interrupted) throws Exception {
        var level = UnsafeAllocator.INSTANCE.newInstance(ProbeLevel.class);
        level.chunks = UnsafeAllocator.INSTANCE.newInstance(ProbeChunks.class);
        level.chunks.fail = interrupted;
        var sampler = new LevelTerrainSampler();
        var output = new TerrainSample();
        if (interrupted) {
            assertThrows(IllegalStateException.class, () -> sampler.sampleMinecraft(level, 1, 64, 2, 1, 2, output));
        } else {
            assertFalse(sampler.sampleMinecraft(level, 1, 64, 2, 1, 2, output));
        }
        var probeField = LevelTerrainSampler.class.getDeclaredField("minecraftProbe");
        probeField.setAccessible(true);
        var probe = probeField.get(sampler);
        var levelField = probe.getClass().getDeclaredField("level");
        levelField.setAccessible(true);
        assertNull(levelField.get(probe), "Static terrain samplers must not pin an unloaded world");
    }

    @Test
    void probeSelectsCaveFloorInsteadOfRoofAndRecognizesSlabsAndSlopeNormals() {
        // Cave floor at y=9 (top 10.0) and half-slab step at x>=2 y=10 (top 10.5),
        // with thick stone roof from y=14..18 (should NEVER snap to roof from refY=10.5..12.5).
        LevelTerrainSampler.ColumnProbe probe = new LevelTerrainSampler.ColumnProbe() {
            @Override public int minY() { return 0; }
            @Override public int maxY() { return 32; }
            @Override public boolean isLoaded(int bx, int bz) { return bx >= -8 && bx <= 8; }

            @Override
            public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
                if (by >= 14 && by <= 18) return 1.0; // cave ceiling
                if (by <= 9) return 1.0;               // solid bedrock/floor up to y=10.0
                if (by == 10 && bx >= 2) return 0.5;   // half-slab step from 10.0 to 10.5 at x>=2
                return Double.NaN;
            }

            @Override
            public void sampleColor(int bx, int by, int bz, float[] outRgb) {
                if (bx >= 2 && by == 10) {
                    outRgb[0] = 0.8f; outRgb[1] = 0.6f; outRgb[2] = 0.3f;
                } else {
                    outRgb[0] = 0.3f; outRgb[1] = 0.7f; outRgb[2] = 0.2f;
                }
            }
        };

        TerrainSample sample = new TerrainSample();
        assertTrue(LevelTerrainSampler.sample(probe, 0.5, 11.8, 0.5, 3.0, 12.0, sample));
        assertEquals(10.0, sample.surfaceY, 1e-6);
        assertEquals(0.3f, sample.r, 1e-4f);
        assertEquals(0.7f, sample.g, 1e-4f);
        assertEquals(0.2f, sample.b, 1e-4f);
        assertEquals(0.0, sample.normalX, 1e-4);
        assertEquals(1.0, sample.normalY, 1e-4);
        assertEquals(0.0, sample.normalZ, 1e-4);

        // Slab step & smooth slope near boundary x=2.0
        assertTrue(LevelTerrainSampler.sample(probe, 2.5, 10.1, 0.5, 2.0, 8.0, sample));
        assertEquals(10.5, sample.surfaceY, 1e-6);
        assertEquals(0.8f, sample.r, 1e-4f);

        // Continuous ramp y = 10 + 0.5 * x should yield tilted normal (-dh/dx, 1, 0) normalized
        LevelTerrainSampler.ColumnProbe ramp = new LevelTerrainSampler.ColumnProbe() {
            @Override public int minY() { return 0; }
            @Override public int maxY() { return 32; }
            @Override public boolean isLoaded(int bx, int bz) { return true; }
            @Override public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
                double h = 10.0 + 0.5 * (bx + fx);
                int topCell = (int) Math.floor(h - 1e-6);
                if (by < topCell) return 1.0;
                if (by == topCell) return Math.clamp(h - topCell, 0.01, 1.0);
                return Double.NaN;
            }
            @Override public void sampleColor(int bx, int by, int bz, float[] outRgb) {
                outRgb[0] = outRgb[1] = outRgb[2] = 1.0f;
            }
        };
        assertTrue(LevelTerrainSampler.sample(ramp, 2.5, 11.25, 0.5, 3.0, 6.0, sample));
        double expectedLen = Math.hypot(0.5, 1.0);
        assertEquals(-0.5 / expectedLen, sample.normalX, 1e-2);
        assertEquals(1.0 / expectedLen, sample.normalY, 1e-2);
        assertEquals(0.0, sample.normalZ, 1e-4);

        // Unloaded chunk returns false
        assertFalse(LevelTerrainSampler.sample(probe, 20.0, 10.0, 0.5, 3.0, 12.0, sample));
    }

    @Test
    void surfaceRibbonLiesOrthogonalToTerrainNormalRegardlessOfCameraPosition() {
        double invSqrt2 = 1.0 / Math.sqrt(2.0);
        float nx = 0.0f, ny = (float) invSqrt2, nz = (float) -invSqrt2;

        // Camera off to the side at x=8, y=12, z=3; camera-facing ribbon would twist vertically,
        // while SURFACE ribbon must lie strictly flat along the 45-degree sloped tangent plane.
        VfxGeometry geom = new VfxGeometry(7L);
        geom.begin(cameraAt(new Vec3(8, 12, 3)));
        var batch = geom.batch(null, false);
        geom.beginStrip();
        geom.stripPoint(0, 0.0, 0.0, 2.0, 0xFFFFFFFF, nx, ny, nz);
        geom.stripPoint(0, 1.0, 1.0, 2.0, 0xFFFFFFFF, nx, ny, nz);
        geom.stripPoint(0, 2.0, 2.0, 2.0, 0xFFFFFFFF, nx, ny, nz);
        int quads = geom.finishSurfaceStrip(batch);
        assertEquals(2, quads);

        List<double[]> verts = captureVertices(batch);
        assertEquals(8, verts.size());
        // Cross-section edges v1 - v0 must align along +/-X with zero dot product against slope normal and zero Y tilt!
        for (int q = 0; q < verts.size(); q += 4) {
            double[] v0 = verts.get(q);
            double[] v1 = verts.get(q + 1);
            double ex = v1[0] - v0[0];
            double ey = v1[1] - v0[1];
            double ez = v1[2] - v0[2];
            assertEquals(2.0, Math.hypot(Math.hypot(ex, ey), ez), 1e-4);
            assertEquals(0.0, ey, 1e-4, "Surface strip width on XZ slope must remain horizontal along X");
            assertEquals(0.0, ex * nx + ey * ny + ez * nz, 1e-4, "Width edge must stay orthogonal to surface normal");
        }
    }

    private static CameraRenderState cameraAt(Vec3 pos) {
        var state = new CameraRenderState();
        state.pos = pos;
        state.orientation = new Quaternionf();
        return state;
    }

    private static List<double[]> captureVertices(VfxGeometry.QuadBatch batch) {
        List<double[]> out = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            private float px, py, pz;

            @Override public VertexConsumer addVertex(float x, float y, float z) {
                px = x; py = y; pz = z;
                return this;
            }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) {
                out.add(new double[]{px, py, pz, ARGB.color(a, r, g, b)});
                return this;
            }
            @Override public VertexConsumer setColor(int color) {
                out.add(new double[]{px, py, pz, color});
                return this;
            }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        return out;
    }

    @Test
    void levelSamplerPreservesVisualInfoAndMapsTiledStripAndAssetsCleanly() throws Exception {
        LevelTerrainSampler.ColumnProbe visualProbe = new LevelTerrainSampler.ColumnProbe() {
            @Override public int minY() { return 0; }
            @Override public int maxY() { return 16; }
            @Override public boolean isLoaded(int bx, int bz) { return true; }
            @Override public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) { return by <= 4 ? 1.0 : Double.NaN; }
            @Override public void sampleColor(int bx, int by, int bz, float[] outRgb) {
                outRgb[0] = 0.45f; outRgb[1] = 0.72f; outRgb[2] = 0.30f;
            }
            @Override public void sampleVisual(int bx, int by, int bz, TerrainSample out) {
                out.blockTexture = "minecraft:textures/atlas/blocks.png";
                out.spriteU0 = 0.125f; out.spriteV0 = 0.25f;
                out.spriteU1 = 0.1875f; out.spriteV1 = 0.3125f;
                out.chunkR = 0.9f; out.chunkG = 0.85f; out.chunkB = 0.8f;
            }
        };

        TerrainSample sample = new TerrainSample();
        assertTrue(LevelTerrainSampler.sample(visualProbe, 0.5, 6.0, 0.5, 2.0, 8.0, sample));
        assertEquals("minecraft:textures/atlas/blocks.png", sample.blockTexture);
        assertEquals(0.125f, sample.spriteU0, 1e-5f);
        assertEquals(0.3125f, sample.spriteV1, 1e-5f);
        assertEquals(0.9f, sample.chunkR, 1e-5f);

        // Verify VfxGeometry tiled strip UV mapping V = arcDist / tileLength
        VfxGeometry geom = new VfxGeometry(11L);
        geom.begin(cameraAt(new Vec3(0, 5, -5)));
        var batch = geom.batch(null, false);
        geom.beginStrip(2.0f);
        geom.stripPoint(0, 0, 0, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 0.0);
        geom.stripPoint(0, 0, 2, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 2.0);
        geom.stripPoint(0, 0, 5, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 5.0);
        assertEquals(2, geom.finishSurfaceStrip(batch));

        List<Float> vs = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setColor(int color) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { vs.add(v); return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        // Quad 0 uses rows (0 -> V=0, 1 -> V=1); Quad 1 uses rows (1 -> V=1, 2 -> V=2.5)
        assertEquals(0, vs.size()); // untextured batch omits setUv; verified via textured batch below

        var texBatch = geom.batch(net.minecraft.resources.Identifier.withDefaultNamespace("textures/atlas/blocks.png"), false);
        geom.beginStrip(2.0f);
        geom.stripPoint(0, 0, 0, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 0.0);
        geom.stripPoint(0, 0, 2, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 2.0);
        geom.stripPoint(0, 0, 5, 1.0, 0xFFFFFFFF, 0f, 1f, 0f, 5.0);
        geom.finishSurfaceStrip(texBatch);
        texBatch.render(new PoseStack().last(), new VertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setColor(int color) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { vs.add(v); return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
            @Override public VertexConsumer setLineWidth(float width) { return this; }
        });
        assertEquals(8, vs.size());
        assertEquals(0.0f, vs.get(0), 1e-4f);
        assertEquals(1.0f, vs.get(2), 1e-4f);
        assertEquals(1.0f, vs.get(4), 1e-4f);
        assertEquals(2.5f, vs.get(6), 1e-4f);

        // Verify synthetic box debris OBJ and terrain-following ground trail VDF parse cleanly
        String boxObj = """
                v -0.5 -0.5 -0.5
                v 0.5 -0.5 -0.5
                v 0.5 0.5 -0.5
                v -0.5 0.5 -0.5
                v -0.5 -0.5 0.5
                v 0.5 -0.5 0.5
                v 0.5 0.5 0.5
                v -0.5 0.5 0.5
                vt 0 0
                vt 1 0
                vt 1 1
                vt 0 1
                f 1/1 2/2 3/3
                f 1/1 3/3 4/4
                f 5/1 8/4 7/3
                f 5/1 7/3 6/2
                f 1/1 5/2 6/3
                f 1/1 6/3 2/4
                f 2/1 6/2 7/3
                f 2/1 7/3 3/4
                f 3/1 7/2 8/3
                f 3/1 8/3 4/4
                f 4/1 8/2 5/3
                f 4/1 5/3 1/4
                """;
        ObjMesh mesh = ObjMesh.parse(boxObj, null, true);
        assertTrue(mesh.quadCount() >= 12);
        for (float uv : mesh.uvs()) {
            assertTrue(uv >= 0.0f && uv <= 1.0f, "debris UV out of [0..1]: " + uv);
        }

        String groundTrailVdf = """
                {
                  "vdf_version": 2,
                  "id": "test:ground_trail",
                  "phases": {
                    "slash": {
                      "duration": 1.6,
                      "elements": [
                        {
                          "id": "scorch",
                          "duration": 1.6,
                          "path": { "kind": "LINEAR", "space": "LOCAL", "from": [0, 0.5, 0], "to": [0, 0.5, 6] },
                          "ground": { "offsetY": 0.03, "stepUp": 3.0, "maxDrop": 10.0 },
                          "ribbon": { "facing": "SURFACE", "tileLength": 1.5, "maxPoints": 48, "spacing": 0.05, "lifetime": 1.0 }
                        },
                        {
                          "id": "dust",
                          "duration": 1.6,
                          "material": { "color": [1, 1, 1, 1] },
                          "emit": { "burst": 8, "particle": { "capacity": 16, "lifetime": 1.0, "tiles": 2 } }
                        },
                        {
                          "id": "debris",
                          "duration": 1.6,
                          "emit": {
                            "burst": 6,
                            "particle": { "capacity": 16, "lifetime": 1.0, "mesh": { "resource": "test:chunk.obj", "terrainTexture": true } }
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(groundTrailVdf);
        assertEquals("test:ground_trail", def.id());
        var elements = def.phases().get("slash").elements();
        assertEquals(3, elements.size());
        assertTrue(((dev.runrender.model.VisualSpec.Ribbon) elements.get(0).visual()).tileLength() > 0.5);
        assertEquals(2, ((EmitterSpec.Spec) elements.get(1).emitter()).tiles());
        assertTrue(((EmitterSpec.Spec) elements.get(2).emitter()).mesh().terrainTexture());
    }
}
