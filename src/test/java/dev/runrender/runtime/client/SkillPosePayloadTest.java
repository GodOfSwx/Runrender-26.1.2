package dev.runrender.runtime.client;

import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.loading.UniversalAnimLoader;
import dev.runrender.runtime.network.SkillPosePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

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
}
