package dev.runrender.runtime.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.runrender.definition.VdfJsonReader;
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

final class ArcGeometryTest {
    @Test
    void untexturedArcEmitsFourFeatheredBandsPerSegmentWithZeroAlphaEdges() {
        var geometry = new VfxGeometry(1L);
        geometry.begin(cameraAt(new Vec3(0, 0, -5)));

        var additiveBatch = geometry.batch(null, true);
        int baseColor = 0xE640B0FF;
        geometry.beginStrip();
        geometry.stripPoint(-1.0, 0.0, 0.0, 0.12, baseColor);
        geometry.stripPoint(-0.2, 0.3, 0.0, 0.12, baseColor);
        geometry.stripPoint(0.5, -0.2, 0.0, 0.12, baseColor);
        geometry.stripPoint(1.2, 0.1, 0.0, 0.12, baseColor);

        int emitted = geometry.finishGlowStrip(additiveBatch, 0.38);
        assertEquals(18, emitted);
        assertEquals(0, geometry.texturedQuads());

        List<VertexSample> samples = captureVertices(additiveBatch);
        assertEquals(18 * 4, samples.size());
        assertTrue(samples.stream().anyMatch(v -> ARGB.alpha(v.color) == 0));
        assertTrue(samples.stream().anyMatch(v -> ARGB.alpha(v.color) >= 225 && ARGB.red(v.color) > 200));
        assertTrue(captureVertices(geometry.batch(null, false)).isEmpty());
    }

    @Test
    void glowStripMatchesIsolatedSegmentsAcrossTransparentGapAndBudgetCut() {
        // Same straight tangent for single segments and the whole strip. The two
        // transparent rows have different RGB, so reusing a stale palette is visible.
        int[] colors = {0xEA135579, 0x9B524622, 0x00FF0000, 0x0000FF00, 0x650C152B, 0xFFF6D372};
        var camera = cameraAt(new Vec3(0, 0, -5));
        var geometry = new VfxGeometry(1);
        var batch = geometry.batch(null, true);
        for (boolean surface : new boolean[]{false, true}) {
            geometry.begin(camera);
            for (int row : new int[]{0, 1, 3, 4}) {
                geometry.beginStrip();
                geometry.stripPoint(row, 0, 0, 0.25, colors[row]);
                geometry.stripPoint(row + 1, 0, 0, 0.25, colors[row + 1]);
                assertEquals(6, surface ? geometry.finishSurfaceGlowStrip(batch, 0.34)
                        : geometry.finishGlowStrip(batch, 0.34));
            }
            var expected = captureVertices(batch);
            assertEquals(4 * 24, expected.size());

            for (int segments : new int[]{4, 3}) {
                var budget = new VfxFrameBudget();
                assertTrue(budget.tryVertices(VfxFrameBudget.MAX_VERTICES - segments * 24 - 4));
                geometry.begin(camera, budget);
                geometry.beginStrip();
                for (int i = 0; i < colors.length; i++) geometry.stripPoint(i, 0, 0, 0.25, colors[i]);
                assertEquals(segments * 6, surface ? geometry.finishSurfaceGlowStrip(batch, 0.34)
                        : geometry.finishGlowStrip(batch, 0.34));
                assertEquals(expected.subList(0, segments * 24), captureVertices(batch));
                assertEquals(VfxFrameBudget.MAX_VERTICES - 4, budget.usedVertices());
                assertEquals(segments == 3 ? 6 : 0, geometry.droppedQuads());
            }
        }
    }

    @Test
    void glowPaletteMatchesMinecraftLerpAcrossAllChannelValues() {
        var geometry = new VfxGeometry(1L);
        geometry.begin(cameraAt(new Vec3(0, 0, -5)));
        var batch = geometry.batch(null, true);
        var expected = new ArrayList<Integer>();
        for (int channel = 0; channel < 256; channel++) {
            int c0 = ARGB.color(channel, channel, 255 - channel, (channel + 113) & 255);
            int c1 = ARGB.color(255 - channel, (channel + 37) & 255, channel, 255 - channel);
            geometry.beginStrip();
            geometry.stripPoint(0, 0, 0, 0.25, c0);
            geometry.stripPoint(1, 0, 0, 0.25, c1);
            assertEquals(6, geometry.finishGlowStrip(batch, 0.34));
            int[] left = referenceGlowPalette(c0);
            int[] right = referenceGlowPalette(c1);
            for (int band = 0; band < 6; band++) {
                expected.add(left[band]);
                expected.add(left[band + 1]);
                expected.add(right[band + 1]);
                expected.add(right[band]);
            }
        }
        assertEquals(expected, captureVertices(batch).stream().map(VertexSample::color).toList());
    }

    private static int[] referenceGlowPalette(int argb) {
        int white = (argb & 0xFF000000) | 0xFFFFFF;
        int alpha = ARGB.alpha(argb);
        int halo = (Math.round(alpha * 0.34F) << 24) | (ARGB.srgbLerp(0.06F, argb, white) & 0xFFFFFF);
        int shoulder = (Math.round(alpha * 0.84F) << 24) | (ARGB.srgbLerp(0.46F, argb, white) & 0xFFFFFF);
        int spine = ARGB.srgbLerp(0.92F, argb, white);
        int corona = argb & 0xFFFFFF;
        return new int[]{corona, halo, shoulder, spine, shoulder, halo, corona};
    }

    @Test
    void arcRendersUntexturedIntoAdditiveColorBatch() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:arc",
                  "phases": {
                    "zap": {
                      "duration": 1.5,
                      "elements": [{
                        "id": "bolts",
                        "duration": 1.5,
                        "material": { "color": [0.4, 0.85, 1.0, 0.95], "blend": "ADDITIVE" },
                        "arc": { "arcCount": 6, "segments": 6, "minRadius": 0.2, "maxRadius": 1.1, "pulseFrequency": 12.0, "forkChance": 0.35 }
                      }]
                    }
                  }
                }
                """;

        var def = VdfJsonReader.load(json);
        var playback = new VfxPlayback(1L, Identifier.parse("test:arc"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 8; i++) {
            assertTrue(playback.tick(null));
        }

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 0, -5)), 1.0F);
        assertTrue(extracted.arcQuads >= 40, "Expected feathered arc quads, got " + extracted.arcQuads);
        assertEquals(0, extracted.texturedQuads());
        assertFalse(captureVertices(extracted.batch(null, true)).isEmpty());
    }

    @Test
    void arcWithExplicitTextureRoutesToTexturedBatch() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:textured_arc",
                  "phases": {
                    "zap": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "bolt",
                        "material": { "color": [0.4, 0.9, 1.0, 1.0], "texture": "runrender:textures/vfx/beam.png", "blend": "ADDITIVE" },
                        "arc": { "arcCount": 4, "segments": 5, "pulseFrequency": 0.0, "forkChance": 0.0 }
                      }]
                    }
                  }
                }
                """);
        var playback = new VfxPlayback(2L, Identifier.parse("test:textured_arc"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        assertTrue(playback.tick(null));

        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 0, -5)), 1.0F);
        assertEquals(20, extracted.arcQuads);
        assertEquals(20, extracted.texturedQuads());
        assertTrue(captureVertices(extracted.batch(null, true)).isEmpty());
    }

    @Test
    void multiPhaseOrbRunsChargeConvergingMotesStraightFlightAndImpact() throws ReflectiveOperationException {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:charged_orb",
                  "initial_phase": "charge",
                  "phases": {
                    "charge": {
                      "duration": 1.6,
                      "elements": [
                        {
                          "id": "core",
                          "duration": 1.6,
                          "material": { "color": [0.4, 0.9, 1.0, 0.9], "blend": "ADDITIVE" },
                          "radial": { "diameter": 0.8, "innerDiameter": 0.0, "facing": "CAMERA" }
                        },
                        {
                          "id": "outer_ring",
                          "duration": 1.6,
                          "material": { "color": [0.3, 0.7, 1.0, 0.6], "blend": "ADDITIVE" },
                          "radial": { "diameter": 1.5, "innerDiameter": 0.6, "facing": "CAMERA" }
                        },
                        {
                          "id": "motes",
                          "duration": 1.6,
                          "material": { "color": [0.8, 0.95, 1.0, 1.0], "blend": "ADDITIVE" },
                          "emit": {
                            "burst": 6,
                            "rate": 16,
                            "motion": { "shape": "SPHERE", "spread": [1.5, 1.5, 1.5], "radialSpeed": -1.2, "seed": 17 },
                            "particle": { "capacity": 16, "lifetime": 0.8, "space": "LOCAL", "sizeOverLife": [[0, 0.14], [1, 0.04]] }
                          }
                        }
                      ],
                      "next": { "on": "COMPLETE", "to": "flight" }
                    },
                    "flight": {
                      "duration": 1.1,
                      "elements": [
                        {
                          "id": "orb_wake",
                          "duration": 1.1,
                          "path": { "kind": "LINEAR", "space": "LOCAL", "from": [0, 0, 0], "to": [0, 0, 12] },
                          "material": { "color": [0.35, 0.9, 1.0, 0.9], "blend": "ADDITIVE" },
                          "arc": { "distribution": "CONE", "arcCount": 6, "segments": 8, "minRadius": 0.4, "maxRadius": 1.1, "seed": 21 }
                        },
                        {
                          "id": "shockwave",
                          "duration": 0.7,
                          "material": { "color": [0.7, 0.92, 1.0, 0.9], "blend": "ALPHA" },
                          "distortion": { "minRadius": 0.3, "maxRadius": 2.8, "strength": 0.75, "facets": 36, "facing": "ELEMENT" }
                        }
                      ],
                      "next": { "on": "COMPLETE", "to": "impact", "anchor": "orb_wake" }
                    },
                    "impact": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "impact_wave",
                          "duration": 0.6,
                          "material": { "color": [0.7, 0.92, 1.0, 0.9], "blend": "ALPHA" },
                          "distortion": { "minRadius": 0.3, "maxRadius": 4.2, "strength": 0.8, "facets": 42, "facing": "ELEMENT" }
                        },
                        {
                          "id": "afterglow_smoke",
                          "duration": 1.0,
                          "material": { "color": [0.4, 0.8, 1.0, 0.7], "blend": "ALPHA" },
                          "volume": { "shape": "SPHERE", "radius": 1.5, "density": 0.9, "slices": 8, "grid": 6 }
                        },
                        {
                          "id": "impact_sparks",
                          "duration": 0.8,
                          "material": { "color": [0.9, 0.95, 1.0, 1.0], "blend": "ADDITIVE" },
                          "emit": {
                            "burst": 12,
                            "motion": { "shape": "SPHERE", "spread": [0.2, 0.2, 0.2], "radialSpeed": 6.0, "seed": 23 },
                            "particle": {
                              "capacity": 24,
                              "lifetime": 0.6,
                              "trail": { "lifetime": 0.2, "spacing": 0.04, "maxPoints": 8, "widthOverLife": [[0, 0.08], [1, 0]] }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """;

        var def = VdfJsonReader.load(json);
        assertEquals("charge", def.initialPhase());
        var playback = new VfxPlayback(3L, Identifier.parse("test:charged_orb"), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());

        for (int i = 0; i < 14; i++) {
            assertTrue(playback.tick(null));
        }
        assertEquals("charge", playback.currentPhase());
        VfxGeometry chargeGeom = playback.extract(cameraAt(new Vec3(-4.0, 0.8, 5.0)), 1.0F);
        assertTrue(chargeGeom.radialQuads >= 64 * 2,
                "Expected charge radials, got radial=" + chargeGeom.radialQuads);
        assertEquals(0, chargeGeom.arcQuads);
        var smokeBuffer = VfxPlayback.class.getDeclaredField("volumeQuads");
        smokeBuffer.setAccessible(true);
        assertNull(smokeBuffer.get(playback), "No smoke buffer before the first visible volume");

        for (int i = 0; i < 31; i++) {
            assertTrue(playback.tick(null));
        }
        assertEquals("flight", playback.currentPhase());
        VfxGeometry flightGeom = playback.extract(cameraAt(new Vec3(-4.0, 0.8, 5.0)), 1.0F, false, null, () -> true);
        assertTrue(flightGeom.arcQuads > 0, "Expected wake arcs, got " + flightGeom.arcQuads);
        assertTrue(flightGeom.distortionQuads >= 72 && flightGeom.distortionDrawCount() == 1,
                "Expected perpendicular element-facing distortion shockwave, got quads=" + flightGeom.distortionQuads);
        assertFalse(flightGeom.distortionDraw(0).cameraFacing, "Shockwave must stay aligned perpendicular to flight axis");
        assertEquals(0, flightGeom.ribbonQuads, "Orb center ribbon trail must be disabled");
        assertEquals(0, flightGeom.texturedQuads());

        for (int i = 0; i < 12; i++) {
            assertTrue(playback.tick(null));
        }
        assertEquals("impact", playback.currentPhase());
        VfxGeometry impactGeom = playback.extract(cameraAt(new Vec3(-4.0, 0.8, 5.0)), 1.0F, false, null, () -> true);
        assertTrue(impactGeom.distortionQuads >= 80, "Expected horizontal impact distortion shockwave");
        assertTrue(impactGeom.volumeQuads > 0, "Expected impact afterglow volume");
        assertTrue(impactGeom.particleTrailQuads > 0, "Expected impact spark trails");
        Object firstSmokeBuffer = smokeBuffer.get(playback);
        assertNotNull(firstSmokeBuffer);
        playback.extract(cameraAt(new Vec3(-4.0, 0.8, 5.0)), 1.0F);
        assertSame(firstSmokeBuffer, smokeBuffer.get(playback), "Reuse the same buffer across volume extracts");
    }

    @Test
    void distortionAttenuatesSmoothlyNearCameraAndRecoversWithDistance() {
        assertEquals(0.0, DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 0.0), 1e-9);
        assertEquals(0.0, DistortionPipeline.cameraProximityAttenuation(0.3, 0.2, 0.0), 1e-9);
        assertEquals(0.5, DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 1.6), 1e-6);
        assertEquals(1.0, DistortionPipeline.cameraProximityAttenuation(0.0, 0.0, 2.75), 1e-9);
        assertEquals(1.0, DistortionPipeline.cameraProximityAttenuation(3.0, 4.0, 0.0), 1e-9);
    }

    @Test
    void finishArcStripHandlesSharpElbowHeatCoolingAndInlinePlaybackSkipsVolumeBuffers() {
        var geometry = new VfxGeometry(77L);
        geometry.begin(cameraAt(new Vec3(0, 0, -6)));

        int boltBlue = 0xFF2080FF;
        geometry.beginStrip();
        // Sharp 90-degree elbow that previously caused bow-tie miter flips
        geometry.stripPoint(-1.0, 0.0, 0.0, 0.10, boltBlue, 1.0f);
        geometry.stripPoint(0.0, 0.0, 0.0, 0.10, boltBlue, 1.0f);
        geometry.stripPoint(0.0, 1.2, 0.0, 0.10, boltBlue, 0.0f);

        int emitted = geometry.finishArcStrip(true, 0.40, 4.0, 0);
        assertTrue(emitted >= 8, "Expected per-segment 3D arc quads, got " + emitted);
        List<VertexSample> verts = captureVertices(geometry.batch(null, true));
        assertFalse(verts.isEmpty());
        // Hot node (heat=1.0) produces near-white incandescent spine; cooled node (heat=0.0) stays deep blue
        assertTrue(verts.stream().anyMatch(v -> ARGB.red(v.color) > 220 && ARGB.blue(v.color) > 240),
                "Expected white-hot core vertices at heat=1.0");
        assertTrue(verts.stream().anyMatch(v -> ARGB.alpha(v.color) > 100 && ARGB.red(v.color) < 60 && ARGB.blue(v.color) > 200),
                "Expected cooled electric blue vertices at heat=0.0");

        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:inline_arc_strike",
                  "phases": {
                    "strike": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "bolt",
                        "duration": 1.0,
                        "arc": {
                          "distribution": "AXIAL",
                          "arcCount": 3,
                          "segments": 8,
                          "maxRadius": 6.0,
                          "width": 0.12,
                          "forkChance": 0.25,
                          "pulseFrequency": 8.0
                        }
                      }]
                    }
                  }
                }
                """);
        var playback = new VfxPlayback(10L, Identifier.parse("test:inline_arc_strike"), def,
                null, false, -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int t = 0; t < 5; t++) {
            assertTrue(playback.tick(null));
        }
        VfxGeometry extracted = playback.extract(cameraAt(new Vec3(0, 5, -10)), 0.5F);
        assertTrue(extracted.arcQuads > 20, "Expected arc quads for inline arc strike, got " + extracted.arcQuads);
        assertFalse(extracted.hasDynamicLight(), "Pure arc must not leave a static origin light pool on the floor");
        assertFalse(playback.hasCpuVolumeBuffersAllocated(),
                "Pure-arc VFX must not eagerly allocate 224 KiB CPU VolumeSlicer buffers");
        boolean alive = true;
        for (int t = 0; t < 20 && alive; t++) {
            alive = playback.tick(null);
        }
        assertFalse(alive, "inline_arc_strike should finish cleanly at 1.0s");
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
