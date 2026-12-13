package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PlaybackSnapshotTest {
    private static final String SIMPLE = """
            {"vdf_version":2,"id":"test:buffers","phases":{
              "start":{"duration":1,"elements":[{"id":"panel","plane":{"width":1,"height":1}}]}}}
            """;
    private static final String MIXED = """
            {"vdf_version":2,"id":"test:buffers","initial_phase":"start","phases":{
              "start":{"duration":0.1,"elements":[{"id":"panel","plane":{"width":1,"height":1}}],
                "transitions":[{"on":"COMPLETE","to":"burst"}]},
              "burst":{"duration":0.4,"elements":[
                {"id":"spark","duration":0.4,"arc":{"arcCount":12,"segments":8,"forkChance":0}},
                {"id":"stream","duration":0.4,"path":{"kind":"LINEAR","from":[0,0,1],"to":[1,0,2]},
                 "ribbon":{"maxPoints":48,"spacing":0.01,"lifetime":0.4},
                 "emit":{"burst":24,"motion":{"shape":"POINT","vel":[0,2,0]},
                         "particle":{"capacity":32,"lifetime":0.8,"trail":{"spacing":0.01,"maxPoints":12}}}}
              ]}}}
            """;

    private static VfxPlayback playback(String json) {
        var def = VdfJsonReader.load(json);
        return new VfxPlayback(1, Identifier.parse(def.id()), def, null, false, -1, false,
                Vec3.ZERO, VfxPlayback.Placement.horizontal(0), Map.of());
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static List<RenderSnapshot> snapshots(VfxPlayback playback) throws ReflectiveOperationException {
        var session = (SkillSession) field(playback, "session");
        var snapshots = new ArrayList<>(List.of(session.previousSnapshot(), session.currentSnapshot(),
                (RenderSnapshot) field(playback, "interp")));
        snapshots.addAll(List.of((RenderSnapshot[]) field(playback, "subSnapshots")));
        assertEquals(VfxPlayback.SUBSTEPS_PER_TICK + 4, snapshots.stream().distinct().count());
        return snapshots;
    }

    // The x columns track each channel's actual backing capacity, not the current live count.
    private static void assertStorage(VfxPlayback playback, RenderSnapshot expected) throws ReflectiveOperationException {
        for (var snap : snapshots(playback)) {
            assertEquals(capacity(expected.particles()), capacity(snap.particles()), "particles");
            assertEquals(capacity(expected.trails()), capacity(snap.trails()), "trails");
            assertEquals(capacity(expected.ribbons()), capacity(snap.ribbons()), "ribbons");
            assertEquals(capacity(expected.arcs()), capacity(snap.arcs()), "arcs");
        }
    }

    private static int capacity(Object buffer) throws ReflectiveOperationException {
        return ((double[]) field(buffer, "x")).length;
    }

    private static VfxGeometry extract(VfxPlayback playback) {
        var camera = new CameraRenderState();
        camera.pos = new Vec3(0, 0, -4);
        camera.orientation = new Quaternionf();
        return playback.extract(camera, 0.75f, false);
    }

    @Test
    void capturedTickReusesItsLastSampleAsTheNextBaselineAcrossGrowthAndDrain() throws ReflectiveOperationException {
        // Enough moving trails to grow the final sample before the starting sample.
        var mixed = playback(MIXED.replace("\"burst\":24", "\"burst\":96")
                .replace("\"capacity\":32", "\"capacity\":96"));
        var frames = (RenderSnapshot[]) field(mixed, "subSnapshots");
        int end = VfxPlayback.SUBSTEPS_PER_TICK;
        boolean differentSizes = false;
        for (int tick = 0; tick < 11; tick++) {
            var last = frames[end];
            var scratch = frames[0];
            differentSizes |= capacity(last.trails()) > capacity(scratch.trails());
            int points = last.trails().pointCount();
            double time = last.elements().effectTime();
            assertTrue(mixed.tick(null));
            assertSame(last, frames[0], "Do not recopy the entire prior endpoint");
            assertSame(scratch, frames[end]);
            assertEquals(points, frames[0].trails().pointCount());
            assertEquals(time, frames[0].elements().effectTime());
            assertEquals(mixed.effectTime(), frames[end].elements().effectTime());
            snapshots(mixed); // All seven samples, both core snapshots and interpolation stay distinct.
        }
        assertTrue(differentSizes);
        assertTrue(extract(mixed).particleTrailQuads > 0);

        mixed.seekTo(.25);
        mixed.setPaused(true);
        var endpoint = frames[end];
        assertTrue(mixed.tick(null));
        assertSame(endpoint, frames[end]);
        mixed.stepOneTick();
        assertSame(endpoint, frames[0]);
        assertEquals(.25, frames[0].elements().effectTime(), 1e-9);
        assertEquals(.30, frames[end].elements().effectTime(), 1e-9);
        assertTrue(extract(mixed).particleTrailQuads > 0);
    }

    @Test
    void unusedChannelsStaySmallThroughTickSeekAndExtraction() throws ReflectiveOperationException {
        var simple = playback(SIMPLE);
        var minimal = new RenderSnapshot(8, 0, 0, 0, 0, 0, 4, 0, 0);
        assertStorage(simple, minimal);
        simple.tick(null);
        simple.seekTo(0.5);
        assertEquals(1, extract(simple).planeQuads);
        assertStorage(simple, minimal);

        var particles = playback("""
                {"vdf_version":2,"id":"test:particles","phases":{"start":{"duration":1,"elements":[
                  {"id":"dust","emit":{"burst":24,"particle":{"lifetime":1,"capacity":32}}}]}}}
                """);
        assertTrue(particles.tick(null));
        assertEquals(24, extract(particles).particles);
        assertStorage(particles, new RenderSnapshot(8, 128, 0, 0, 0, 0, 4, 0, 0));
    }

    @Test
    void reloadSizesForLaterPhasesBeforeTransitionAndPreservesDrainingTrails() throws ReflectiveOperationException {
        var simple = playback(SIMPLE);
        assertTrue(simple.tick(null));
        var mixed = simple.reloadedPreview(VdfJsonReader.load(MIXED));
        assertNotNull(mixed);
        assertEquals("start", mixed.currentPhase());
        assertStorage(mixed, RenderSnapshot.createDefault());
        var light = mixed.reloadedPreview(VdfJsonReader.load(SIMPLE));
        assertNotNull(light);
        assertStorage(light, new RenderSnapshot(8, 0, 0, 0, 0, 0, 4, 0, 0));
        for (int i = 0; i < 4; i++) assertTrue(mixed.tick(null));
        assertEquals("burst", mixed.currentPhase());
        var live = extract(mixed);
        assertEquals(24, live.particles);
        assertTrue(live.particleTrailQuads > 0 && live.ribbonQuads > 0 && live.arcQuads > 0);

        // A smaller initial allocation is not a limit for external snapshot copies.
        var source = (RenderSnapshot) field(mixed, "interp");
        var copy = (RenderSnapshot) field(light, "interp");
        assertTrue(source.trails().pointCount() > capacity(copy.trails()));
        copy.copyFrom(source);
        assertEquals(source.particles().count(), copy.particles().count());
        assertEquals(source.trails().pointCount(), copy.trails().pointCount());
        assertEquals(source.ribbons().pointCount(), copy.ribbons().pointCount());
        assertEquals(source.arcs().totalNodeCount(), copy.arcs().totalNodeCount());

        for (int i = 0; i < 6; i++) assertTrue(mixed.tick(null));
        var draining = extract(mixed);
        assertTrue(draining.particleTrailQuads > 0 && draining.ribbonQuads > 0);
        assertEquals(0, draining.arcQuads);
    }
}
