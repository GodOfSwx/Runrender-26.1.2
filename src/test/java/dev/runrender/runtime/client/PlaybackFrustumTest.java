package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.Curve;
import dev.runrender.presentation.RenderSnapshot;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PlaybackFrustumTest {
    private static CameraRenderState camera() {
        var camera = new CameraRenderState();
        camera.initialized = true;
        camera.projectionMatrix.setPerspective((float) Math.toRadians(70), 16f / 9, 0.05f, 256);
        return camera;
    }

    private static VfxPlayback plane(int entity, Vec3 pos, double width) {
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:plane","phases":{"show":{"duration":5,"elements":[
                  {"id":"face","duration":5,"plane":{"width":%s,"height":1}}]}}}
                """.formatted(width));
        var pb = new VfxPlayback(1, Identifier.parse(def.id()), def, null, false, entity, false, pos,
                VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        pb.tick(null);
        return pb;
    }

    @Test
    void cameraTurnRestoresTheCurrentTickWithoutSpendingOffscreenBudget() {
        var camera = camera();
        camera.pos = new Vec3(29_000_000, 64, -29_000_000);
        var pb = plane(-1, camera.pos.add(0, 0, 34), 1);
        var active = Map.of(1L, pb);
        var output = new ArrayList<VfxGeometry>();
        var frame = new VfxFrameBudget();
        assertEquals(0, ClientVfxManager.extractPlaybacks(active, Map.of(), camera, .5f, output, frame));
        assertTrue(output.isEmpty());
        assertEquals(0, pb.geometry().batchVertexCount());
        double before = pb.effectTime();
        assertTrue(pb.tick(null));
        assertTrue(pb.effectTime() > before);
        camera.viewRotationMatrix.rotationY((float) Math.PI);
        assertEquals(1, ClientVfxManager.extractPlaybacks(active, Map.of(), camera, .5f, output, frame));
        assertEquals(4, output.getFirst().batchVertexCount());
    }

    @Test
    void uncertainPosesAndGeometryCrossingTheEdgeStayVisible() {
        var camera = camera();
        var frustum = new PlaybackFrustum();
        var offscreen = new Vec3(56, 0, -20);
        var small = plane(-1, offscreen, 1);
        assertTrue(small.inView(frustum));
        frustum.prepare(camera);
        assertFalse(small.inView(frustum));
        assertTrue(plane(-1, offscreen, 100).inView(frustum));
        assertTrue(plane(7, offscreen, 1).inView(frustum));
        camera.isPanoramicMode = true;
        frustum.prepare(camera);
        assertTrue(small.inView(frustum));
    }

    @Test
    void trailInOnlyOneIntermediateSamplePreventsRejection() throws ReflectiveOperationException {
        var frustum = new PlaybackFrustum();
        frustum.prepare(camera());
        var pb = plane(-1, new Vec3(0, 0, 34), 1);
        var field = VfxPlayback.class.getDeclaredField("subSnapshots");
        field.setAccessible(true);
        var trails = ((RenderSnapshot[]) field.get(pb))[2].trails();
        int strip = trails.beginStrip(0, 1, 1, false, null);
        trails.appendPoint(strip, 0, 0, 34, .1f, 1, 1, 1, 1);
        trails.appendPoint(strip, 0, 0, -10, .1f, 1, 1, 1, 1);
        assertTrue(pb.inView(frustum));
        pb.tick(null);
        assertFalse(pb.inView(frustum));
    }

    @Test
    void exactMeshPathCanEnterViewBetweenOffscreenSubstepEndpoints() {
        var camera = camera();
        camera.pos = Vec3.ZERO;
        var frustum = new PlaybackFrustum();
        frustum.prepare(camera);
        var exact = curvedMesh(true);
        var chord = curvedMesh(false);

        // Both paths have the same tick samples. Only the exact curve puts the cube
        // in front of the camera between samples; the legacy mesh stays behind it.
        assertFalse(chord.inView(frustum));
        assertTrue(exact.inView(frustum));
        var geometry = exact.extract(camera, 1f / 12, true);
        assertEquals(1, geometry.gpuMeshDrawCount());
        assertEquals(-5, geometry.gpuMeshDraw(0).relZ, 1e-6);

        // Do not bypass culling after the old samples have rolled out of the tick window.
        assertTrue(exact.tick(null));
        assertTrue(exact.tick(null));
        assertFalse(exact.inView(frustum));
    }

    private static VfxPlayback curvedMesh(boolean exact) {
        String segment = """
                {"p0":[0,0,0],"p1":[0,0,-20],"p2":[0,0,-20],"p3":[0,0,0]}""";
        var def = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:curve","phases":{"show":{"duration":2,"elements":[
                  {"id":"cube","duration":0.05,"path":{"kind":"BEZIER","parameterization":"PARAMETRIC",
                   "segments":[%s]},"mesh":{"shape":"CUBE","followPathBetweenTicks":%s}}]}}}
                """.formatted(String.join(",", java.util.Collections.nCopies(6, segment)), exact));
        var pb = new VfxPlayback(1, Identifier.parse(def.id()), def, null, false, -1, false,
                new Vec3(0, 0, 10), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        pb.tick(null);
        return pb;
    }

    @Test
    void meshPivotAndVolumePeaksContributeToBounds() {
        var mesh = ObjMesh.parse("v 3 4 0\nv 0 1 0\nv 1 0 0\nv 900 0 0\nf 1 2 3\n", "", false);
        assertEquals(5.0, mesh.boundingRadius());
        assertEquals(8.0, new Curve(new double[]{0, .45, 1}, new double[]{1, 8, 1}).maximum());
    }
}
