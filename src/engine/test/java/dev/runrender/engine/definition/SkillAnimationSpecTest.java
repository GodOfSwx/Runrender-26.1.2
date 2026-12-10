package dev.runrender.engine.definition;

import dev.runrender.engine.model.SkillAnimationSpec;
import dev.runrender.engine.model.SkillSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SkillAnimationSpecTest {
    private static final String BASE_STAGE = """
            "stage": {
              "motion": { "mode": "STATIONARY", "cast_range": 0.0 },
              "detector": { "shape": "POINT_SPHERE", "radius": 3.0 },
              "cadence": { "mode": "DELAYED_CONTACT", "delay_ticks": 0 },
              "effects": { "damage": 4.0 }
            },
            "vfx": { "asset": "runrender:arc_test/sky_strike" }
            """;

    @Test
    void parsesOptionalAnimationBlockAndDefaultsToNone() {
        SkillSpec withoutAnim = SkillJsonReader.parseSkill(
                """
                {
                  "schema_version": 2,
                  "id": "test:no_anim",
                  %s
                }
                """.formatted(BASE_STAGE));
        assertEquals(SkillAnimationSpec.NONE, withoutAnim.animation());
        assertFalse(withoutAnim.animation().hasAny());

        SkillSpec withAnim = SkillJsonReader.parseSkill(
                """
                {
                  "schema_version": 2,
                  "id": "test:with_anim",
                  "animation": {
                    "windup": "runrender:ground_slam_windup",
                    "active": "runrender:ground_slam_impact",
                    "cancel_on_interrupt": false
                  },
                  %s
                }
                """.formatted(BASE_STAGE));
        assertTrue(withAnim.animation().hasAny());
        assertTrue(withAnim.animation().hasWindup());
        assertTrue(withAnim.animation().hasActive());
        assertEquals("runrender:ground_slam_windup", withAnim.animation().windupClip());
        assertEquals("runrender:ground_slam_impact", withAnim.animation().activeClip());
        assertFalse(withAnim.animation().cancelOnInterrupt());
    }

    @Test
    void rejectsMalformedClipIdentifier() {
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(
                """
                {
                  "schema_version": 2,
                  "id": "test:bad_anim",
                  "animation": { "windup": "not_namespaced" },
                  %s
                }
                """.formatted(BASE_STAGE)));
    }

    @Test
    void inheritsAnimationAcrossExtendsChain() {
        var result = SkillPreprocessor.compileCatalog(Map.of(
                "test:base",
                """
                {
                  "schema_version": 2,
                  "id": "test:base",
                  "abstract": true,
                  "animation": {
                    "windup": "runrender:ground_slam_windup",
                    "active": "runrender:ground_slam_impact"
                  },
                  %s
                }
                """.formatted(BASE_STAGE),
                "test:child",
                """
                {
                  "schema_version": 2,
                  "id": "test:child",
                  "extends": "test:base"
                }
                """
        ));
        List<Diagnostic> errors = result.diagnostics().stream().filter(Diagnostic::isError).toList();
        assertTrue(errors.isEmpty(), () -> "Unexpected errors: " + errors);
        SkillSpec child = result.compiledSkills().get("test:child").spec();
        assertEquals("runrender:ground_slam_windup", child.animation().windupClip());
        assertEquals("runrender:ground_slam_impact", child.animation().activeClip());
        assertTrue(child.animation().cancelOnInterrupt());
    }
}
