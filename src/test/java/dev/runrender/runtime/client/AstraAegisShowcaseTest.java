package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.engine.rules.DamageImmunityTracker;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameBuffer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AstraAegisShowcaseTest {
    private static final String ASSET_ROOT = "/assets/runrender/";
    private static final String OBJ = "models/vfx/astra_aegis_plate.obj";
    private static final String SKILL = "runrender:astra_aegis";

    @Test void realCastWindowDispatchesASeparateCounterAssetOnlyOnBlock() throws IOException {
        assertNull(getClass().getResource("/data/runrender/skills/astra_aegis.json"), "The example must remain opt-in");
        Path path = resolveRepoFile("docs/examples/astra-showcase/data/runrender/skills/astra_aegis.json");
        var bundle = SkillPreprocessor.compileCatalog(Map.of(SKILL, Files.readString(path)));
        assertFalse(bundle.hasErrors(), () -> bundle.diagnostics().toString());
        var skill = bundle.compiledSkills().get(SKILL).spec();
        assertEquals(asset("astra_aegis_guard").id(), skill.vfx().asset());
        assertNull(skill.damageImmunity().onIncomingHit(), "The demo must not add global passive shields");
        var tracker = new DamageImmunityTracker();
        var player = new UUID(1, 2);
        tracker.onCast(player, skill.damageImmunity().onCast(), 100, skill.targetFilter(), SKILL);
        var outcome = tracker.tryBlockWindow(player, 104, "example", 3, String::equals, null);
        assertTrue(outcome.blocked());
        assertEquals(asset("astra_aegis_counter").id(), outcome.reaction().blockVfxAsset());
        assertFalse(tracker.tryBlockWindow(player, 105, "example", 3, String::equals, null).blocked());
        tracker.onCast(player, skill.damageImmunity().onCast(), 200);
        assertFalse(tracker.withinWindow(player, 224, "example", String::equals));
    }

    @Test void crestIsAnOriginalSolidMeshAndBothClipsFinishWithoutServerSignals() throws IOException {
        var mesh = ObjMesh.parse(read(ASSET_ROOT + OBJ), null, false);
        assertEquals(36, mesh.triangleCount(), "Bound the reusable plate mesh cost");
        assertTrue(mesh.gpuVertexCount() > 0);
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int i = 2; i < mesh.triPositions().length; i += 3) {
            minZ = Math.min(minZ, mesh.triPositions()[i]);
            maxZ = Math.max(maxZ, mesh.triPositions()[i]);
        }
        assertTrue(maxZ - minZ > 0.20f, "The shield has a back, bevel, and raised central ridge");
        for (String name : new String[]{"astra_aegis_guard", "astra_aegis_counter"}) {
            var def = asset(name);
            var phase = def.phase(def.initialPhase());
            assertEquals(5, phase.elements().size(), "Four compass plates and one circumferential band");
            assertTrue(phase.transitions().isEmpty(), "DamageImmunityService starts the block cue; it does not send a parry signal");
            assertTrue(phase.effectiveDuration() < 1.2);
            long plateCount = phase.elements().stream().filter(el ->
                    el.visual() instanceof VisualSpec.Mesh m && m.resource().equals("runrender:" + OBJ)).count();
            assertEquals(4L, plateCount);
            assertTrue(phase.elements().stream().allMatch(el -> el.visual() instanceof VisualSpec.Mesh && el.emitter() == null));
            var session = SkillSession.create(def);
            session.start();
            for (int i = 0; i < 18; i++) session.tick(1.0 / 120);
            FrameBuffer frame = session.currentSnapshot().elements();
            for (int i = 0; i < 5; i++) {
                assertTrue(frame.active(i));
                assertTrue(frame.a(i) > 0.05f && Double.isFinite(frame.scaleX(i)));
            }
            // Cast and counter both have a fixed TTL. No hit signal is necessary to complete either effect.
            for (int i = 0; i < 133; i++) session.tick(1.0 / 120);
            assertEquals(SkillSession.State.COMPLETED, session.state());
        }
    }

    private static SkillDefinition asset(String name) throws IOException {
        return VdfJsonReader.load(read(ASSET_ROOT + "vdf/" + name + ".vdf.json"));
    }

    private static Path resolveRepoFile(String relative) {
        Path direct = Path.of(relative);
        if (Files.exists(direct)) return direct;
        Path parent = Path.of("../..").resolve(relative);
        if (Files.exists(parent)) return parent;
        return direct;
    }

    private static String read(String file) throws IOException {
        try (var in = AstraAegisShowcaseTest.class.getResourceAsStream(file)) {
            assertNotNull(in, file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
