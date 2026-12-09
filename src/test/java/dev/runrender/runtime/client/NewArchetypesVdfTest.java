package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.CastOriginSpec;
import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.SkillMotionSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.simulation.SpaceTransform;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class NewArchetypesVdfTest {
    @Test
    void builtinZoneBarrierAndTetherSkillsAndVdfsParseWithWorld3dPrimitives() throws Exception {
        for (String name : List.of("chrono_zone", "bastion_wall", "arc_tether")) {
            SkillSpec spec = SkillJsonReader.parseSkill(
                    readUtf8("/data/runrender/skills/" + name + ".json"), "runrender:" + name);
            SkillDefinition def = VdfJsonReader.load(
                    readUtf8("/assets/runrender/vdf/" + name + ".vdf.json"));
            assertNotNull(def);
            assertTrue(spec.recast().enabled());
            def.phases().values().forEach(phase -> phase.elements().forEach(el -> {
                assertFalse(el.visual() instanceof VisualSpec.Billboard b && !b.axialBeam(),
                        "Built-in archetype VDF must not use non-beam billboard: " + name);
                if (el.visual() instanceof VisualSpec.Radial radial) {
                    assertNotEquals(VisualSpec.Radial.Facing.CAMERA, radial.facing());
                }
            }));
        }

        // Verify arc_tether beam length reads scaleY and axial arc length reads scaleZ from param "reach".
        SkillDefinition tetherDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/arc_tether.vdf.json"));
        SkillSession session = SkillSession.create(tetherDef);
        session.setParam("reach", 9.5);
        session.start();
        session.tick(0.25);
        var fb = session.currentSnapshot().elements();
        boolean sawBeamReach = false;
        boolean sawArcReach = false;
        for (int i = 0; i < fb.count(); i++) {
            if ("tether_beam".equals(fb.id(i))) {
                assertEquals(9.5, fb.scaleY(i), 1e-4, "beam length must scale along Y axis");
                sawBeamReach = true;
            }
            if ("tether_arcs".equals(fb.id(i))) {
                assertEquals(9.5, fb.scaleZ(i), 1e-4, "axial arc must scale along Z axis");
                sawArcReach = true;
            }
        }
        assertTrue(sawBeamReach && sawArcReach);

        SkillSpec zone = SkillJsonReader.parseSkill(readUtf8("/data/runrender/skills/chrono_zone.json"), "runrender:chrono_zone");
        assertInstanceOf(SkillMotionSpec.Stationary.class, zone.entryStage().motion());
        assertEquals(DetectorSpec.Shape.CYLINDER, zone.entryStage().detector().shape());
        assertEquals(2, zone.hitTriggers().size());

        SkillSpec barrier = SkillJsonReader.parseSkill(readUtf8("/data/runrender/skills/bastion_wall.json"), "runrender:bastion_wall");
        assertInstanceOf(SkillMotionSpec.WallFrame.class, barrier.entryStage().motion());
        assertEquals(DetectorSpec.Shape.ORIENTED_WALL, barrier.entryStage().detector().shape());
        assertTrue(barrier.damageImmunity().onCast().reaction().reflectDamage() > 0.0);

        SkillSpec tether = SkillJsonReader.parseSkill(readUtf8("/data/runrender/skills/arc_tether.json"), "runrender:arc_tether");
        assertInstanceOf(SkillMotionSpec.LinkedTether.class, tether.entryStage().motion());
        assertEquals(2, tether.maxCharges());
        assertEquals(CastOriginSpec.Base.HAND, tether.resolvedCastOrigin().base());

        SkillSpec javelin = SkillJsonReader.parseSkill(readUtf8("/data/runrender/skills/prism_javelin.json"), "runrender:prism_javelin");
        assertEquals(CastOriginSpec.Base.HAND, javelin.resolvedCastOrigin().base());
    }

    @Test
    void castOriginResolvesHandMirroringBackRingStabilityAndAimConvergence() {
        Vec3 feet = new Vec3(0.0, 64.0, 0.0);
        Vec3 eyes = new Vec3(0.0, 65.62, 0.0);
        // Facing +Z (yaw = 0): screen-right is -X, screen-left is +X.
        Vec3 aimZ = new Vec3(0.0, 0.0, 1.0);
        CastOriginSpec hand = new CastOriginSpec(CastOriginSpec.Base.HAND, 0.4, -0.35, 0.5, true);

        Vec3 rightHand = CastOriginResolver.resolveOffsetPoint(eyes, feet, 1.8, 0.0f, aimZ, false, hand);
        Vec3 leftHand = CastOriginResolver.resolveOffsetPoint(eyes, feet, 1.8, 0.0f, aimZ, true, hand);
        assertEquals(-0.4, rightHand.x, 1e-4);
        assertEquals(65.27, rightHand.y, 1e-4);
        assertEquals(0.5, rightHand.z, 1e-4);
        assertEquals(0.4, leftHand.x, 1e-4);

        // Converged shot from right hand aimed at (0, 65.62, 10) crosses centerline back at target point.
        Vec3 converged = CastOriginResolver.convergeDirection(rightHand, new Vec3(0.0, 65.62, 10.0), aimZ);
        assertTrue(converged.x > 0.0, "Right-hand shot must angle inward toward crosshair target");
        assertTrue(converged.y > 0.0, "Low hand shot must angle upward toward eye-level crosshair");

        // Back ring ignores vertical pitch so portals stay upright behind shoulders even when looking straight up.
        CastOriginSpec back = new CastOriginSpec(CastOriginSpec.Base.BACK_RING, 0.0, 0.0, -0.6, false);
        Vec3 backFlat = CastOriginResolver.resolveOffsetPoint(eyes, feet, 1.8, 0.0f, new Vec3(0, 1, 0), false, back);
        assertEquals(0.0, backFlat.x, 1e-4);
        assertEquals(64.0 + 0.72 * 1.8, backFlat.y, 1e-4);
        assertEquals(-0.6, backFlat.z, 1e-4);
    }

    @Test
    void arcTetherRecastDetonationElementsAllConvergeAtRotatedTargetPosition() throws Exception {
        SkillDefinition tetherDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/arc_tether.vdf.json"));
        SpaceTransform.MutableOrigin rotated = new SpaceTransform.MutableOrigin();
        rotated.set(0.0, 64.0, 0.0, Math.PI * 0.5); // Looking along -X instead of +Z (South).
        SkillSession session = SkillSession.create(tetherDef, rotated);
        session.setParam("reach", 10.0);
        session.start();
        session.tick(0.5);
        session.signal("recast");
        session.tick(0.25);

        assertEquals(-10.25, findX(session, "detonate_flash"), 1e-3);
        assertEquals(0.0, findZ(session, "detonate_flash"), 1e-3);
        assertEquals(-10.25, findX(session, "detonate_ring"), 1e-3,
                "detonate_ring must explode at target along rotated tether, never fixed world +Z");
        assertEquals(0.0, findZ(session, "detonate_ring"), 1e-3);
        assertEquals(-10.25, findX(session, "detonate_bolts"), 1e-3);
        assertEquals(0.0, findZ(session, "detonate_bolts"), 1e-3);
    }

    private static double findX(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.x(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    @Test
    void electrifiedStatusAndPulseAdaptToEntityDimensionsAndRecastImplodesBeforeBurst() throws Exception {
        SkillDefinition statusDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/status_electrified.vdf.json"));

        SkillSession spider = SkillSession.create(statusDef);
        spider.setParam("bbWidth", 1.4);
        spider.setParam("bbHeight", 0.9);
        spider.start();
        spider.tick(0.2);
        double spiderCrownY = findY(spider, "charge_crown");
        double spiderCrownScale = findScaleX(spider, "charge_crown");

        SkillSession tall = SkillSession.create(statusDef);
        tall.setParam("bbWidth", 0.6);
        tall.setParam("bbHeight", 2.9);
        tall.start();
        tall.tick(0.2);
        double tallCrownY = findY(tall, "charge_crown");
        double tallCrownScale = findScaleX(tall, "charge_crown");

        assertTrue(tallCrownY > spiderCrownY + 1.5, "Crown must track entity height");
        assertTrue(tallCrownY >= 2.9 + 0.34, "Tall crown must clear tall heads/horns");
        assertTrue(spiderCrownScale > tallCrownScale * 1.5, "Crown radius must track wider mobs");
        assertTrue(spiderCrownScale > 1.4 * Math.sqrt(2.0) * 0.5, "Crown radius must clear hitbox corners");

        AABB wardenBox = new AABB(-0.45, 0.0, -0.45, 0.45, 2.9, 0.45);
        Vec3 front = EntityVfxFit.frontSurfaceContact(new Vec3(0.0, 1.45, -5.0), wardenBox);
        assertEquals(-0.45, front.z, 1e-4, "Front contact must sit on outer front face of hitbox");
        assertEquals(EntityVfxFit.crownOffsetY(2.9), tallCrownY, 1e-4);
        assertEquals(EntityVfxFit.crownRadius(1.4), spiderCrownScale, 1e-4);

        SkillDefinition pulseDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/electric_orb_pulse.vdf.json"));
        SkillSession pulse = SkillSession.create(pulseDef);
        pulse.setParam("heightOffset", 1.15);
        pulse.start();
        pulse.tick(0.05);
        assertEquals(1.15, findY(pulse, "shock_front"), 1e-4);

        for (String name : List.of("arc_tether", "chrono_zone", "bastion_wall")) {
            SkillDefinition def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/" + name + ".vdf.json"));
            SkillSession s = SkillSession.create(def);
            if ("arc_tether".equals(name)) {
                s.setParam("reach", 10.0);
                s.setParam("collarRadius", 0.52);
            }
            s.start();
            s.tick(0.5);
            if ("arc_tether".equals(name)) {
                assertEquals(9.98, findZ(s, "tether_collar"), 1e-4);
                assertEquals(0.52, findScaleX(s, "tether_collar"), 1e-4);
            }
            s.signal("recast");
            assertEquals("recast_detonate", s.currentPhaseId());
            s.tick(0.10);
            assertEquals(SkillSession.State.RUNNING, s.state(), "Implosion phase must stay alive");
            if ("arc_tether".equals(name)) {
                double orbZ = findZ(s, "drain_muzzle_orb");
                double beamZ = findZ(s, "drain_beam");
                double beamLen = findScaleY(s, "drain_beam");
                assertTrue(orbZ > 1.0 && orbZ < 10.0, "Muzzle orb must channel toward target during recast implosion");
                assertEquals(10.0, beamZ + beamLen, 0.2, "Draining beam tip must remain anchored at target");
            }
            s.tick(0.20);
            assertTrue(hasActive(s, "chrono_zone".equals(name) || "arc_tether".equals(name) ? "detonate_bolts" : "shatter_bolts"));
        }
    }

    @Test
    void aegisParryOffsetTiltsWithLocalPitchWhileTorusBasisStaysWorldUp() throws Exception {
        SkillDefinition parryDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/aegis_parry.vdf.json"));
        var pitchedSpace = new VfxPlayback.DynamicSpace(
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(-90.0f, 45.0f), 1, false);
        SkillSession session = SkillSession.create(parryDef, pitchedSpace);
        session.start();
        session.tick(0.05);

        var fb = session.currentSnapshot().elements();
        int torusIndex = -1;
        for (int i = 0; i < fb.count(); i++) {
            if ("parry_shock_torus".equals(fb.id(i)) && fb.active(i)) {
                torusIndex = i;
                break;
            }
        }
        assertTrue(torusIndex >= 0, "Expected parry_shock_torus to be active");
        double sqHalf = Math.sqrt(0.5);
        assertEquals(0.45 * sqHalf, fb.y(torusIndex), 1e-6);
        assertTrue(fb.x(torusIndex) > 0.30, "Expected LOCAL offset +Y to tilt toward pitched forward +X");
        assertEquals(1.0, fb.basisAt(torusIndex, 4), 1e-6, "Expected WORLD orientationSpace basis to stay +Y up");
    }

    @Test
    void voidOrbDropRingStaysHorizontalAfterPitchedFlightAndSignal() throws Exception {
        SkillDefinition orbDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/void_orb_drop.vdf.json"));
        var pitchedFlightSpace = new VfxPlayback.DynamicSpace(
                Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(-35.0f, 50.0f), -1, false);
        SkillSession session = SkillSession.create(orbDef, pitchedFlightSpace);
        session.start();
        session.tick(0.05);
        assertTrue(session.signal(new dev.runrender.playback.SignalPayload(
                "activate", Map.of(), new dev.runrender.model.Vec3(1.0, 65.0, 2.0),
                new dev.runrender.model.Vec3(0.0, -0.8, 0.6))));
        session.tick(0.10);

        var fb = session.currentSnapshot().elements();
        int ringIdx = -1;
        for (int i = 0; i < fb.count(); i++) {
            if ("void_field_ring".equals(fb.id(i)) && fb.active(i)) {
                ringIdx = i;
                break;
            }
        }
        assertTrue(ringIdx >= 0, "Expected void_field_ring to be active after activate signal");
        assertEquals(1.0, fb.basisAt(ringIdx, 4), 1e-6, "void_field_ring local Y axis must remain world +Y up");
    }

    @Test
    void allEightBuiltinSkillsPassStrictJsonValidation() throws Exception {
        for (String name : List.of(
                "aegis_ward", "arc_tether", "bastion_wall", "chrono_zone",
                "electric_orb", "prism_javelin", "solaris_beam", "void_orb_drop", "void_singularity")) {
            SkillSpec spec = SkillJsonReader.parseSkill(
                    readUtf8("/data/runrender/skills/" + name + ".json"), "runrender:" + name);
            assertNotNull(spec);
            assertEquals("runrender:" + name, spec.id());
        }
    }

    @Test
    void solarisBeamAndVoidSingularityArchetypesBindAndPlayBackCleanly() throws Exception {
        SkillSpec beamSpec = SkillJsonReader.parseSkill(
                readUtf8("/data/runrender/skills/solaris_beam.json"), "runrender:solaris_beam");
        assertInstanceOf(SkillMotionSpec.CasterAttached.class, beamSpec.entryStage().motion());
        assertEquals(DetectorSpec.Shape.RAY_CAPSULE, beamSpec.entryStage().detector().shape());
        assertEquals("beamLength", beamSpec.entryStage().effects().lengthParam());
        assertEquals(CastOriginSpec.Base.HAND, beamSpec.resolvedCastOrigin().base());

        SkillDefinition beamDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/solaris_beam.vdf.json"));
        SkillSession beamSession = SkillSession.create(beamDef);
        beamSession.setParam("beamLength", 14.5);
        beamSession.start();
        beamSession.tick(0.25);
        assertEquals(14.5, findScaleY(beamSession, "beam_core"), 1e-4);
        assertEquals(14.5, findScaleZ(beamSession, "beam_arcs"), 1e-4);
        assertEquals(14.5, findZ(beamSession, "end_flare_ring"), 1e-4);
        assertTrue(beamSession.currentSnapshot().particles().count() > 0);

        SkillSpec pullSpec = SkillJsonReader.parseSkill(
                readUtf8("/data/runrender/skills/void_singularity.json"), "runrender:void_singularity");
        assertInstanceOf(SkillMotionSpec.Stationary.class, pullSpec.entryStage().motion());
        assertEquals(DetectorSpec.Shape.POINT_SPHERE, pullSpec.entryStage().detector().shape());
        assertEquals("hit", pullSpec.vfx().hitSignal());

        SkillDefinition pullDef = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/void_singularity.vdf.json"));
        SkillSession pullSession = SkillSession.create(pullDef);
        pullSession.setParam("radius", 8.0);
        pullSession.start();
        pullSession.tick(0.25);
        assertTrue(hasActive(pullSession, "singularity_core"));
        assertTrue(hasActive(pullSession, "accretion_torus"));
        assertEquals(8.0 * 0.96, findScaleX(pullSession, "outer_field_torus"), 1e-2);
        assertTrue(pullSession.currentSnapshot().particles().count() > 0);

        pullSession.signal("hit");
        pullSession.tick(0.15);
        assertTrue(hasActive(pullSession, "pop_flash"));
        assertTrue(hasActive(pullSession, "pop_distortion"));
    }

    @Test
    void allEightBuiltinSkillsPassSkillVdfContractAuditCleanlyAndMismatchesAreReported() throws Exception {
        List<SkillSpec> skills = new java.util.ArrayList<>();
        for (String name : List.of(
                "aegis_ward", "arc_tether", "bastion_wall", "chrono_zone",
                "electric_orb", "prism_javelin", "solaris_beam", "void_orb_drop", "void_singularity")) {
            skills.add(SkillJsonReader.parseSkill(
                    readUtf8("/data/runrender/skills/" + name + ".json"), "runrender:" + name));
        }
        Map<Identifier, SkillDefinition> vdfs = new LinkedHashMap<>();
        for (String vdfName : List.of(
                "aegis_ward", "aegis_parry", "arc_tether", "bastion_wall", "chrono_zone",
                "electric_orb", "electric_orb_pulse", "electric_orb_arc", "electric_orb_chain_arc",
                "status_electrified", "prism_javelin", "mark_detonate", "solaris_beam", "void_orb_drop", "void_singularity")) {
            vdfs.put(Identifier.fromNamespaceAndPath("runrender", vdfName),
                    VdfJsonReader.load(readUtf8("/assets/runrender/vdf/" + vdfName + ".vdf.json")));
        }
        assertEquals(List.of(), SkillVdfContractAudit.audit(skills, vdfs));

        // Negative contract test: BEAM skill referencing a VDF that lacks beamLength reports a clear warning.
        SkillSpec badBeam = SkillJsonReader.parseSkill("""
                {
                  "$schema": "../../docs/schemas/runrender-skill.schema.json",
                  "schema_version": 2,
                  "id": "test:bad_beam",
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 16.0 },
                    "detector": { "shape": "RAY_CAPSULE" },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 20, "interval_ticks": 4 },
                    "effects": { "length_param": "missingLen" }
                  },
                  "vfx": { "asset": "runrender:void_singularity" }
                }
                """, "test:bad_beam");
        List<String> warnings = SkillVdfContractAudit.audit(List.of(badBeam), vdfs);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("missingLen"));
    }

    private static double findY(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.y(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    private static double findZ(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.z(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    private static double findScaleX(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.scaleX(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    private static double findScaleY(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.scaleY(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    private static double findScaleZ(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return fb.scaleZ(i);
        }
        fail("Missing active element " + elementId);
        return 0.0;
    }

    private static boolean hasActive(SkillSession session, String elementId) {
        var fb = session.currentSnapshot().elements();
        for (int i = 0; i < fb.count(); i++) {
            if (elementId.equals(fb.id(i)) && fb.active(i)) return true;
        }
        return false;
    }

    private static String readUtf8(String path) throws Exception {
        try (var stream = NewArchetypesVdfTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
