package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameBuffer;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import dev.runrender.simulation.SpaceTransform;
import dev.runrender.simulation.TerrainSample;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class TerrainFollowTest {
    @Test
    void blockFaceParticlesReflectAtTheContactAndContinueTheSubstep() {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:wall","phases":{"run":{"duration":1,"elements":[{
                  "id":"spark","duration":1,"path":{"kind":"POINT","at":[0,1,0]},
                  "emit":{"burst":1,"motion":{"vel":[10,0,4],
                    "bounce":{"blockFaces":true,"restitution":0.5,"friction":0.75}},
                    "particle":{"capacity":8,"lifetime":1,"space":"WORLD"}}
                }]}}}
                """);
        var space = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] v, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] v, int o) {}
            @Override public boolean sweepBlocks(double x, double y, double z, double endX, double endY, double endZ,
                                                 dev.runrender.simulation.SurfaceContact out) {
                if (endX <= x || x > 0.25 || endX < 0.25) return false;
                out.fraction = (0.25 - x) / (endX - x);
                out.nx = -1;
                return true;
            }
        };
        SkillSession session = SkillSession.create(def, space);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        session.tick(0.05);
        session.sample(1, snap);
        assertEquals(1, snap.particles().count());
        assertEquals(0.125, snap.particles().x(0), 1e-6);
        assertEquals(0.175, snap.particles().z(0), 1e-6);
    }

    @Test
    void parsesGroundFollowSpecSurfaceRibbonAndTerrainBounce() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:terrain_parse",
                  "phases": {
                    "run": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "scorch",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "from": [0, 1, 0], "to": [0, 1, 8] },
                          "ground": {
                            "enabled": true,
                            "offsetY": 0.04,
                            "stepUp": 3.5,
                            "maxDrop": 10.0,
                            "alignNormal": true,
                            "tintFromBlock": 0.6,
                            "whenMissing": "HIDE"
                          },
                          "ribbon": {
                            "facing": "SURFACE",
                            "maxPoints": 48,
                            "spacing": 0.1,
                            "lifetime": 1.0
                          },
                          "emit": {
                            "burst": 2,
                            "motion": {
                              "terrainTint": 0.8,
                              "bounce": {
                                "enabled": true,
                                "followTerrain": true,
                                "groundY": 0.05,
                                "stepUp": 2.5,
                                "maxDrop": 14.0,
                                "restitution": 0.5,
                                "friction": 0.8
                              }
                            },
                            "particle": { "capacity": 16, "lifetime": 1.0 }
                          }
                        },
                        {
                          "id": "shorthand",
                          "duration": 1.0,
                          "ground": true,
                          "plane": { "width": 1.0, "height": 1.0 }
                        }
                      ]
                    }
                  }
                }
                """;

        SkillDefinition def = VdfJsonReader.load(json);
        SkillDefinition.ElementSpec scorch = def.phase("run").elements().get(0);
        assertTrue(scorch.ground().enabled());
        assertEquals(0.04, scorch.ground().offsetY(), 1e-6);
        assertEquals(3.5, scorch.ground().stepUp(), 1e-6);
        assertEquals(10.0, scorch.ground().maxDrop(), 1e-6);
        assertTrue(scorch.ground().alignNormal());
        assertEquals(0.6, scorch.ground().tintFromBlock(), 1e-6);
        assertEquals(GroundFollowSpec.MissingBehavior.HIDE, scorch.ground().whenMissing());

        VisualSpec.Ribbon ribbon = assertInstanceOf(VisualSpec.Ribbon.class, scorch.visual());
        assertEquals(VisualSpec.Ribbon.Facing.SURFACE, ribbon.facing());

        assertNotNull(scorch.emitter());
        assertEquals(0.8, scorch.emitter().terrainTint(), 1e-6);
        assertTrue(scorch.emitter().bounce().followTerrain());
        assertEquals(2.5, scorch.emitter().bounce().stepUp(), 1e-6);
        assertEquals(14.0, scorch.emitter().bounce().maxDrop(), 1e-6);

        SkillDefinition.ElementSpec shorthand = def.phase("run").elements().get(1);
        assertTrue(shorthand.ground().enabled());
        assertTrue(shorthand.ground().alignNormal());
        assertEquals(GroundFollowSpec.MissingBehavior.ORIGINAL, shorthand.ground().whenMissing());

        assertThrows(VdfException.class, () -> VdfJsonReader.load(json.replace("\"HIDE\"", "\"WARP\"")));
        assertThrows(VdfException.class, () -> VdfJsonReader.load(json.replace("\"SURFACE\"", "\"SCREEN\"")));
        assertThrows(VdfException.class, () -> VdfJsonReader.load(json.replace("\"maxDrop\": 10.0", "\"maxDrop\": 0.0")));
        assertThrows(VdfException.class, () -> VdfJsonReader.load(json.replace("\"tintFromBlock\": 0.6", "\"tintFromBlock\": 1.5")));
    }

    @Test
    void elementGroundSnapsHeightSlopeAndBlockTintDeterministically() {
        // Element moves along +Z from z=0 to z=6 over a 45-degree uphill ramp y = z with block tint [0.2, 0.8, 0.4]
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:ramp_snap",
                  "phases": {
                    "slide": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "decal",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "space": "WORLD", "from": [0, 3, 0], "to": [0, 3, 6] },
                          "baseRotation": [1.5707963267948966, 0, 0],
                          "material": { "color": [1.0, 1.0, 1.0, 1.0] },
                          "ground": { "offsetY": 0.05, "stepUp": 6.0, "maxDrop": 6.0, "alignNormal": true, "tintFromBlock": 0.5 },
                          "plane": { "width": 1.0, "height": 1.0 }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        double invSqrt2 = 1.0 / Math.sqrt(2.0);
        SpaceTransform rampSpace = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = wz;
                out.normalX = 0.0;
                out.normalY = invSqrt2;
                out.normalZ = -invSqrt2;
                out.r = 0.2f;
                out.g = 0.8f;
                out.b = 0.4f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, rampSpace);
        session.start();
        for (int i = 0; i < 10; i++) {
            session.tick(0.05); // t = 0.50 -> wz = 3.0 -> surfaceY = 3.0
        }
        RenderSnapshot snap = RenderSnapshot.createDefault();
        session.sample(1.0, snap);
        FrameBuffer fb = snap.elements();
        assertTrue(fb.active(0));
        assertEquals(3.0, fb.z(0), 1e-4);
        assertEquals(3.05, fb.y(0), 1e-4);
        // White [1,1,1] tinted 50% toward [0.2, 0.8, 0.4] -> [0.6, 0.9, 0.7]
        assertEquals(0.6f, fb.r(0), 1e-3f);
        assertEquals(0.9f, fb.g(0), 1e-3f);
        assertEquals(0.7f, fb.b(0), 1e-3f);

        // Plane after baseRotation(pi/2 around X) lies in (right, up); its face normal is basis[6..8] aligned to slope normal (0, invSqrt2, -invSqrt2)
        double[] raw = fb.rawBasis();
        assertEquals(0.0, raw[6], 1e-4);
        assertEquals(invSqrt2, raw[7], 1e-4);
        assertEquals(-invSqrt2, raw[8], 1e-4);
    }

    @Test
    void groundHideBehaviorSplitsSurfaceRibbonAcrossCanyonWithoutBridging() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:canyon_ribbon",
                  "phases": {
                    "dash": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "trail",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "space": "WORLD", "from": [0, 2, 0], "to": [12, 2, 0] },
                          "ground": { "offsetY": 0.03, "stepUp": 2.0, "maxDrop": 4.0, "alignNormal": true, "whenMissing": "HIDE" },
                          "ribbon": {
                            "facing": "SURFACE",
                            "maxPoints": 128,
                            "spacing": 0.1,
                            "lifetime": 2.0,
                            "widthOverLife": [[0, 0.8], [1, 0.8]]
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform canyonSpace = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                if (wx >= 4.0 && wx <= 7.5) {
                    out.reset();
                    return false;
                }
                out.found = true;
                out.surfaceY = 1.0;
                out.normalX = 0.0;
                out.normalY = 1.0;
                out.normalZ = 0.0;
                out.r = 1f; out.g = 1f; out.b = 1f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, canyonSpace);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        boolean sawHiddenMidCanyon = false;
        for (int i = 0; i < 20; i++) {
            session.tick(0.05);
            session.sample(1.0, snap);
            double tickX = (i + 1) * 0.6;
            if (tickX >= 4.0 && tickX <= 7.5) {
                assertFalse(snap.elements().active(0), "Element should hide inside canyon at x=" + tickX);
                sawHiddenMidCanyon = true;
            }
        }
        assertTrue(sawHiddenMidCanyon);

        RibbonBuffer rb = snap.ribbons();
        assertEquals(2, rb.stripCount(), "Ribbon must split into two separate strips across the canyon gap");
        for (int s = 0; s < rb.stripCount(); s++) {
            assertTrue(rb.surfaceAligned(s));
            int start = rb.stripStart(s);
            int len = rb.stripLength(s);
            assertTrue(len >= 2);
            for (int k = 0; k < len; k++) {
                double px = rb.x(start + k);
                assertFalse(px >= 4.0 && px <= 7.5, "No ribbon vertex may fall inside the canyon: x=" + px);
                assertEquals(1.03, rb.y(start + k), 1e-4);
                assertEquals(1.0f, rb.ny(start + k), 1e-4f);
            }
        }
    }

    @Test
    void ribbonTerrainProbesIgnorePositiveAndNegativeRenderOffsets() {
        var space = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double x, double y, double z, double stepUp, double maxDrop, TerrainSample out) {
                out.reset();
                boolean found = x < 2.0 || x > 3.0;
                out.found = found && y <= maxDrop && y >= -stepUp;
                return out.found;
            }
        };
        for (String sampling : new String[] { "THRESHOLD", "DISTANCE" }) {
            for (double offsetY : new double[] { 0.5, -0.5 }) {
                var def = VdfJsonReader.load("""
                        {"vdf_version":2,"id":"test:offset","phases":{"p":{"duration":0.5,"elements":[{
                          "id":"r","duration":0.5,"path":{"kind":"LINEAR","space":"WORLD","from":[0,0,0],"to":[6,0,0]},
                          "ground":{"whenMissing":"HIDE","offsetY":%s,"maxDrop":0.25,"stepUp":0.25},
                          "ribbon":{"sampling":"%s","facing":"SURFACE","lifetime":1,"spacing":0.04,"maxPoints":128}}]}}}
                        """.formatted(offsetY, sampling));
                var session = SkillSession.create(def, space);
                session.start();
                for (int i = 0; i < 38; i++) session.tick(1.0 / 120.0);
                var ribbons = session.currentSnapshot().ribbons();
                String context = sampling + " offsetY=" + offsetY;
                assertTrue(session.currentSnapshot().elements().active(0), context);
                assertEquals(offsetY, session.currentSnapshot().elements().y(0), 0, context);
                assertEquals(2, ribbons.stripCount(), context);
                assertTrue(ribbons.stripLength(0) >= 10 && ribbons.stripLength(1) >= 10, context);
                for (int i = 0; i < ribbons.pointCount(); i++) {
                    assertTrue(ribbons.x(i) < 2.0 || ribbons.x(i) > 3.0, context);
                    assertEquals(offsetY, ribbons.y(i), 1e-12, context);
                }
            }
        }
    }

    @Test
    void particlesBounceOnStepDownTerrainAndReceiveBlockTint() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:terrain_particles",
                  "phases": {
                    "burst": {
                      "duration": 1.2,
                      "elements": [
                        {
                          "id": "debris",
                          "duration": 0.2,
                          "path": { "kind": "POINT", "space": "WORLD", "at": [0, 5.2, 0] },
                          "material": { "color": [1.0, 1.0, 1.0, 1.0] },
                          "emit": {
                            "burst": 1,
                            "motion": {
                              "vel": [2.0, 0.0, 0.0],
                              "accel": [0, -18.0, 0],
                              "terrainTint": 1.0,
                              "bounce": {
                                "enabled": true,
                                "followTerrain": true,
                                "groundY": 0.05,
                                "stepUp": 2.0,
                                "maxDrop": 10.0,
                                "restitution": 0.5,
                                "friction": 0.9
                              }
                            },
                            "particle": { "capacity": 8, "lifetime": 1.5, "space": "WORLD" }
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        // Step down from y=5 for x < 0.5 to y=2 for x >= 0.5, tinted amber [0.9, 0.5, 0.2]
        SpaceTransform stepDownSpace = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = wx < 0.5 ? 5.0 : 2.0;
                out.normalX = 0.0;
                out.normalY = 1.0;
                out.normalZ = 0.0;
                out.r = 0.9f; out.g = 0.5f; out.b = 0.2f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, stepDownSpace);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        double minY = Double.MAX_VALUE;
        boolean droppedBelowOriginFloor = false;
        for (int i = 0; i < 20; i++) {
            session.tick(0.05);
            session.sample(1.0, snap);
            if (snap.particles().count() > 0) {
                double py = snap.particles().y(0);
                minY = Math.min(minY, py);
                if (py < 3.5) droppedBelowOriginFloor = true;
                assertTrue(py >= 2.0499, "Particle must bounce at stepped terrain y=2.05, got y=" + py);
                assertEquals(0.9f, snap.particles().r(0), 1e-3f);
                assertEquals(0.5f, snap.particles().g(0), 1e-3f);
                assertEquals(0.2f, snap.particles().b(0), 1e-3f);
            }
        }
        assertTrue(droppedBelowOriginFloor, "Expected particle to fall below spawn floor onto y=2.0 ledge");
        assertTrue(minY >= 2.0499 && minY < 2.6, "Expected bounce contact near y=2.05, minY=" + minY);
    }

    @Test
    void ribbonTileLengthAccumulatesDistanceAndResetsAcrossHideGaps() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:ribbon_tile",
                  "phases": {
                    "dash": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "trail",
                          "duration": 1.0,
                          "path": { "kind": "LINEAR", "space": "WORLD", "from": [0, 2, 0], "to": [12, 2, 0] },
                          "ground": { "offsetY": 0.03, "stepUp": 2.0, "maxDrop": 4.0, "alignNormal": true, "whenMissing": "HIDE" },
                          "ribbon": {
                            "facing": "SURFACE",
                            "maxPoints": 128,
                            "spacing": 0.1,
                            "tileLength": 1.6,
                            "lifetime": 2.0,
                            "widthOverLife": [[0, 0.8], [1, 0.8]]
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform canyonSpace = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                if (wx >= 4.0 && wx <= 7.5) {
                    out.reset();
                    return false;
                }
                out.found = true;
                out.surfaceY = 1.0;
                out.normalX = 0.0;
                out.normalY = 1.0;
                out.normalZ = 0.0;
                out.r = 1f; out.g = 1f; out.b = 1f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, canyonSpace);
        session.start();
        RenderSnapshot snap = RenderSnapshot.createDefault();
        for (int i = 0; i < 20; i++) {
            session.tick(0.05);
        }
        session.sample(1.0, snap);

        RibbonBuffer rb = snap.ribbons();
        assertEquals(2, rb.stripCount());
        for (int s = 0; s < rb.stripCount(); s++) {
            assertEquals(1.6f, rb.tileLength(s), 1e-4f);
            int start = rb.stripStart(s);
            int len = rb.stripLength(s);
            assertEquals(0.0f, rb.dist(start), 1e-4f, "Each continuous run must restart arc distance at 0");
            double expectedEndDist = rb.x(start + len - 1) - rb.x(start);
            assertEquals(expectedEndDist, rb.dist(start + len - 1), 1e-2, "Arc distance must match path length");
            for (int k = 1; k < len; k++) {
                assertTrue(rb.dist(start + k) > rb.dist(start + k - 1));
            }
        }
    }

    @Test
    void particlesSupportTilesSizeJitterAndTerrainTextureSubUvs() {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:tiles_and_chunks",
                  "phases": {
                    "burst": {
                      "duration": 0.5,
                      "elements": [
                        {
                          "id": "dust",
                          "duration": 0.2,
                          "path": { "kind": "POINT", "space": "WORLD", "at": [0, 1, 0] },
                          "material": { "texture": "runrender:textures/vfx/dust_wisps.png", "color": [1, 1, 1, 1] },
                          "emit": {
                            "burst": 24,
                            "motion": { "sizeJitter": 0.6, "seed": 42 },
                            "particle": {
                              "capacity": 32,
                              "lifetime": 1.0,
                              "tiles": 2,
                              "sizeOverLife": [[0, 1.0], [1, 1.0]]
                            }
                          }
                        },
                        {
                          "id": "chunk",
                          "duration": 0.2,
                          "path": { "kind": "POINT", "space": "WORLD", "at": [2, 1, 0] },
                          "material": { "color": [1.0, 1.0, 1.0, 1.0] },
                          "emit": {
                            "burst": 8,
                            "motion": { "sizeJitter": 0.5, "seed": 99 },
                            "particle": {
                              "capacity": 16,
                              "lifetime": 1.0,
                              "sizeOverLife": [[0, 0.2], [1, 0.2]],
                              "mesh": { "resource": "runrender:models/vfx/debris_chunk.obj", "terrainTexture": true }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """;
        SkillDefinition def = VdfJsonReader.load(json);
        SpaceTransform spriteSpace = new SpaceTransform() {
            @Override public void resolvePoint(CoordSpace s, double[] p, int o) {}
            @Override public void resolveVector(CoordSpace s, double[] v, int o) {}
            @Override public void resolveBasis(CoordSpace s, double[] b, int o) {}

            @Override
            public boolean sampleTerrain(double wx, double refY, double wz, double stepUp, double maxDrop, TerrainSample out) {
                out.found = true;
                out.surfaceY = 0.0;
                out.normalX = 0.0;
                out.normalY = 1.0;
                out.normalZ = 0.0;
                out.r = 1f; out.g = 1f; out.b = 1f;
                out.blockTexture = "minecraft:textures/atlas/blocks.png";
                out.spriteU0 = 0.25f;
                out.spriteV0 = 0.50f;
                out.spriteU1 = 0.3125f;
                out.spriteV1 = 0.5625f;
                out.chunkR = 0.6f;
                out.chunkG = 0.8f;
                out.chunkB = 0.5f;
                return true;
            }
        };

        SkillSession session = SkillSession.create(def, spriteSpace);
        session.start();
        session.tick(0.05);
        RenderSnapshot snap = RenderSnapshot.createDefault();
        session.sample(1.0, snap);

        ParticleBuffer pb = snap.particles();
        assertEquals(32, pb.count());
        Set<String> dustUvRects = new HashSet<>();
        Set<Float> dustSizes = new HashSet<>();
        int chunkCount = 0;
        for (int i = 0; i < pb.count(); i++) {
            if (pb.meshResource(i) == null) {
                float minU = Math.min(pb.u0(i), pb.u1(i));
                float maxU = Math.max(pb.u0(i), pb.u1(i));
                float minV = Math.min(pb.v0(i), pb.v1(i));
                float maxV = Math.max(pb.v0(i), pb.v1(i));
                assertEquals(0.5f, maxU - minU, 1e-4f);
                assertEquals(0.5f, maxV - minV, 1e-4f);
                dustUvRects.add(minU + "," + minV + "," + (pb.u0(i) > pb.u1(i)));
                dustSizes.add(pb.size(i));
            } else {
                chunkCount++;
                assertEquals("minecraft:textures/atlas/blocks.png", pb.texture(i));
                assertTrue(pb.u0(i) >= 0.25f - 1e-5f && pb.u1(i) <= 0.3125f + 1e-5f);
                assertTrue(pb.v0(i) >= 0.50f - 1e-5f && pb.v1(i) <= 0.5625f + 1e-5f);
                assertTrue(pb.u1(i) > pb.u0(i) + 1e-4f);
                assertTrue(pb.v1(i) > pb.v0(i) + 1e-4f);
                assertEquals(0.6f, pb.r(i), 1e-3f);
                assertEquals(0.8f, pb.g(i), 1e-3f);
                assertEquals(0.5f, pb.b(i), 1e-3f);
            }
        }
        assertEquals(8, chunkCount);
        assertTrue(dustUvRects.size() >= 3, "Expected varied 2x2 tile UVs, got " + dustUvRects.size());
        assertTrue(dustSizes.size() >= 4, "Expected sizeJitter variation across dust puffs");
    }
}
