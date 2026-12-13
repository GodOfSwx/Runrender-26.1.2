package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
