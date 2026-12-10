package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SundialTideVdfTest {
    private static final String VDF = "/assets/runrender/vdf/";

    @Test
    void worldSpaceDialTracksServerRadiusFadesOnExpiryAndClosesOnRecast() throws IOException {
        SkillDefinition dial = VdfJsonReader.load(resource(VDF + "sundial_tide.vdf.json"));
        for (var phase : dial.phases().values()) {
            for (var element : phase.elements()) assertInstanceOf(VisualSpec.Mesh.class, element.visual());
        }
        var s = SkillSession.create(dial);
        s.setParam("radius", 7.0);
        s.start();
        advance(s, .05);
        double opening = scale(s, "hour_markers");
        advance(s, .35);
        assertEquals(7.0, scale(s, "hour_markers"), .01);
        assertTrue(opening < 4.0);
        assertTrue(s.signal("recast"));
        advance(s, .05);
        assertEquals("sunset", s.currentPhaseId());
        double wide = scale(s, "gather_hours");
        advance(s, .23);
        assertTrue(scale(s, "gather_hours") < wide * .4);

        s.start();
        advance(s, 3.85);
        var fb = s.currentSnapshot().elements();
        assertTrue(fb.a(index(s, "hour_markers")) < .15f);
        advance(s, .15);
        assertEquals(SkillSession.State.COMPLETED, s.state());
    }

    @Test
    void optionalSkillBindsDialAndPulseWithoutChangingItsParentsCadenceOrCost() throws IOException {
        String parent = "runrender:chrono_zone";
        String sample = "runrender:sundial_tide";
        String childJson = Files.readString(Path.of("docs/examples/astra-showcase/data/runrender/skills/sundial_tide.json"));
        var catalog = SkillPreprocessor.compileCatalog(Map.of(parent, resource("/data/runrender/skills/chrono_zone.json"),
                sample, childJson));
        assertFalse(catalog.hasErrors(), () -> catalog.diagnostics().toString());
        var base = catalog.compiledSkills().get(parent).spec();
        var skill = catalog.compiledSkills().get(sample).spec();
        assertEquals(sample, skill.vfx().asset());
        assertEquals(base.entryStage().cadence(), skill.entryStage().cadence());
        assertEquals(base.entryStage().detector(), skill.entryStage().detector());
        assertEquals(base.energyCost(), skill.energyCost());
        assertEquals("runrender:sundial_tide_pulse", skill.entryStage().effects().pulseVfxAsset());
        var pulse = SkillSession.create(VdfJsonReader.load(resource(VDF + "sundial_tide_pulse.vdf.json")));
        pulse.setParam("diameter", 14);
        pulse.start();
        advance(pulse, .045);
        double edge = scale(pulse, "inward_tide");
        assertTrue(edge > 6 && edge <= 7);
        advance(pulse, .29);
        assertTrue(scale(pulse, "inward_tide") < edge * .4);
    }

    @Test
    void customSolidsLoadAsSmallBoundedTriangleMeshes() throws IOException {
        ObjMesh rim = ObjMesh.parse(resource("/assets/runrender/models/vfx/sundial_hours.obj"), null, false);
        ObjMesh hand = ObjMesh.parse(resource("/assets/runrender/models/vfx/sundial_gnomon.obj"), null, false);
        assertEquals(192, rim.triangleCount()); // twelve closed, roofed hour markers
        assertEquals(8, hand.triangleCount());
        assertTrue(rim.gpuVertexCount() > 0 && hand.gpuVertexCount() > 0);
        float[] xyz = rim.triPositions();
        for (int i = 0; i < xyz.length; i += 3) {
            assertTrue(Math.hypot(xyz[i], xyz[i + 2]) <= 1.0001);
            assertTrue(xyz[i + 1] >= 0 && xyz[i + 1] <= 0.5);
        }
    }

    private static int index(SkillSession session, String id) {
        var f = session.currentSnapshot().elements();
        for (int i = 0; i < f.count(); i++) if (f.active(i) && id.equals(f.id(i))) return i;
        throw new AssertionError("Missing active mesh " + id + " at " + session.phaseTime());
    }

    private static double scale(SkillSession s, String id) {
        return s.currentSnapshot().elements().scaleX(index(s, id));
    }

    private static void advance(SkillSession s, double seconds) {
        int steps = Math.max(1, (int) Math.ceil(seconds * 120));
        for (int n = 0; n < steps; n++) s.tick(seconds / steps);
    }

    private static String resource(String path) throws IOException {
        try (var stream = SundialTideVdfTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
