package dev.runrender.runtime.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.loading.UniversalAnimLoader;
import dev.runrender.engine.definition.SkillJsonReader;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class PalCombatGesturesTest {
    private static final String ASSET = "/assets/runrender/player_animations/combat_gestures.json";
    private static final String DEMOS = "/pal-ground-slam/data/runrender/skills/";

    @Test
    void allThreeDemosBindToOneShotPalClipsAtAuthoritativeCastPhases() throws Exception {
        try (var file = open(ASSET)) {
            var clips = UniversalAnimLoader.loadAnimations(file);
            assertEquals(Set.of("guard_raise", "javelin_prepare", "javelin_release", "palm_prepare", "palm_release"),
                    clips.keySet());
            for (String demo : new String[]{"guard", "javelin", "palm_burst"}) {
                try (var skill = open(DEMOS + "demo_pal_" + demo + ".json")) {
                    var spec = SkillJsonReader.parseSkill(new String(skill.readAllBytes(), StandardCharsets.UTF_8));
                    var bind = spec.animation();
                    assertEquals("runrender:demo_pal_" + demo, spec.id());
                    assertFalse(spec.charge().requiresHold(), "demos should use the windup/active cast path");
                    assertTrue(bind.activeClip().startsWith("runrender:"));
                    var active = clips.get(bind.activeClip().substring("runrender:".length()));
                    assertNotNull(active);
                    assertSame(Animation.LoopType.PLAY_ONCE, active.loopType());
                    assertEquals(spec.castPhase().activeTicks() + spec.castPhase().recoveryTicks(), active.length(), 0.01f);
                    if (spec.castPhase().windupTicks() > 0) {
                        assertTrue(bind.windupClip().startsWith("runrender:"));
                        var windup = clips.get(bind.windupClip().substring("runrender:".length()));
                        assertNotNull(windup);
                        assertTrue(bind.cancelOnInterrupt() && spec.castPhase().cancelable());
                        assertTrue(windup.length() >= spec.castPhase().windupTicks());
                        assertSame(Animation.LoopType.PLAY_ONCE, windup.loopType());
                    } else {
                        assertEquals("guard", demo);
                        assertTrue(bind.windupClip().isEmpty());
                    }
                }
            }
        }
    }

    @Test
    void windupsAndActiveClipsMeetAtTheSamePose() throws Exception {
        try (var file = open(ASSET)) {
            var clips = JsonParser.parseReader(new InputStreamReader(file, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
            assertContinuous(clips, "javelin", "0.40");
            assertContinuous(clips, "palm", "0.35");
        }
    }

    private static void assertContinuous(JsonObject clips, String name, String frame) {
        var windup = clips.getAsJsonObject(name + "_prepare").getAsJsonObject("bones");
        var active = clips.getAsJsonObject(name + "_release").getAsJsonObject("bones");
        assertEquals(windup.keySet(), active.keySet());
        for (String bone : windup.keySet()) {
            var from = windup.getAsJsonObject(bone);
            var to = active.getAsJsonObject(bone);
            assertEquals(from.keySet(), to.keySet());
            for (String track : from.keySet()) {
                assertEquals(from.getAsJsonObject(track).get(frame), to.getAsJsonObject(track).get("0.00"),
                        name + " at commit, " + bone + "/" + track);
            }
        }
    }

    private InputStream open(String path) {
        var stream = getClass().getResourceAsStream(path);
        assertNotNull(stream, path);
        return stream;
    }
}
