package dev.runrender;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.*;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameBuffer;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.presentation.RibbonBuffer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class VdfJsonReaderTest {
    private static String loadResource(String path) throws IOException {
        try (InputStream in = VdfJsonReaderTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void readsArcSeedsAsExactSigned64BitIntegers() {
        String json = """
                {"vdf_version":2,"id":"test:arc_seed","phases":{"a":{"duration":1,"elements":[
                  {"id":"a","duration":1,"arc":{"seed":%s}}]}}}
                """;
        for (long seed : new long[] { Long.MIN_VALUE, 9007199254740993L, Long.MAX_VALUE }) {
            var def = VdfJsonReader.load(json.formatted(seed));
            assertEquals(seed, ((VisualSpec.Arc) def.phase("a").elements().getFirst().visual()).seed());
        }
        assertEquals(123, ((VisualSpec.Arc) VdfJsonReader.load(json.formatted("1.23e2"))
                .phase("a").elements().getFirst().visual()).seed());
        assertEquals(1, ((VisualSpec.Arc) VdfJsonReader.load(json.replace("\"seed\":%s", ""))
                .phase("a").elements().getFirst().visual()).seed());
        for (String invalid : new String[] { "9223372036854775808", "-9223372036854775809", "1.00000000000000001" }) {
            VdfException error = assertThrows(VdfException.class, () -> VdfJsonReader.load(json.formatted(invalid)));
            assertEquals("DEF_ARC", error.code());
            assertTrue(error.path().endsWith(".arc.seed"));
        }
    }

    @Test
    void loadsMultiPhaseSkillDefinitionWithParamsAndSharedRefs() throws IOException {
        String raw = loadResource("/vdf/multi_phase_skill.vdf.json");
        SkillDefinition def = VdfJsonReader.load(raw, Map.of("power", 2.5, "arcHeight", 2.0));

        assertEquals("corenext:multi_phase_skill", def.id());
        assertEquals("charge", def.initialPhase());
        assertEquals(3, def.phases().size());
        assertEquals(2.5, def.boundParams().get("power"), 1e-6);
        assertEquals(2.0, def.boundParams().get("arcHeight"), 1e-6);

        assertThrows(VdfException.class, () -> VdfJsonReader.load(raw, Map.of("unknownParam", 99.0)));

        SkillDefinition withClamped = def.withBoundParameters(Map.of("power", 99.0));
        assertEquals(3.0, withClamped.boundParams().get("power"), 1e-6);

        SkillDefinition.PhaseSpec impact = def.phase("impact");
        assertInstanceOf(VisualSpec.VolumeSmoke.class, impact.elements().get(0).visual());
    }

    @Test
    void loadsVolumeSmokeAndRibbonTrailDefinitions() throws IOException {
        SkillDefinition smoke = VdfJsonReader.load(loadResource("/vdf/smoke_plume.vdf.json"));
        VisualSpec.VolumeSmoke vs = assertInstanceOf(
                VisualSpec.VolumeSmoke.class,
                smoke.phase("cloud").elements().get(0).visual());
        assertEquals(VisualSpec.VolumeSmoke.Shape.PLUME, vs.shape());
        assertEquals(10, vs.slices());
        assertEquals(7, vs.gridResolution());

        SkillDefinition ribbon = VdfJsonReader.load(loadResource("/vdf/ribbon_trail.vdf.json"));
        SkillDefinition.ElementSpec el = ribbon.phase("spiral").elements().get(0);
        assertInstanceOf(PathSpec.Helix.class, el.path());
        assertInstanceOf(VisualSpec.Ribbon.class, el.visual());
        assertNotNull(el.emitter());
        assertNotNull(el.emitter().trail());
    }

    @Test
    void keepsWorldOrientedPlaneDimensionsAndBasisInRenderSnapshot() {
        var definition = VdfJsonReader.load("""
                {"vdf_version": 2, "id": "test:plane", "phases": {"impact": {"elements": [{
                    "id": "wave", "plane": {"width": 2, "height": 3},
                    "path": {"kind": "POINT", "space": "WORLD"}, "orientationSpace": "WORLD",
                    "baseRotation": [1.5707963267948966, 0, 0],
                    "scale": [{"curve": [[0, 1], [1, 4]]}, 2, 1]
                }]}}}
                """);
        var session = SkillSession.create(definition);
        session.start();
        session.tick(0.5);
        var snapshot = RenderSnapshot.createDefault();
        session.sample(0.5, snapshot);

        var frame = snapshot.elements();
        assertEquals(FrameBuffer.KIND_PLANE, frame.visualKind(0));
        assertEquals(2.0, frame.geomWidth(0));
        assertEquals(3.0, frame.geomHeight(0));
        assertTrue(frame.scaleX(0) > 1.0);
        assertEquals(1.0, frame.basisAt(0, 0), 1e-9);
        assertEquals(0.0, frame.basisAt(0, 4), 1e-9);
        assertEquals(-1.0, frame.basisAt(0, 5), 1e-9);
    }

    @Test
    void publishesTexturelessDiscAndOrientedRingInRenderSnapshot() {
        var definition = VdfJsonReader.load("""
                {"vdf_version": 2, "id": "test:radial", "phases": {"impact": {"elements": [
                    {"id": "core", "radial": {}},
                    {"id": "wave", "radial": {"diameter": 4, "innerDiameter": 3, "facing": "ELEMENT"},
                     "baseRotation": [1.5707963267948966, 0, 0], "scale": [2, 2, 1]}
                ]}}}
                """);
        var session = SkillSession.create(definition);
        session.start();
        var frame = session.currentSnapshot().elements();

        assertEquals(FrameBuffer.KIND_RADIAL_CAMERA, frame.visualKind(0));
        assertEquals(1.0, frame.geomWidth(0));
        assertEquals(0.0, frame.geomHeight(0));
        assertNull(frame.texture(0));
        assertEquals(FrameBuffer.KIND_RADIAL_ELEMENT, frame.visualKind(1));
        assertEquals(4.0, frame.geomWidth(1));
        assertEquals(3.0, frame.geomHeight(1));
        assertEquals(2.0, frame.scaleX(1));
        assertEquals(0.0, frame.basisAt(1, 4), 1e-9);
        assertEquals(-1.0, frame.basisAt(1, 5), 1e-9);
        assertNull(frame.texture(1));
    }

    @Test
    void loadsArcDistributionsDeterministicallyAndInterpolatesMatchingStrips() {
        var definition = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:arc_fields",
                  "phases": {
                    "surge": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "sphere_surface",
                          "arc": {
                            "distribution": "SPHERE",
                            "surfaceFollow": true,
                            "surfaceSpan": 1.4,
                            "arcCount": 6,
                            "segments": 6,
                            "minRadius": 0.4,
                            "maxRadius": 0.7,
                            "width": 0.03,
                            "glowWidth": 3.0,
                            "coreRatio": 0.35,
                            "jitter": 0.2,
                            "forkChance": 0.5,
                            "pulseFrequency": 10.0,
                            "seed": 42
                          }
                        },
                        {
                          "id": "cylinder_cage",
                          "arc": { "distribution": "CYLINDER", "arcCount": 4, "segments": 5, "pulseFrequency": 0.0, "forkChance": 0.0, "seed": 7 }
                        },
                        {
                          "id": "cone_blast",
                          "arc": { "distribution": "CONE", "arcCount": 4, "segments": 5, "pulseFrequency": 0.0, "forkChance": 1.0, "seed": 9 }
                        },
                        {
                          "id": "axial_bolt",
                          "scale": [1.0, 1.0, 3.0],
                          "arc": { "distribution": "AXIAL", "arcCount": 2, "segments": 6, "minRadius": 0.0, "maxRadius": 0.4, "pulseFrequency": 0.0, "forkChance": 0.5, "seed": 13 }
                        }
                      ]
                    }
                  }
                }
                """);

        var s1 = SkillSession.create(definition);
        var s2 = SkillSession.create(definition);
        s1.start();
        s2.start();
        s1.tick(0.05);
        s2.tick(0.05);

        var snap1 = RenderSnapshot.createDefault();
        var snap2 = RenderSnapshot.createDefault();
        s1.sample(0.5, snap1);
        s2.sample(0.5, snap2);

        assertEquals(FrameBuffer.KIND_ARC, snap1.elements().visualKind(0));
        assertTrue(snap1.arcs().stripCount() >= 14);
        assertEquals(snap1.arcs().stripCount(), snap2.arcs().stripCount());
        assertEquals(snap1.arcs().totalNodeCount(), snap2.arcs().totalNodeCount());
        for (int i = 0; i < snap1.arcs().totalNodeCount(); i++) {
            assertEquals(snap1.arcs().x(i), snap2.arcs().x(i), 1e-12);
            assertEquals(snap1.arcs().y(i), snap2.arcs().y(i), 1e-12);
            assertEquals(snap1.arcs().z(i), snap2.arcs().z(i), 1e-12);
        }

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_arc_dist", "phases": {"p": {"elements": [{
                  "id": "e", "arc": {"distribution": "TORUS"}
                }]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_arc_bounds", "phases": {"p": {"elements": [{
                  "id": "e", "arc": {"minRadius": 1.0, "maxRadius": 0.5}
                }]}}}
                """));
    }

    @Test
    void vortexEmitterSwirlsAndLiftsParticlesIntoConicalFunnel() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:vortex_particles",
                  "phases": {
                    "spin": {
                      "duration": 2.0,
                      "elements": [{
                        "id": "swirl",
                        "emit": {
                          "burst": 12,
                          "rate": 0,
                          "motion": {
                            "shape": "RING",
                            "spread": [1.0, 0.05, 1.0],
                            "seed": 55,
                            "vortex": {
                              "swirlSpeed": 7.0,
                              "pullIn": 5.0,
                              "lift": 3.0,
                              "baseRadius": 0.3,
                              "topRadius": 1.5,
                              "height": 4.0
                            }
                          },
                          "particle": {
                            "capacity": 16,
                            "lifetime": 2.0,
                            "space": "WORLD",
                            "trail": { "lifetime": 0.5, "spacing": 0.03, "maxPoints": 12 }
                          }
                        }
                      }]
                    }
                  }
                }
                """);
        var session = SkillSession.create(def);
        session.start();
        for (int i = 0; i < 20; i++) session.tick(0.05);

        var snap = session.currentSnapshot();
        var pb = snap.particles();
        assertEquals(12, pb.count());
        assertTrue(snap.trails().stripCount() >= 8);
        double avgY = 0.0;
        for (int i = 0; i < pb.count(); i++) avgY += pb.y(i);
        avgY /= pb.count();
        assertTrue(avgY > 1.2, "Vortex should lift particles well above spawn plane, got avgY=" + avgY);

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_vortex", "phases": {"p": {"elements": [{
                  "id": "e", "emit": { "motion": { "vortex": { "height": 0 } }, "particle": { "lifetime": 1.0 } }
                }]}}}
                """));
    }

    @Test
    void rejectsRemovedCycloneVisualKind() {
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:cyclone_block", "phases": {"p": {"elements": [{"id": "e", "cyclone": {}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:cyclone_kind", "phases": {"p": {"elements": [{"id": "e", "kind": "CYCLONE"}]}}}
                """));
    }

    @Test
    void loadsAndInterpolatesMeshVisualSafely() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:mesh_sword",
                  "phases": {
                    "summon": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "blade",
                          "mesh": { "resource": "runrender:models/vfx/greatsword.obj", "shading": 0.85, "rimStrength": 0.9, "flipV": true }
                        }
                      ]
                    }
                  }
                }
                """);
        var session = SkillSession.create(def);
        session.start();
        session.tick(0.05);
        var snap = RenderSnapshot.createDefault();
        session.sample(0.4, snap);
        var el = snap.elements();
        assertEquals(FrameBuffer.KIND_MESH, el.visualKind(0));
        assertEquals("runrender:models/vfx/greatsword.obj", el.meshResource(0));
        assertTrue(el.axialBeam(0));
        assertEquals(0.85F, el.geomWidth(0), 1e-4F);
        assertEquals(0.9F, el.geomHeight(0), 1e-4F);

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:missing_mesh", "phases": {"p": {"elements": [{"id": "e", "mesh": {}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_shading", "phases": {"p": {"elements": [{"id": "e", "mesh": {"resource": "runrender:sword", "shading": 1.5}}]}}}
                """));
    }

    @Test
    void parsesUvScrollRadialBounceTurbulenceAndParticleMeshPhysics() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:impact_physics",
                  "phases": {
                    "slam": {
                      "duration": 2.0,
                      "elements": [
                        {
                          "id": "wind",
                          "mesh": { "resource": "runrender:models/vfx/wind_shell.obj", "uvScroll": [2.5, -0.5] }
                        },
                        {
                          "id": "debris",
                          "emit": {
                            "burst": 6,
                            "rate": 0,
                            "motion": {
                              "shape": "RING",
                              "spread": [0.5, 0.1, 0.5],
                              "vel": [0, 3.0, 0],
                              "radialSpeed": 4.0,
                              "accel": [0, -20.0, 0],
                              "spinSpeed": 6.0,
                              "turbulence": 1.5,
                              "seed": 42,
                              "bounce": { "groundY": 0.0, "restitution": 0.5, "friction": 0.6 }
                            },
                            "particle": {
                              "capacity": 16,
                              "lifetime": 1.5,
                              "sizeOverLife": [[0, 0.3], [1, 0.3]],
                              "alphaOverLife": [[0, 1.0], [1, 1.0]],
                              "mesh": { "resource": "runrender:models/vfx/debris_rock.obj", "shading": 0.8, "rimStrength": 0.3 }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """);
        var session = SkillSession.create(def);
        session.start();
        var snap = RenderSnapshot.createDefault();
        double minY = Double.POSITIVE_INFINITY;
        for (int t = 0; t < 24; t++) {
            session.tick(0.05);
            session.sample(0.5, snap);
            var pb = snap.particles();
            assertEquals(6, pb.count());
            for (int i = 0; i < pb.count(); i++) {
                assertEquals("runrender:models/vfx/debris_rock.obj", pb.meshResource(i));
                minY = Math.min(minY, pb.y(i));
            }
        }
        assertEquals(2.5F, snap.elements().meshScrollU(0), 1e-4F);
        assertEquals(-0.5F, snap.elements().meshScrollV(0), 1e-4F);
        assertTrue(minY >= -1e-6, "Ground bounce must clamp debris above floorY, minY=" + minY);

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_scroll", "phases": {"p": {"elements": [{"id": "e", "mesh": {"resource": "runrender:x", "uvScroll": [1.0]}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_bounce", "phases": {"p": {"elements": [{"id": "e", "emit": {"motion": {"bounce": {"restitution": 2.0}}, "particle": {"lifetime": 1.0}}}]}}}
                """));
    }

    @Test
    void parsesVelocityParticleMeshAxisDefaultsOverridesAndRollDefaults() {
        for (String shape : new String[] {"CONE", "PYRAMID", "CYLINDER"}) {
            var mesh = parseParticleEmitter(shape, "\"orientation\": \"VELOCITY\"", "").mesh();
            assertEquals(EmitterSpec.MeshOrientation.VELOCITY, mesh.orientation());
            assertEquals(EmitterSpec.MeshForwardAxis.POS_Y, mesh.forwardAxis(), shape);
        }
        assertEquals(EmitterSpec.MeshForwardAxis.POS_Z,
                parseParticleEmitter("SPHERE", "\"orientation\": \"VELOCITY\"", "").mesh().forwardAxis());
        assertEquals(EmitterSpec.MeshForwardAxis.POS_Z,
                parseParticleEmitter("ARC_BLADE", "\"orientation\": \"VELOCITY\"", "").mesh().forwardAxis());
        assertEquals(EmitterSpec.MeshForwardAxis.POS_X,
                parseParticleEmitter("CONE", "\"orientation\": \"VELOCITY\", \"forwardAxis\": \"+X\"", "").mesh().forwardAxis());
        assertEquals(EmitterSpec.MeshForwardAxis.POS_Y,
                parseParticleEmitter("SPHERE", "\"orientation\": \"VELOCITY\", \"forwardAxis\": \"Y\"", "").mesh().forwardAxis());

        assertEquals(0.0, parseParticleEmitter("CONE", "\"orientation\": \"VELOCITY\"", "").spinSpeed());
        var legacy = parseParticleEmitter("CONE", "", "");
        assertEquals(EmitterSpec.MeshOrientation.EULER, legacy.mesh().orientation());
        assertEquals(5.5, legacy.spinSpeed());
        assertEquals(4.25, parseParticleEmitter("CONE", "\"orientation\": \"VELOCITY\"", "\"spinSpeed\": 4.25").spinSpeed());
        assertThrows(VdfException.class, () -> parseParticleEmitter("CONE", "\"orientation\": \"FACING_CAMERA\"", ""));
        assertThrows(VdfException.class, () -> parseParticleEmitter("CONE", "\"orientation\": \"VELOCITY\", \"forwardAxis\": \"W\"", ""));
    }

    private static EmitterSpec.Spec parseParticleEmitter(String shape, String meshOptions, String motionOptions) {
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:velocity_mesh_parser",
                  "phases": {"p": {"elements": [{
                    "id": "debris",
                    "emit": {
                      "motion": {%s},
                      "particle": {
                        "lifetime": 1.0,
                        "sizeOverLife": [[0, 0.2], [1, 0.2]],
                        "alphaOverLife": [[0, 1], [1, 1]],
                        "mesh": {"shape": "%s"%s}
                      }
                    }
                  }]}}
                }
                """.formatted(motionOptions, shape, meshOptions.isEmpty() ? "" : ", " + meshOptions);
        return VdfJsonReader.load(json).phase("p").elements().getFirst().emitter();
    }

    @Test
    void rejectsLegacyVersionMissingFieldsAndBrokenReferences() {
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 1, "id": "a:b", "phases": {"p": {"elements": [{"id":"e"}]}}}
                """));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "bad id", "phases": {"p": {"elements": [{"id":"e"}]}}}
                """));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "a:missing_target",
                  "phases": {
                    "p": {
                      "elements": [{"id": "e"}],
                      "next": {"on": "COMPLETE", "to": "nonexistent", "anchor": "e"}
                    }
                  }
                }
                """));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "a:bad_anchor",
                  "phases": {
                    "p1": {"elements": [{"id": "e1"}], "next": {"on": "COMPLETE", "to": "p2", "anchor": "missing_el"}},
                    "p2": {"elements": [{"id": "e2"}]}
                  }
                }
                """));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "a:bad_curve",
                  "phases": {
                    "p": {
                      "elements": [{
                        "id": "e",
                        "ribbon": {"widthOverLife": [[0.8, 1.0], [0.2, 0.5]]}
                      }]
                    }
                  }
                }
                """));
    }

    @Test
    void rejectsRemovedTunnelVisualKind() {
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:tunnel_block", "phases": {"p": {"elements": [{"id": "e", "tunnel": {}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:tunnel_kind", "phases": {"p": {"elements": [{"id": "e", "kind": "TUNNEL"}]}}}
                """));
    }

    @Test
    void loadsAndValidatesDistortionShockwaveDefaultsAndRanges() {
        SkillDefinition def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:distortion_ring",
                  "phases": {
                    "launch": {
                      "duration": 0.8,
                      "elements": [{
                        "id": "shock",
                        "duration": 0.8,
                        "path": {"kind": "POINT", "space": "LOCAL"},
                        "orientationSpace": "LOCAL",
                        "distortion": {}
                      }]
                    }
                  }
                }
                """);
        VisualSpec.Distortion d = assertInstanceOf(
                VisualSpec.Distortion.class,
                def.phase("launch").elements().get(0).visual());
        assertEquals(0.30, d.minRadius(), 1e-9);
        assertEquals(3.40, d.maxRadius(), 1e-9);
        assertEquals(0.24, d.thicknessRatio(), 1e-9);
        assertEquals(0.65, d.strength(), 1e-9);
        assertEquals(36, d.facets());
        assertFalse(d.cameraFacing());

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_dist_rad", "phases": {"p": {"elements": [{"id": "e", "distortion": {"minRadius": 4.0, "maxRadius": 2.0}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_dist_face", "phases": {"p": {"elements": [{"id": "e", "distortion": {"facing": "BILLBOARD"}}]}}}
                """));
    }

    @Test
    void loadsProceduralMeshShapesAnd3DTubularRibbonSchema() {
        String[] shapes = {"CUBE", "PYRAMID", "SPHERE", "CONE", "CYLINDER", "TORUS", "ARC_BLADE", "RING_SHELL"};
        String[] expectedIds = {
                "runrender:procedural/cube",
                "runrender:procedural/pyramid",
                "runrender:procedural/sphere/f16",
                "runrender:procedural/cone/f16",
                "runrender:procedural/cylinder/f16",
                "runrender:procedural/torus/r750_t220_s24_p12",
                "runrender:procedural/arc_blade/r1100_w450_k120_a135000_s16_ts80_te80",
                "runrender:procedural/ring_shell/r1000_w360_k140_s24_p10_c1"
        };
        for (int i = 0; i < shapes.length; i++) {
            String shape = shapes[i];
            SkillDefinition def = VdfJsonReader.load("""
                    {
                      "vdf_version": 2,
                      "id": "test:shape_%d",
                      "phases": {
                        "show": {
                          "duration": 1.0,
                          "elements": [{
                            "id": "m",
                            "mesh": { "shape": "%s" }
                          }, {
                            "id": "p",
                            "emit": {
                              "burst": 1,
                              "particle": {
                                "capacity": 4,
                                "lifetime": 1.0,
                                "mesh": { "shape": "%s" }
                              }
                            }
                          }]
                        }
                      }
                    }
                    """.formatted(i, shape, shape));
            var elements = def.phase("show").elements();
            VisualSpec.Mesh m = assertInstanceOf(VisualSpec.Mesh.class, elements.get(0).visual());
            assertEquals(expectedIds[i], m.resource());
            assertEquals(expectedIds[i], elements.get(1).emitter().mesh().resource());
        }

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_shape", "phases": {"p": {"elements": [{"id": "e", "mesh": {"shape": "DODECAHEDRON"}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:empty_mesh", "phases": {"p": {"elements": [{"id": "e", "mesh": {}}]}}}
                """));

        SkillDefinition tubeDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:tube_ribbon",
                  "phases": {
                    "run": {
                      "duration": 2.0,
                      "elements": [{
                        "id": "trail",
                        "duration": 2.0,
                        "path": { "kind": "LINEAR", "from": [0, 0, 0], "to": [4, 0, 0] },
                        "ribbon": { "facing": "TUBE", "tubeSides": 10, "maxPoints": 32, "spacing": 0.05, "lifetime": 0.8 }
                      }]
                    }
                  }
                }
                """);
        VisualSpec.Ribbon rSpec = assertInstanceOf(VisualSpec.Ribbon.class,
                tubeDef.phase("run").elements().get(0).visual());
        assertEquals(VisualSpec.Ribbon.Facing.TUBE, rSpec.facing());
        assertEquals(10, rSpec.tubeSides());

        var session = SkillSession.create(tubeDef);
        session.start();
        var snap = RenderSnapshot.createDefault();
        for (int t = 0; t < 6; t++) {
            session.tick(0.05);
        }
        session.sample(0.5, snap);
        RibbonBuffer rb = snap.ribbons();
        assertTrue(rb.stripCount() >= 1);
        assertEquals(RibbonBuffer.FACING_TUBE, rb.facingMode(0));
        assertEquals(10, rb.tubeSides(0));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_tube_sides", "phases": {"p": {"elements": [{"id": "e", "ribbon": {"facing": "TUBE", "tubeSides": 2}}]}}}
                """));
    }

    @Test
    void omittedAlphaAndDensityCurvesUseSemanticFadeDefaults() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:semantic_curves",
                  "phases": {
                    "run": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "mist",
                          "volume": { "shape": "SPHERE", "radius": 1.0, "height": 2.0 }
                        },
                        {
                          "id": "sparks",
                          "emit": {
                            "burst": 2,
                            "particle": { "lifetime": 1.0 }
                          }
                        },
                        {
                          "id": "ribbon_no_curve",
                          "ribbon": { "maxPoints": 8, "spacing": 0.1, "lifetime": 0.5 }
                        }
                      ]
                    }
                  }
                }
                """);
        var elements = def.phase("run").elements();
        var vol = assertInstanceOf(VisualSpec.VolumeSmoke.class, elements.get(0).visual());
        assertEquals(0.0, vol.densityOverLife().sample(0.0), 1e-6);
        assertEquals(1.0, vol.densityOverLife().sample(0.5), 1e-6);
        assertEquals(0.0, vol.densityOverLife().sample(1.0), 1e-6);
        assertEquals(1.0, vol.scaleOverLife().sample(0.0), 1e-6);
        assertEquals(1.0, vol.scaleOverLife().sample(1.0), 1e-6);

        var emitter = elements.get(1).emitter();
        assertEquals(1.0, emitter.alphaOverLife().sample(0.0), 1e-6);
        assertEquals(0.5, emitter.alphaOverLife().sample(0.5), 1e-6);
        assertEquals(0.0, emitter.alphaOverLife().sample(1.0), 1e-6);
        assertEquals(1.0, emitter.sizeOverLife().sample(0.0), 1e-6);
        assertEquals(1.0, emitter.sizeOverLife().sample(1.0), 1e-6);

        var ribbon = assertInstanceOf(VisualSpec.Ribbon.class, elements.get(2).visual());
        assertEquals(1.0, ribbon.widthOverLife().sample(0.0), 1e-6);
        assertEquals(1.0, ribbon.widthOverLife().sample(1.0), 1e-6);
    }

    @Test
    void rejectsUnknownKeysInStrictVdfBlocksAndAllowsSchemaHeader() {
        assertDoesNotThrow(() -> VdfJsonReader.load("""
                {
                  "$schema": "../../docs/schemas/runrender-vdf.schema.json",
                  "vdf_version": 2,
                  "id": "test:with_schema",
                  "phases": { "p": { "elements": [{ "id": "e", "plane": { "width": 1, "height": 1 } }] } }
                }
                """));

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_root", "typo": 1, "phases": {"p": {"elements": [{"id": "e"}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_el", "phases": {"p": {"elements": [{"id": "e", "facingMode": "TUBE"}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_emit", "phases": {"p": {"elements": [{"id": "e", "emit": {"particle": {"lifetime": 1.0, "alpha_over_life": [[0,1],[1,0]]}}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_mesh", "phases": {"p": {"elements": [{"id": "e", "mesh": {"shape": "CUBE", "unknownProp": true}}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:bad_expr", "phases": {"p": {"elements": [{"id": "e", "scale": [{"sin": 1, "extra": 2}, 1, 1]}]}}}
                """));
    }

    @Test
    void supportsBaseRotationDegAndDynamicRotationDegAndRejectsAmbiguousPairs() {
        var def = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:deg_rotation",
                  "phases": {
                    "run": {
                      "duration": 2.0,
                      "elements": [{
                        "id": "ring",
                        "duration": 2.0,
                        "baseRotationDeg": [90.0, 0.0, 0.0],
                        "rotationDeg": [0.0, { "mul": [{ "time": "ELEMENT" }, 180.0] }, 0.0],
                        "mesh": { "shape": "TORUS", "radius": 1.0, "tubeRadius": 0.1 }
                      }]
                    }
                  }
                }
                """);
        var el = def.phase("run").elements().getFirst();
        assertEquals(Math.PI * 0.5, el.baseRotationRad().x(), 1e-6);

        SkillSession session = SkillSession.create(def);
        session.start();
        for (int t = 0; t < 10; t++) session.tick(0.05); // 0.5s -> 90 deg yaw
        var fb = session.currentSnapshot().elements();
        // Verify rotated basis stays finite & normalized
        double bx = fb.basisAt(0, 0), by = fb.basisAt(0, 1), bz = fb.basisAt(0, 2);
        assertEquals(1.0, Math.sqrt(bx * bx + by * by + bz * bz), 1e-4);

        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:both_base", "phases": {"p": {"elements": [{"id": "e", "baseRotation": [0,0,0], "baseRotationDeg": [0,0,0]}]}}}
                """));
        assertThrows(VdfException.class, () -> VdfJsonReader.load("""
                {"vdf_version": 2, "id": "a:both_rot", "phases": {"p": {"elements": [{"id": "e", "rotation": [0,0,0], "rotationDeg": [0,0,0]}]}}}
                """));
    }

    @Test
    void validatesUnknownKeysAcrossAllSubBlocksAndFlatElements() {
        // Valid flat elements (shape directly on element, and explicit kind + flat fields) plus valid curve clock.
        var flatDef = VdfJsonReader.load("""
                {
                  "vdf_version": 2,
                  "id": "test:flat_and_rgb",
                  "params": { "p": { "default": 1.0, "min": 0.5, "max": 2.0 } },
                  "phases": {
                    "run": {
                      "duration": 1.0,
                      "elements": [
                        {
                          "id": "flat_cube",
                          "shape": "CUBE",
                          "shading": 0.5,
                          "material": { "color": { "rgb": [0.2, 0.4, 0.6], "alpha": { "curve": [[0, 1], [1, 0]], "clock": "ELEMENT" } }, "blend": "ALPHA" }
                        },
                        {
                          "id": "flat_plane",
                          "kind": "PLANE",
                          "width": 2.0,
                          "height": 1.5
                        },
                        {
                          "id": "flat_radial",
                          "kind": "RADIAL",
                          "diameter": 3.0,
                          "innerDiameter": 1.0,
                          "facing": "ELEMENT"
                        }
                      ]
                    }
                  }
                }
                """);
        assertInstanceOf(VisualSpec.Mesh.class, flatDef.phase("run").elements().get(0).visual());
        assertInstanceOf(VisualSpec.Plane.class, flatDef.phase("run").elements().get(1).visual());
        assertInstanceOf(VisualSpec.Radial.class, flatDef.phase("run").elements().get(2).visual());

        String[] invalidCases = {
                """
                {"vdf_version":2,"id":"a:b","params":{"p":{"default":1,"typo":2}},"phases":{"p":{"elements":[{"id":"e"}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"typo":1,"elements":[{"id":"e"}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e"}],"transitions":[{"on":"COMPLETE","typo":1}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","ground":{"enabled":true,"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","path":{"kind":"POINT","typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","path":{"kind":"LINEAR","typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","path":{"kind":"BEZIER","segments":[{"p0":[0,0,0],"p1":[0,0,0],"p2":[0,0,0],"p3":[1,0,0],"typo":1}]}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","path":{"kind":"HELIX","typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","material":{"color":{"rgb":[1,1,1],"typo":1}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","material":{"blend":"ALPHA","typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","plane":{"width":1,"height":1,"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","radial":{"diameter":1,"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","arc":{"distribution":"SPHERE","typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","distortion":{"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","ribbon":{"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","beam":{"width":1,"typo":1}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"typo":1,"particle":{"lifetime":1}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"motion":{"typo":1},"particle":{"lifetime":1}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"motion":{"vortex":{"typo":1}},"particle":{"lifetime":1}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"motion":{"bounce":{"typo":1}},"particle":{"lifetime":1}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"particle":{"lifetime":1,"mesh":{"shape":"CUBE","typo":1}}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","emit":{"particle":{"lifetime":1,"trail":{"typo":1}}}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","material":{"color":[1,1,1,{"curve":[[0,1],[1,0]],"typo":1}]}}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","kind":"ARC","width":0.1,"typo":1}]}}}
                """,
                """
                {"vdf_version":2,"id":"a:b","phases":{"p":{"elements":[{"id":"e","kind":"ARC","arc":{"width":0.1},"width":0.1}]}}}
                """
        };
        for (String bad : invalidCases) {
            assertThrows(VdfException.class, () -> VdfJsonReader.load(bad), "Expected rejection for: " + bad);
        }
    }

    @Test
    void flatBillboardAliasesHonorAuthoredDimensionsAndSpin() {
        for (String kind : new String[]{"BILLBOARD", "PARTICLE", "BEAM"}) {
            String json = """
                    {"vdf_version":2,"id":"test:flat","phases":{"p":{"elements":[
                      {"id":"s","kind":"%s","width":2,"height":3,"spin":{"mul":[2,{"time":"ELEMENT"}]}}
                    ]}}}
                    """.formatted(kind);
            var session = SkillSession.create(VdfJsonReader.load(json));
            session.start();
            session.tick(0.10);
            var frame = session.currentSnapshot().elements();
            assertEquals(2, frame.geomWidth(0), kind);
            assertEquals(3, frame.geomHeight(0), kind);
            assertEquals("BEAM".equals(kind), frame.axialBeam(0));
            assertEquals(0.20, frame.spinAngle(0), 1e-9);
            assertThrows(VdfException.class, () -> VdfJsonReader.load(json.replace("\"width\":2", "\"width\":-1")));
        }
    }

    @Test
    void nestedBeamAndImplicitBillboardDefaultsAreUnchanged() {
        var session = SkillSession.create(VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:nested","phases":{"p":{"elements":[
                  {"id":"beam","beam":{"width":1,"length":4,"spin":2}},
                  {"id":"dot","billboard":{"width":2,"height":3,"beam":true}},
                  {"id":"default"}
                ]}}}
                """));
        session.start();
        var frame = session.currentSnapshot().elements();
        assertTrue(frame.axialBeam(0));
        assertEquals(4, frame.geomHeight(0));
        assertEquals(2, frame.spinAngle(0));
        assertTrue(frame.axialBeam(1));
        assertEquals(3, frame.geomHeight(1));
        assertFalse(frame.axialBeam(2));
        assertEquals(0.4f, frame.geomWidth(2));
        assertEquals(0.4f, frame.geomHeight(2));
        assertEquals(0, frame.spinAngle(2));
    }
}
