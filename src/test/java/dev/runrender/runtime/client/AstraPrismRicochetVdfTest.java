package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.FrameBuffer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class AstraPrismRicochetVdfTest {
    private static final String NAME = "astra_prism_ricochet";

    @Test
    void releaseAndHitWorkAtTheDeclaredFlightSpeed() throws IOException {
        var def = VdfJsonReader.load(resource("vdf/" + NAME + ".vdf.json"));
        assertEquals("runrender:" + NAME, def.id());
        var session = SkillSession.create(def);
        session.start();
        advance(session, 30);
        assertEquals("charge", session.currentPhaseId());
        assertTrue(session.signal(SignalPayload.of("release")));
        advance(session, 60);
        assertEquals("flight", session.currentPhaseId());
        var frame = session.currentSnapshot().elements();
        int seed = slot(frame, "spinning_seed");
        assertEquals(0.0, frame.x(seed), 1e-6);
        assertEquals(0.0, frame.y(seed), 1e-6);
        assertEquals(6.5, frame.z(seed), 1e-6, "0.65 blocks/tick for half a second, along local +Z");
        assertTrue(session.signal(SignalPayload.of("hit")));
        advance(session, 4);
        assertEquals("bloom", session.currentPhaseId());
        assertTrue(session.currentSnapshot().particles().count() <= 8);
    }

    @Test
    void bodyUsesACompactColouredSolidInsteadOfACameraPlane() throws IOException {
        var mesh = ObjMesh.parse(resource("models/vfx/" + NAME + ".obj"), null, false);
        assertTrue(mesh.triangleCount() >= 24 && mesh.triangleCount() <= 256);
        for (float v : mesh.triPositions()) assertTrue(Float.isFinite(v));
        boolean coloured = false;
        float[] colors = mesh.triColors();
        for (int i = 0; i + 2 < colors.length; i += 3) {
            if (Math.abs(colors[i] - colors[i + 2]) > 0.2) coloured = true;
        }
        assertTrue(coloured, "Vertex colours distinguish the copper ribs and the amber core");
    }

    private static void advance(SkillSession session, int steps) {
        for (int i = 0; i < steps; i++) session.tick(1.0 / 120.0);
    }

    private static int slot(FrameBuffer frame, String id) {
        for (int i = 0; i < frame.count(); i++) if (id.equals(frame.id(i))) return i;
        throw new AssertionError("No visible " + id);
    }

    private static String resource(String path) throws IOException {
        try (var in = AstraPrismRicochetVdfTest.class.getResourceAsStream("/assets/runrender/" + path)) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
