package dev.runrender.runtime.client;

import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.animation.AnimationData;
import com.zigythebird.playeranimcore.animation.ExtraAnimationData;
import com.zigythebird.playeranimcore.animation.keyframe.event.CustomKeyFrameEvents;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.CustomInstructionKeyframeData;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.ParticleKeyframeData;
import com.zigythebird.playeranimcore.animation.keyframe.event.data.SoundKeyframeData;
import com.zigythebird.playeranimcore.event.EventResult;
import com.zigythebird.playeranimcore.loading.UniversalAnimLoader;
import dev.runrender.runtime.network.SkillPosePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SkillPosePayloadTest {
    @Test
    void palLoaderParsesInlineOneShotClip() throws Exception {
        String inlineClipJson = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "inline_windup": {
                      "animation_length": 0.4,
                      "bones": {
                        "right_arm": {
                          "rotation": {
                            "0.0": [0, 0, 0],
                            "0.4": [-110, 0, 0]
                          }
                        }
                      }
                    }
                  }
                }
                """;
        try (var stream = new ByteArrayInputStream(inlineClipJson.getBytes(StandardCharsets.UTF_8))) {
            var clips = UniversalAnimLoader.loadAnimations(stream);
            assertEquals(Set.of("inline_windup"), clips.keySet());
            var clip = clips.get("inline_windup");
            assertSame(Animation.LoopType.PLAY_ONCE, clip.loopType());
            assertEquals(8.0f, clip.length(), 0.01f);
            assertTrue(clip.boneAnimations().containsKey("right_arm"));
        }
    }

    @Test
    void skillPosePayloadRoundTripsPlayAndStopAndClientNoOpsWhenPalNotInitialized() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            SkillPosePayload play = SkillPosePayload.play(42, "runrender:inline_windup");
            SkillPosePayload.STREAM_CODEC.encode(buf, play);
            SkillPosePayload decodedPlay = SkillPosePayload.STREAM_CODEC.decode(buf);
            assertEquals(play, decodedPlay);

            SkillPosePayload stop = SkillPosePayload.stop(42);
            SkillPosePayload.STREAM_CODEC.encode(buf, stop);
            SkillPosePayload decodedStop = SkillPosePayload.STREAM_CODEC.decode(buf);
            assertEquals(stop, decodedStop);
            assertEquals("", decodedStop.clipId());

            assertFalse(SkillPoseClient.isPalAvailable());
            assertDoesNotThrow(() -> SkillPoseClient.apply(decodedPlay));
            assertDoesNotThrow(() -> SkillPoseClient.apply(decodedStop));
        } finally {
            buf.release();
        }
    }

    @Test
    void latePoseSnapshotRoundTripsWithoutRequiringPal() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            var snapshot = new SkillPosePayload.Resume(42, UUID.randomUUID(), "runrender:held", 5_000_000_000L);
            SkillPosePayload.Resume.STREAM_CODEC.encode(buf, snapshot);
            var decoded = SkillPosePayload.Resume.STREAM_CODEC.decode(buf);
            assertEquals(snapshot, decoded);
            assertFalse(buf.isReadable());
            assertFalse(SkillPoseClient.isPalAvailable());
            assertDoesNotThrow(() -> SkillPoseClient.resume(decoded));
        } finally {
            buf.release();
        }
    }

    @Test
    void lateObserverSeeksWithoutRestartingCompletedClips() {
        var once = clip(Animation.LoopType.PLAY_ONCE);
        assertEquals(3.0f, PalAnimationBridge.resumeTick(once, 3));
        assertEquals(-1.0f, PalAnimationBridge.resumeTick(once, 8));
        assertEquals(-1.0f, PalAnimationBridge.resumeTick(once, 25));
        assertEquals(1.0f, PalAnimationBridge.resumeTick(clip(Animation.LoopType.LOOP), 25));
        assertEquals(8.0f, PalAnimationBridge.resumeTick(clip(Animation.LoopType.HOLD_ON_LAST_FRAME), 25));
        assertEquals(5.0f, PalAnimationBridge.resumeTick(clip(Animation.LoopType.returnToTickLoop(4)), 25));
    }

    @Test
    void resumedPalClipSkipsPastEventsButPreservesCurrentEventAndNextLoop() {
        var controller = new PalAnimationBridge.SkillPoseController(null);
        var data = new AnimationData(0, 0, false);
        var keyframes = new Animation.Keyframes(new SoundKeyframeData[]{
                new SoundKeyframeData(1.0f, "runrender:seek_past"),
                new SoundKeyframeData(3.0f, "runrender:seek_now"),
                new SoundKeyframeData(5.0f, "runrender:seek_future"),
        }, new ParticleKeyframeData[0], new CustomInstructionKeyframeData[0]);
        var clip = new Animation(new ExtraAnimationData(), 8.0f, Animation.LoopType.LOOP, Map.of(),
                keyframes, Map.of(), Map.of());
        List<Float> events = new ArrayList<>();
        CustomKeyFrameEvents.CustomKeyFrameHandler<SoundKeyframeData> observer = (time, source, frame, sample) -> {
            if (source == controller) events.add(frame.getStartTick());
            return EventResult.PASS;
        };
        CustomKeyFrameEvents.SOUND_KEYFRAME_EVENT.register(observer);
        try {
            // The server may already have wrapped; PAL starts at the current phase of that cycle.
            controller.resume(clip, PalAnimationBridge.resumeTick(clip, 11));
            controller.setupAnim(data);
            assertEquals(List.of(3.0f), events, "A seek skips past but not exactly current events");
            for (int i = 0; i < 6; i++) {
                controller.tick(data);
                controller.setupAnim(data);
            }
            assertEquals(List.of(3.0f, 5.0f, 1.0f), events, "Future events and the next loop are not muted");
            controller.triggerAnimation(clip);
            controller.tick(data);
            controller.setupAnim(data);
            assertEquals(List.of(3.0f, 5.0f, 1.0f, 1.0f), events, "An ordinary trigger has no seek cutoff");
        } finally {
            CustomKeyFrameEvents.SOUND_KEYFRAME_EVENT.unregister(observer);
        }
    }

    private static Animation clip(Animation.LoopType type) {
        return new Animation(null, 8.0f, type, Map.of(), null, Map.of(), Map.of());
    }
}
