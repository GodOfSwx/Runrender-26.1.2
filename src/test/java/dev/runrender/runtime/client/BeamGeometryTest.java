package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class BeamGeometryTest {
    @Test
    void untexturedBeamEmitsOutwardCulled3dFresnelCapsule() {
        var geometry = new VfxGeometry(1L);
        geometry.begin(cameraAt(new Vec3(0, 0, -5)));

        var capsuleBatch = geometry.capsuleBatch(true);
        int baseColor = 0xCC9933FF;
        geometry.beam(capsuleBatch, 0, 0, 0, 0, 0, 1, 0.8, 2.0, baseColor);

        assertEquals(208, geometry.beamQuads);
        assertEquals(0, geometry.texturedQuads());

        List<VertexSample> samples = captureVertices(capsuleBatch);
        assertEquals(208 * 4, samples.size());
        assertTrue(samples.stream().anyMatch(v -> ARGB.alpha(v.color) == 0));
        assertTrue(samples.stream().anyMatch(v -> ARGB.alpha(v.color) > 200 && ARGB.green(v.color) > ARGB.green(baseColor)));
        assertTrue(captureVertices(geometry.capsuleBatch(false)).isEmpty());
        assertTrue(captureVertices(geometry.batch(null, true)).isEmpty());

        // End-on check: all radial offsets stay within radius 0.40 and quads wind counter-clockwise outward.
        for (int q = 0; q < samples.size(); q += 4) {
            var v0 = samples.get(q);
            var v1 = samples.get(q + 1);
            var v2 = samples.get(q + 2);
            var v3 = samples.get(q + 3);
            for (var v : List.of(v0, v1, v2, v3)) {
                assertTrue(Math.hypot(v.x, v.y) <= 0.40001);
                assertTrue(v.z >= 4.9999 && v.z <= 7.0001);
            }
            var e1 = new Vector3d(v1.x - v0.x, v1.y - v0.y, v1.z - v0.z);
            var e2 = new Vector3d(v3.x - v0.x, v3.y - v0.y, v3.z - v0.z);
            var normal = e1.cross(e2, new Vector3d());
            if (normal.lengthSquared() < 1e-9) {
                e1.set(v2.x - v0.x, v2.y - v0.y, v2.z - v0.z);
                e1.cross(e2, normal);
            }
            if (normal.lengthSquared() > 1e-9) {
                double midX = (v0.x + v1.x + v2.x + v3.x) * 0.25;
                double midY = (v0.y + v1.y + v2.y + v3.y) * 0.25;
                double midZ = (v0.z + v1.z + v2.z + v3.z) * 0.25;
                if (Math.hypot(midX, midY) > 0.05) {
                    assertTrue(normal.x * midX + normal.y * midY >= -1e-6, "Radial quad winding must point outward");
                }
                if (midZ < 5.39) {
                    assertTrue(normal.z < 0, "Start cap must face -Z");
                } else if (midZ > 6.61) {
                    assertTrue(normal.z > 0, "End cap must face +Z");
                }
            }
        }
    }

    @Test
    void multiLayerBeamExtractsIntoAdditiveCapsuleBatchWithoutRingsOrFlares() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:beam",
                  "materials": {
                    "glow": { "color": [0.54, 0.18, 1.0, 0.85], "blend": "ADDITIVE" }
                  },
                  "phases": {
                    "beam": {
                      "duration": 2.75,
                      "elements": [
                        { "id": "outer", "duration": 2.75, "material": "glow", "beam": { "width": 0.96, "length": 2.35 } },
                        { "id": "mid", "duration": 2.75, "material": "glow", "beam": { "width": 0.44, "length": 2.35 } },
                        { "id": "core", "duration": 2.75, "material": "glow", "beam": { "width": 0.18, "length": 2.35 } }
                      ]
                    }
                  }
                }
                """;

        var def = VdfJsonReader.load(json);
        var playback = new VfxPlayback(1L, Identifier.parse("test:beam"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 24; i++) {
            assertTrue(playback.tick(null));
        }

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 0, -5)), 1.0F);
        assertEquals(624, extracted.beamQuads);
        assertEquals(0, extracted.radialQuads);
        assertEquals(0, extracted.texturedQuads());
        assertTrue(captureVertices(extracted.capsuleBatch(false)).isEmpty());
        assertFalse(captureVertices(extracted.capsuleBatch(true)).isEmpty());
    }

    private static CameraRenderState cameraAt(Vec3 pos) {
        var state = new CameraRenderState();
        state.pos = pos;
        state.orientation = new Quaternionf();
        return state;
    }

    private record VertexSample(float x, float y, float z, int color) {}

    private static List<VertexSample> captureVertices(VfxGeometry.QuadBatch batch) {
        List<VertexSample> out = new ArrayList<>();
        batch.render(new PoseStack().last(), new VertexConsumer() {
            private float px, py, pz;

            @Override public VertexConsumer addVertex(float x, float y, float z) {
                px = x;
                py = y;
                pz = z;
                return this;
            }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) {
                out.add(new VertexSample(px, py, pz, ARGB.color(a, r, g, b)));
                return this;
            }
            @Override public VertexConsumer setColor(int color) {
                out.add(new VertexSample(px, py, pz, color));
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
}
