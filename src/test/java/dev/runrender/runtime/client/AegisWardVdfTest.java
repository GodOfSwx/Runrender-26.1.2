package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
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

final class AegisWardVdfTest {
    @AfterEach
    void tearDown() {
        ObjMeshCache.clear();
    }

    @Test
    void aegisWardSkillAndParryVdfsLoadAndExtract3dGeometry() throws Exception {
        SkillSpec spec = SkillJsonReader.parseSkill(
                readUtf8("/data/runrender/skills/aegis_ward.json"), "runrender:aegis_ward");
        assertInstanceOf(dev.runrender.engine.model.SkillMotionSpec.CasterAttached.class, spec.entryStage().motion());
        assertEquals(dev.runrender.engine.model.DetectorSpec.Shape.CONE_SWEEP, spec.entryStage().detector().shape());
        assertNotNull(spec.damageImmunity().onCast());
        assertNotNull(spec.damageImmunity().onIncomingHit());
        assertEquals(1, spec.damageImmunity().onCast().maxHits());
        assertEquals(8.0, spec.damageImmunity().onCast().reaction().energyCost(), 1.0e-9);
        assertTrue(spec.damageImmunity().onCast().reaction().knockbackRadius() > 0.0);
        assertTrue(spec.damageImmunity().onIncomingHit().passiveAnywhere());
        assertEquals(1.5, spec.damageImmunity().onIncomingHit().reaction().energyPerDamage(), 1.0e-9);

        CameraRenderState cam = new CameraRenderState();
        cam.pos = new Vec3(0, 1.5, -6);
        cam.orientation = new Quaternionf();

        for (String name : List.of("aegis_ward", "aegis_parry")) {
            SkillDefinition def = VdfJsonReader.load(readUtf8("/assets/runrender/vdf/" + name + ".vdf.json"));
            VfxPlayback playback = new VfxPlayback(
                    1L, Identifier.parse("runrender:" + name), def, null, false,
                    -1, false, Vec3.ZERO, VfxPlayback.Placement.fromYawPitch(0.0f, 0.0f), Map.of());
            for (int tick = 0; tick < 3; tick++) {
                assertTrue(playback.tick(null), "Expected active playback at tick " + tick + " for " + name);
            }
            VfxGeometry extracted = playback.extract(cam, 1.0f);
            assertNotNull(extracted);
            assertTrue(extracted.count() > 0 && extracted.meshQuads > 0, "Expected 3D mesh geometry for " + name);
            assertEquals(0, extracted.billboards, "Avoid billboard abuse: " + name);
        }
    }

    private static String readUtf8(String resourcePath) throws Exception {
        try (InputStream stream = AegisWardVdfTest.class.getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing classpath resource " + resourcePath);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
