package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class WorkbenchTimelineTest {
    private static VfxPlayback preview(String phase) {
        var definition = VdfJsonReader.load("""
                {"id":"test:workbench_timeline","vdf_version":2,"initial_phase":"flight","phases":{
                  "flight":{"duration":0.6,"elements":[{"id":"bolt","duration":0.6,"billboard":{"width":1,"height":1}}],
                            "next":{"on":"COMPLETE","to":"impact"}},
                  "impact":{"duration":0.4,"elements":[{"id":"flash","duration":0.4,"billboard":{"width":1,"height":1}}]}}}
                """);
        return new VfxPlayback(1, Identifier.parse(definition.id()), definition, phase, false,
                -1, false, Vec3.ZERO, VfxPlayback.Placement.horizontal(0), Map.of());
    }

    @Test
    void fullScrubberCrossesPhaseBoundariesAndCanReopenACompletedPreview() {
        var playback = preview(null);
        playback.stepTicks(25);
        assertEquals(SkillSession.State.COMPLETED, playback.state());
        assertEquals(1.0, playback.timelineDuration(), 1e-9);
        assertEquals(1.0, playback.timelineTime(), 1e-9);
        playback.scrubTimeline(0.8);
        assertEquals("impact", playback.currentPhase());
        assertEquals(0.8, playback.timelineTime(), 1e-9);
        assertEquals(SkillSession.State.PAUSED, playback.state());
        playback.scrubTimeline(0.2);
        assertEquals("flight", playback.currentPhase());
        assertEquals(0.2, playback.timelineTime(), 1e-9);
        playback.scrubTimeline(1.0);
        assertEquals("impact", playback.currentPhase());
        assertEquals(1.0, playback.timelineTime(), 1e-8);
        assertEquals(SkillSession.State.PAUSED, playback.state());
    }

    @Test
    void isolatedPhaseStillUsesItsOwnDuration() {
        var playback = preview("impact");
        assertEquals(0.4, playback.timelineDuration(), 1e-9);
        playback.scrubTimeline(0.5);
        assertEquals("impact", playback.currentPhase());
        assertEquals(0.2, playback.timelineTime(), 1e-9);
    }

    @Test
    void coalescesLatestReleaseAndDoesNotPublishPartialReplay() {
        var playback = preview(null);
        playback.stepTicks(3);
        double before = playback.effectTime();
        var drag = playback.beginTimelineScrub();
        assertNotNull(drag);
        drag.request(.92);
        assertFalse(drag.advance(12, Long.MAX_VALUE), "bounded slice cannot finish a long seek");
        assertTrue(drag.pending());
        assertEquals(before, playback.effectTime(), "incomplete replay stays private");
        assertTrue(playback.isPaused(), "ordinary playback is paused while dragging");

        drag.request(.7);
        drag.release(.08); // prefix (30 ms) is behind the already staged 12 fixed steps
        assertTrue(drag.active());
        assertTrue(playback.isPaused(), "release cannot resume against an old preview");
        drain(drag);
        assertFalse(drag.active());
        assertEquals("flight", playback.currentPhase());
        assertEquals(.08, playback.timelineTime(), 1e-9);
        assertEquals(SkillSession.State.RUNNING, playback.state());
    }

    @Test
    void committedSnapshotsMatchSynchronousReplayAcrossRecordedSignalsAndParameters() throws ReflectiveOperationException {
        var async = routedPreview();
        var reference = routedPreview();
        var drag = async.beginTimelineScrub();
        assertNotNull(drag);
        double previousTime = async.effectTime();
        drag.request(.9);
        assertFalse(drag.advance(7, Long.MAX_VALUE));
        assertEquals(previousTime, async.effectTime());
        drag.request(1.0);
        reference.scrubTimeline(1.0);
        drain(drag);
        assertTrue(drag.active(), "still dragging");
        assertEquals(reference.state(), async.state());
        assertEquals(reference.effectTime(), async.effectTime());
        assertEquals(reference.phaseTime(), async.phaseTime());
        assertEquals(reference.currentPhase(), async.currentPhase());
        assertEquals(reference.sessionTickCount(), async.sessionTickCount());
        assertEquals(reference.paramValue("amp"), async.paramValue("amp"));
        assertSnapshotsMatch(reference, async);

        drag.release(0.0); // exercise the exact zero-time seek and preserve original paused state
        reference.scrubTimeline(0);
        drain(drag);
        assertEquals(reference.state(), async.state());
        assertEquals(reference.currentPhase(), async.currentPhase());
        assertEquals(reference.sessionTickCount(), async.sessionTickCount());
        assertEquals(reference.paramValue("amp"), async.paramValue("amp"));
    }

    @Test
    void restartCancelsPendingReplayAndCannotBeOverwrittenByAStaleRelease() {
        var playback = preview("impact");
        playback.stepTicks(2);
        var drag = playback.beginTimelineScrub();
        assertNotNull(drag);
        drag.request(1);
        assertFalse(drag.advance(3, Long.MAX_VALUE));
        playback.restart();
        assertFalse(drag.active());
        drag.release(.9);
        assertFalse(drag.advance(100, Long.MAX_VALUE));
        assertEquals(0, playback.effectTime());
        assertEquals("impact", playback.currentPhase());
        assertEquals(SkillSession.State.RUNNING, playback.state());
    }

    @Test
    void stagedAnchorHandoffStaysPrivateUntilTheSeekCommits() {
        var definition = VdfJsonReader.load("""
                {"id":"test:staged_handoff","vdf_version":2,"initial_phase":"flight","phases":{
                  "flight":{"duration":0.58,"elements":[{"id":"orb","duration":0.58,
                    "path":{"kind":"LINEAR","to":[0,0,8]},"plane":{}}],
                    "next":{"on":"COMPLETE","to":"impact","anchor":"orb"}},
                  "impact":{"duration":0.47,"elements":[{"id":"light","duration":0.47,"plane":{}}]}}}
                """);
        var origin = new Vec3(4, 2, -3);
        var playback = new VfxPlayback(1, Identifier.parse(definition.id()), definition, null, false,
                -1, false, origin, VfxPlayback.Placement.horizontal(0), Map.of());
        var drag = playback.beginTimelineScrub();
        assertNotNull(drag);
        drag.request(.8);
        assertFalse(drag.advance(80, Long.MAX_VALUE), "this slice crossed the handoff but not the target");
        assertEquals(origin, playback.worldAnchorPosition(), "handoff affects only the isolated staging space");
        assertEquals("flight", playback.currentPhase());

        drain(drag);
        assertEquals("impact", playback.currentPhase());
        assertTrue(playback.worldAnchorPosition().distanceTo(origin) > 7.9);
        drag.release(.1);
        drain(drag);
        assertEquals(origin, playback.worldAnchorPosition());
        assertEquals("flight", playback.currentPhase());
    }

    @Test
    void exactlyOneTickKeepsZeroPrefixSampling() {
        var async = preview(null);
        var reference = preview(null);
        var drag = async.beginTimelineScrub();
        assertNotNull(drag);
        drag.request(.05);
        drain(drag);
        reference.scrubTimeline(.05);
        assertEquals(reference.effectTime(), async.effectTime());
        assertEquals(reference.sessionTickCount(), async.sessionTickCount());
        drag.cancel();
    }

    private static VfxPlayback routedPreview() {
        var definition = VdfJsonReader.load("""
                {"id":"test:staged_timeline","vdf_version":2,"initial_phase":"flight","params":{"amp":1},"phases":{
                  "flight":{"duration":0.6,"elements":[{"id":"bolt","duration":0.6,"billboard":{"width":1,"height":1}}],
                            "transitions":[{"on":"SIGNAL","signal":"hit","to":"impact"}]},
                  "impact":{"duration":0.4,"elements":[{"id":"flash","duration":0.4,"billboard":{"width":1,"height":1},
                    "emit":{"burst":2,"motion":{"vel":[2,0,0]},"particle":{"lifetime":1,"capacity":32}}}]}}}
                """);
        var playback = new VfxPlayback(1, Identifier.parse(definition.id()), definition, null, false,
                -1, false, Vec3.ZERO, VfxPlayback.Placement.horizontal(0), Map.of());
        playback.stepTicks(3);
        playback.setParam("amp", 7);
        assertTrue(playback.signal("hit"));
        playback.setPaused(true);
        return playback;
    }

    private static void assertSnapshotsMatch(VfxPlayback expected, VfxPlayback actual) throws ReflectiveOperationException {
        var field = VfxPlayback.class.getDeclaredField("subSnapshots");
        field.setAccessible(true);
        var a = (RenderSnapshot[]) field.get(expected);
        var b = (RenderSnapshot[]) field.get(actual);
        int particles = 0;
        for (int step = 0; step < a.length; step++) {
            var ae = a[step].elements();
            var be = b[step].elements();
            assertEquals(ae.effectTime(), be.effectTime(), "same final-tick sample " + step);
            assertEquals(ae.phaseVisit(), be.phaseVisit());
            assertEquals(ae.count(), be.count());
            var ap = a[step].particles();
            var bp = b[step].particles();
            assertEquals(ap.count(), bp.count());
            particles += ap.count();
            for (int i = 0; i < ap.count(); i++) {
                assertEquals(ap.x(i), bp.x(i));
                assertEquals(ap.y(i), bp.y(i));
                assertEquals(ap.z(i), bp.z(i));
                assertEquals(ap.size(i), bp.size(i));
                assertEquals(ap.a(i), bp.a(i));
            }
        }
        assertTrue(particles > 0, "exercise live particle snapshots, not only the clock");
    }

    private static void drain(VfxPlayback.TimelineScrub drag) {
        for (int frame = 0; frame < 100 && drag.active() && drag.pending(); frame++) drag.advance(8, Long.MAX_VALUE);
        assertFalse(drag.active() && drag.pending(), "bounded slices eventually reach the target");
    }
}
