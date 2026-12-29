package dev.runrender.runtime.server;

import dev.runrender.runtime.network.SkillPosePayload;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SkillPoseWindupLifecycleTest {
    private final EngineServerState state = new EngineServerState();
    private final UUID caster = UUID.randomUUID();

    @Test
    void successfulWindupOnlyStopsEvenWhenInterruptionsWouldKeepThePose() {
        for (boolean cancelOnInterrupt : new boolean[]{true, false}) {
            var windup = windup();
            state.skillPoses.put(caster, new SkillPoseSync.PoseOwner(0, windup, cancelOnInterrupt, null));

            assertEquals(SkillPosePayload.stop(73), SkillPoseSync.finishWindupPose(state, windup, 73));
            assertFalse(state.skillPoses.containsKey(caster));
            assertNull(SkillPoseSync.finishWindupPose(state, windup, 73), "do not send STOP twice");
        }
    }

    @Test
    void staleWindupDoesNotStopAnOtherwiseIdenticalNewWindup() {
        var finished = windup();
        var next = windup();
        assertEquals(finished, next);
        var nextOwner = new SkillPoseSync.PoseOwner(0, next, true, null);
        state.skillPoses.put(caster, nextOwner);

        assertNull(SkillPoseSync.finishWindupPose(state, finished, 73));
        assertSame(nextOwner, state.skillPoses.get(caster));
    }

    @Test
    void activePlaybackDoesNotReceiveAnExtraStop() {
        var finished = windup();
        // An ordinary active PLAY clears the windup owner; a sustained PLAY has a new owner.
        assertNull(SkillPoseSync.finishWindupPose(state, finished, 73));
        var sustained = new SkillPoseSync.PoseOwner(17, null, true, "test:active");
        state.skillPoses.put(caster, sustained);

        assertNull(SkillPoseSync.finishWindupPose(state, finished, 73));
        assertSame(sustained, state.skillPoses.get(caster));
    }

    @Test
    void activeTransitionRequiresTheExactTaggedWindupAndRetainsLegacyPlayback() {
        var finished = windup();
        var stale = windup();
        state.skillPoses.put(caster, new SkillPoseSync.PoseOwner(0, finished, true, null, 27L));
        var active = SkillPosePayload.play(73, "test:active");
        var cue = SkillPoseSync.windupActivation(state, caster, 73, finished, active.clipId());
        assertEquals(new SkillPosePayload.Windup(73, caster, 27L, SkillPosePayload.Windup.Phase.ACTIVATE,
                active.clipId()), cue);
        assertSame(cue, SkillPoseSync.windupPlayback(cue, active, true));
        assertSame(active, SkillPoseSync.windupPlayback(cue, active, false));
        assertNull(SkillPoseSync.windupActivation(state, caster, 73, null, active.clipId()));
        assertNull(SkillPoseSync.windupActivation(state, caster, 73, stale, active.clipId()));

        var sustainWindup = new EngineServerState.PendingWindup(null, caster, null, 0, 1.0, 0.0,
                false, 0, 17, true, 12);
        var sustainOwner = new SkillPoseSync.PoseOwner(17, sustainWindup, true, null, 28L);
        state.skillPoses.put(caster, sustainOwner);
        assertEquals(28L, SkillPoseSync.windupActivation(state, caster, 73, sustainWindup, active.clipId()).token());
        assertNull(SkillPoseSync.finishWindupPose(state, sustainWindup, 73));
        assertSame(sustainOwner, state.skillPoses.get(caster));
        assertNull(SkillPoseSync.windupActivation(state, caster, 73, finished, active.clipId()));
    }

    private EngineServerState.PendingWindup windup() {
        return new EngineServerState.PendingWindup(null, caster, null, 0, 1.0, 0.0, false, 0, 0, true, 12);
    }
}
