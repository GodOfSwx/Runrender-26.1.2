package dev.runrender.runtime.client;

import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.loading.UniversalAnimLoader;
import dev.runrender.engine.definition.SkillJsonReader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GroundSlamAnimationTest {
    @Test
    void palCanLoadBothOneShotClipsAndTheirDurationsMatchCastPhases() throws Exception {
        var loader = getClass().getClassLoader();
        try (var json = loader.getResourceAsStream("assets/runrender/player_animations/ground_slam.json");
             var skillJson = loader.getResourceAsStream("pal-ground-slam/data/runrender/skills/demo_ground_slam.json")) {
            assertNotNull(json);
            assertNotNull(skillJson);
            var clips = UniversalAnimLoader.loadAnimations(json);
            var spec = SkillJsonReader.parseSkill(new String(skillJson.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(Set.of("ground_slam_windup", "ground_slam_impact"), clips.keySet());
            var windup = clips.get("ground_slam_windup");
            var impact = clips.get("ground_slam_impact");
            assertSame(Animation.LoopType.PLAY_ONCE, windup.loopType());
            assertSame(Animation.LoopType.PLAY_ONCE, impact.loopType());
            assertTrue(windup.length() >= spec.castPhase().windupTicks());
            assertEquals(spec.castPhase().activeTicks() + spec.castPhase().recoveryTicks(), impact.length(), 0.01);
            assertEquals(0, spec.stages().getFirst().cadence().delayTicks());
            assertTrue(impact.boneAnimations().keySet().containsAll(
                    Set.of("body", "torso", "head", "left_arm", "right_arm", "left_leg", "right_leg")));
        }
    }
}
