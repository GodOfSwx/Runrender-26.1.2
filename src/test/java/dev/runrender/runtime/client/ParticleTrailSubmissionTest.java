package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleTrailSubmissionTest {
    @Test
    void onlyDistantOptInExtractionEmitsFewerGlowVertices() {
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:lod","phases":{"show":{"duration":2,"elements":[
                  {"id":"p","duration":2,"material":{"blend":"ADDITIVE"},
                   "emit":{"burst":1,"motion":{"vel":[6,0,0]},
                     "particle":{"lifetime":2,"capacity":32,
                       "trail":{"maxPoints":18,"spacing":0.04,"lifetime":1,"widthOverLife":[[0,0.04],[1,0.04]]}}}}
                ]}}}
                """);
        var playback = new VfxPlayback(1, Identifier.parse(definition.id()), definition, null, false, -1,
                false, new Vec3(0, 0, -34), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        for (int i = 0; i < 8; i++) playback.tick(null);
        var camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        camera.projectionMatrix = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9, .05f, 100f);
        boolean previous = VfxPerfMonitor.isTrailLodEnabled();
        try {
            assertTrue(VfxPerfMonitor.setTrailLodEnabled(false));
            var full = playback.extract(camera, .5f, false);
            int vertices = full.batchVertexCount();
            int quads = full.particleTrailQuads;
            assertTrue(quads > 0);
            assertTrue(VfxPerfMonitor.setTrailLodEnabled(true));
            var thin = playback.extract(camera, .5f, false);
            int saved = quads - thin.particleTrailQuads;
            assertTrue(saved > 0);
            assertEquals(0, saved % 6);
            assertEquals(vertices - saved * 4, thin.batchVertexCount());
            camera.pos = new Vec3(0, 0, -25.8);
            assertEquals(vertices, playback.extract(camera, .5f, false).batchVertexCount());
            camera.pos = Vec3.ZERO;
            camera.projectionMatrix = null;
            assertEquals(vertices, playback.extract(camera, .5f, false).batchVertexCount());
        } finally {
            VfxPerfMonitor.setTrailLodEnabled(previous);
        }
    }
}
