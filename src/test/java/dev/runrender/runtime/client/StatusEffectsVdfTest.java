package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.model.SkillDefinition;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StatusEffectsVdfTest {
    @AfterEach
    void tearDown() {
        ObjMeshCache.clear();
    }

    @Test
    void electricOrbMarkAndPrismJavelinDetonationAndStatusVdfsLoadCleanly() throws Exception {
        SkillSpec orb = SkillJsonReader.parseSkill(
                readUtf8("/data/runrender/skills/electric_orb.json"), "runrender:electric_orb");
        assertEquals(2, orb.statuses().onHit().size());
        assertEquals("runrender:electrified", orb.statuses().onHit().get(0).id());
        assertEquals(StatusSpec.EffectKind.MARK, orb.statuses().onHit().get(0).kind());

        SkillSpec prism = SkillJsonReader.parseSkill(
                readUtf8("/data/runrender/skills/prism_javelin.json"), "runrender:prism_javelin");
        assertEquals(1, prism.statuses().detonateMarks().size());
        assertEquals("runrender:electrified", prism.statuses().detonateMarks().getFirst().markId());

        CameraRenderState cam = new CameraRenderState();
        cam.pos = new Vec3(0, 1.5, -5);
        cam.orientation = new Quaternionf();

        for (String name : List.of("status_electrified", "mark_detonate")) {
            SkillDefinition def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/" + name + ".vdf.json"));
            VfxPlayback playback = new VfxPlayback(
                    1L, Identifier.parse("runrender:" + name), def, null, false,
                    -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0.0f, 0.0f), Map.of());
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(playback.tick(null), "Expected active playback at tick " + tick + " for " + name);
            }
            VfxGeometry extracted = playback.extract(cam, 1.0f);
            assertNotNull(extracted);
            assertTrue(extracted.count() > 0 && extracted.arcQuads > 0, "Expected 3D arcs for " + name);
            assertEquals(0, extracted.billboards, "Avoid billboard abuse: " + name);
        }
    }

    private static String readUtf8(String resourcePath) throws Exception {
        try (InputStream stream = StatusEffectsVdfTest.class.getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing classpath resource " + resourcePath);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
