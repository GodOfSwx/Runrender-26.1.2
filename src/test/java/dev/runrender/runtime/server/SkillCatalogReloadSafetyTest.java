package dev.runrender.runtime.server;

import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.SkillSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SkillCatalogReloadSafetyTest {
    private static SkillSpec sampleSkill(String id) {
        return SkillJsonReader.parseSkill("""
                {
                  "schema_version": 2,
                  "id": "%s",
                  "display_name": "Sample",
                  "energy_cost": 10,
                  "cooldown_ticks": 20,
                  "stage": {
                    "motion": { "mode": "CASTER_ATTACHED", "range": 6.0 },
                    "detector": { "shape": "RAY_CAPSULE", "radius": 3.0 },
                    "cadence": { "mode": "PERIODIC", "duration_ticks": 10, "interval_ticks": 2 },
                    "effects": { "damage": 4.0 }
                  },
                  "vfx": { "asset": "test:sample" }
                }
                """.formatted(id));
    }

    @Test
    void reloadPreservesActiveCatalogWhenCandidateHasErrors() {
        SkillSpec good = sampleSkill("runrender:good_skill");
        SkillSpec partial = sampleSkill("runrender:partial_skill");
        var active = new SkillCatalog.Snapshot(
                SkillSpec.EngineResourceConfig.DEFAULT,
                Map.of(good.id(), good),
                List.of(good.id()));

        var broken = new SkillCatalog.Snapshot(
                SkillSpec.EngineResourceConfig.DEFAULT,
                Map.of(partial.id(), partial),
                List.of(partial.id()),
                List.of(),
                List.of(),
                List.of(new Diagnostic(Diagnostic.Severity.ERROR, "broken.json", "$.stages", "Invalid stage")));

        var chosen = SkillCatalog.selectSafeSnapshot(active, broken);
        assertSame(active, chosen, "Broken reload must preserve previously active valid catalog");

        var warnOnly = new SkillCatalog.Snapshot(
                SkillSpec.EngineResourceConfig.DEFAULT,
                Map.of(partial.id(), partial),
                List.of(partial.id()),
                List.of(),
                List.of(),
                List.of(new Diagnostic(Diagnostic.Severity.WARNING, "warn.json", "$", "Minor warning")));
        assertSame(warnOnly, SkillCatalog.selectSafeSnapshot(active, warnOnly),
                "Warning-only reload should still activate cleanly");

        var emptyActive = new SkillCatalog.Snapshot(SkillSpec.EngineResourceConfig.DEFAULT, Map.of(), List.of());
        assertSame(broken, SkillCatalog.selectSafeSnapshot(emptyActive, broken),
                "Initial empty catalog should still accept partial candidate");
    }
}
