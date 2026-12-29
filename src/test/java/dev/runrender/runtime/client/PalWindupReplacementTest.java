package dev.runrender.runtime.client;

import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.animation.AnimationData;
import com.zigythebird.playeranimcore.animation.ExtraAnimationData;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.CustomInstructionKeyframeData;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.ParticleKeyframeData;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.SoundKeyframeData;
import dev.runrender.runtime.network.SkillPosePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class PalWindupReplacementTest {
    private final PalAnimationBridge.SkillPoseController controller = new PalAnimationBridge.SkillPoseController(null);
    private final AnimationData frame = new AnimationData(0, 0, false);

    @Test
    void missingActiveStopsTheMatchingWindupEvenBeforeRendering() {
        for (var loop : new Animation.LoopType[]{Animation.LoopType.LOOP, Animation.LoopType.HOLD_ON_LAST_FRAME}) {
            var windup = clip(loop);
            for (boolean rendered : new boolean[]{false, true}) {
                controller.beginWindup(windup, 7L);
                if (rendered) controller.setupAnim(frame);
                assertTrue(controller.isActive());

                controller.activateWindup(null, 7L);
                assertFalse(controller.isActive());
                assertNull(controller.getTriggeredAnimation(), "clear the queued trigger as well as the live pose");
                controller.setupAnim(frame);
                assertFalse(controller.isActive(), "the next frame must not resurrect the windup");
            }
        }
    }

    @Test
    void missingReplacementCannotStopASupersedingWindupOrUnrelatedActiveWithTheSameClip() {
        var shared = clip(Animation.LoopType.LOOP);
        controller.beginWindup(shared, 7L);
        controller.beginWindup(shared, 8L);
        controller.activateWindup(null, 7L);
        assertTrue(controller.isActive(), "older token cannot stop another cast using the same clip");

        controller.triggerAnimation(shared); // A legacy PLAY replaces the tagged windup.
        controller.activateWindup(null, 8L);
        assertTrue(controller.isActive());
        controller.beginWindup(null, 9L);
        controller.activateWindup(null, 9L);
        assertTrue(controller.isActive(), "a missing windup never tags the unrelated clip");

        controller.beginWindup(shared, 10L);
        controller.resume(shared, 2.0f);
        controller.activateWindup(null, 10L);
        assertTrue(controller.isActive(), "late Resume is not a tagged windup");
    }

    @Test
    void presentActivePlaysWithOrWithoutAnObservedWindup() {
        var windup = clip(Animation.LoopType.LOOP);
        var active = clip(Animation.LoopType.PLAY_ONCE);
        controller.beginWindup(windup, 7L);
        controller.activateWindup(active, 7L);
        controller.setupAnim(frame);
        assertSame(active, controller.getCurrentAnimationInstance());
        controller.activateWindup(null, 7L);
        assertTrue(controller.isActive(), "a completed transition is never still marked as windup");

        var lateActive = clip(Animation.LoopType.PLAY_ONCE);
        controller.activateWindup(lateActive, 8L);
        controller.setupAnim(frame);
        assertSame(lateActive, controller.getCurrentAnimationInstance());
    }

    @Test
    void optionalPhaseCueRoundTripsAndDoesNotRequirePalOnTheClient() {
        var uuid = UUID.randomUUID();
        for (var phase : SkillPosePayload.Windup.Phase.values()) {
            var cue = new SkillPosePayload.Windup(73, uuid, 5_000_000_000L, phase, "test:clip");
            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
            try {
                SkillPosePayload.Windup.STREAM_CODEC.encode(buf, cue);
                var decoded = SkillPosePayload.Windup.STREAM_CODEC.decode(buf);
                assertEquals(cue, decoded);
                assertFalse(buf.isReadable());
                assertFalse(SkillPoseClient.isPalAvailable());
                assertDoesNotThrow(() -> SkillPoseClient.applyWindup(decoded));
            } finally {
                buf.release();
            }
        }
    }

    private static Animation clip(Animation.LoopType type) {
        return new Animation(new ExtraAnimationData(), 8.0f, type, Map.of(),
                new Animation.Keyframes(new SoundKeyframeData[0], new ParticleKeyframeData[0],
                        new CustomInstructionKeyframeData[0]), Map.of(), Map.of());
    }
}
