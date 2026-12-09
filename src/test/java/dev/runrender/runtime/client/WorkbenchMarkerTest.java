package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchMarkerTest {
    @Test
    void idleMarkerAnchorMatchesFixedAndFollowPlacementWithOffsets() {
        assertFalse(ClientVfxManager.isMarkerEnabled(), "Workbench axis marker should be hidden by default");
        assertEquals(0.0, ClientVfxManager.wbOffZ(), 1e-9);

        var feet = new Vec3(10.0, 64.0, -5.0);
        var eyes = new Vec3(10.0, 65.62, -5.0);
        var fixed = ClientVfxManager.playerMarkerAnchor(feet, eyes, 0, 0, false, false);
        assertPosition(9.2, 65.97, -5.0 + 8.2 - 0.25, fixed.position(0.8, 0.35, -0.25));

        var followBody = ClientVfxManager.playerMarkerAnchor(feet, eyes, 90, 0, true, false);
        assertPosition(7, 66, -6, followBody.position(1, 2, 3));

        var followEyes = ClientVfxManager.playerMarkerAnchor(feet, eyes, -90, 0, true, true);
        assertPosition(12, 65.62, -4, followEyes.position(1, 0, 2));
    }

    @Test
    void fixedMarkerStaysAtPlacementWhenPlaybackHandsOffToImpact() {
        var definition = VdfJsonReader.load("""
                {"vdf_version": 2, "id": "test:marker", "initial_phase": "flight", "phases": {
                    "flight": {"duration": 0.10, "elements": [{"id": "orb", "duration": 0.10,
                        "path": {"kind": "LINEAR", "to": [0, 0, 8]}, "billboard": {}}],
                        "next": {"on": "COMPLETE", "to": "impact", "anchor": "orb"}},
                    "impact": {"duration": 0.25, "elements": [{"id": "burst", "billboard": {}}]}
                }}
                """);
        var spawn = new Vec3(1, 60, -3);
        var playback = new VfxPlayback(1, Identifier.parse("test:marker"), definition, null, false,
                -1, false, spawn, VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        playback.setPositionOffset(0.8, 0.35, -0.25);
        var marker = playback.editingAnchor().position(0.8, 0.35, -0.25);
        playback.tick(null);
        playback.tick(null);
        assertEquals("impact", playback.currentPhase());
        assertEquals(8, playback.worldAnchorPosition().z - marker.z, 1e-6);
        assertEquals(marker, playback.editingAnchor().position(0.8, 0.35, -0.25));
        playback.seekTo(0);
        assertEquals(marker, playback.editingAnchor().position(0.8, 0.35, -0.25));
    }

    @Test
    void worldAxisMarkerPopulatesMarkerGeometryWithoutAddingVfxQuads() {
        var cam = new CameraRenderState();
        cam.pos = new Vec3(0.0, 64.0, 0.0);
        var geometry = new VfxGeometry(0L);
        geometry.begin(cam);
        var anchor = ClientVfxManager.playerMarkerAnchor(cam.pos, new Vec3(0, 65.62, 0), -90, 0, false, false);
        anchor.appendMarker(geometry, 0, 0, 0, 45);
        assertEquals(0, geometry.count());
        assertTrue(geometry.hasGeometry());

        geometry.begin(cam);
        assertFalse(geometry.hasGeometry());
    }

    @Test
    void logoutClearsCachedObjAndGpuMeshesCleanly() {
        ObjMeshCache.clear();
        assertEquals(0, ObjMeshCache.cachedMeshCountForTest());
        ObjMesh mesh = ObjMeshCache.resolve(null, Identifier.parse("runrender:procedural/cube"), false);
        assertTrue(mesh.quadCount() > 0);
        assertEquals(1, ObjMeshCache.cachedMeshCountForTest());

        ClientVfxManager.logout(null);
        assertEquals(0, ObjMeshCache.cachedMeshCountForTest());
    }

    private static void assertPosition(double x, double y, double z, Vec3 point) {
        assertEquals(x, point.x, 1e-6);
        assertEquals(y, point.y, 1e-6);
        assertEquals(z, point.z, 1e-6);
    }
}
