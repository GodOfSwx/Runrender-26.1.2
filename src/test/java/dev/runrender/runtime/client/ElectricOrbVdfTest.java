package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.model.SkillDefinition;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.ArcBuffer;
import dev.runrender.presentation.RenderSnapshot;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ElectricOrbVdfTest {
    private static final List<String> ELECTRIC_ORB_VDFS = List.of(
            "electric_orb",
            "electric_orb_pulse",
            "electric_orb_arc",
            "electric_orb_chain_arc"
    );

    @AfterEach
    void tearDown() {
        ObjMeshCache.clear();
    }

    @Test
    void flightArcsStayConnectedFromCoreToShellAcrossPulses() throws IOException {
        var def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/electric_orb.vdf.json"));
        var session = SkillSession.create(def);
        session.setParam("diameter", 1.6);
        session.start();
        var before = RenderSnapshot.createDefault();
        before.copyFrom(session.currentSnapshot());
        session.tick(0.19);

        var initial = before.arcs();
        var later = session.currentSnapshot().arcs();
        assertEquals(4, initial.stripCount());
        assertEquals(4, later.stripCount());
        for (int i = 0; i < initial.stripCount(); i++) {
            int matched = later.findMatchingStrip(initial.elementSlot(i), initial.phaseVisit(i),
                    initial.arcId(i), initial.pulseIndex(i));
            assertTrue(matched >= 0, "The same strip should survive the next pulse");
            int first = initial.nodeStart(i), current = later.nodeStart(matched);
            assertEquals(13, initial.nodeCount(i));
            assertEquals(0.128, distance(later, current), 1e-7);
            assertTrue(distance(later, current) < session.currentSnapshot().elements().scaleX(0) * 0.5);
            for (int offset = 8; offset < later.nodeCount(matched); offset++) {
                assertEquals(0.8, distance(later, current + offset), 1e-7);
            }
            assertEquals(0.30f, later.r(current), 1e-6f);
            assertEquals(0.77f, later.r(current + 8), 1e-6f);
            assertTrue(later.a(current + 8) >= 0.90f);
            assertEquals(0.0f, later.a(current + 12));
            assertTrue(Math.abs(initial.x(first + 4) - later.x(current + 4))
                    + Math.abs(initial.y(first + 4) - later.y(current + 4))
                    + Math.abs(initial.z(first + 4) - later.z(current + 4)) > 1e-3);
        }
    }

    private static double distance(ArcBuffer arcs, int node) {
        return Math.hypot(Math.hypot(arcs.x(node), arcs.y(node)), arcs.z(node));
    }

    @Test
    void electricOrbDatapackAndAllFourVdfAssetsLoadAndExtract3dGeometry() throws Exception {
        String skillJson = readUtf8("/data/runrender/skills/electric_orb.json");
        SkillSpec spec = SkillJsonReader.parseSkill(skillJson, "runrender:electric_orb");
        var motion = assertInstanceOf(dev.runrender.engine.model.SkillMotionSpec.TerrainFollow.class, spec.entryStage().motion());
        assertFalse(spec.charge().requiresHold());
        assertEquals(0.5, motion.hitRadius(), 1.0e-9);
        assertEquals(0.25, motion.speedPerTick(), 1.0e-9);
        assertEquals(100, spec.entryStage().cadence().durationTicks());
        assertEquals(2.5, spec.entryStage().detector().radius(), 1.0e-9);
        assertEquals(2.0, spec.entryStage().detector().chain().range(), 1.0e-9);
        assertEquals(0.5, spec.entryStage().detector().chain().damageMultiplier(), 1.0e-9);

        CameraRenderState cam = new CameraRenderState();
        cam.pos = new Vec3(0, 1.5, -6);
        cam.orientation = new Quaternionf();

        for (String name : ELECTRIC_ORB_VDFS) {
            SkillDefinition def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/" + name + ".vdf.json"));
            Map<String, Double> params = name.contains("arc") ? Map.of("reach", 3.5) : Map.of();
            VfxPlayback playback = new VfxPlayback(
                    1L, Identifier.parse("runrender:" + name), def, null, false,
                    -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0.0f, 0.0f), params);
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(playback.tick(null), "Expected active playback at tick " + tick + " for " + name);
            }
            VfxGeometry extracted = playback.extract(cam, 1.0f);
            assertNotNull(extracted);
            int total = extracted.meshQuads + extracted.arcQuads + extracted.ribbonQuads + extracted.beamQuads;
            assertTrue(total > 0 && extracted.count() > 0, "Expected 3D geometry for " + name + ", got " + total);
            assertTrue(extracted.arcQuads > 0, "Expected crackling lightning arcs for " + name);
            assertEquals(0, extracted.ribbonQuads, "Electric Orb VFX should not emit wake ribbons: " + name);
            assertEquals(0, extracted.billboards, "Electric Orb VFX should avoid billboard abuse: " + name);
            if (name.equals("electric_orb")) {
                assertTrue(extracted.arcQuads < 650, "Flight arcs exceeded their geometry budget");
            } else if (name.equals("electric_orb_pulse")) {
                assertTrue(extracted.radialQuads > 0, "Pulse should expose its radius with a ring");
                assertEquals(0, extracted.meshQuads, "Pulse must not leave a second sphere behind");
            }
        }
    }

    private static String readUtf8(String resourcePath) throws IOException {
        try (InputStream stream = ElectricOrbVdfTest.class.getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing classpath resource " + resourcePath);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
