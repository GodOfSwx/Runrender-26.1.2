package dev.runrender.runtime.server;

import dev.runrender.engine.definition.Diagnostic;
import dev.runrender.engine.model.SkillSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class CatalogReloadTest {
    @Test
    void failedCandidateCannotPublishOrNotifyButWarningsCan() {
        var calls = new AtomicInteger();
        var error = new Diagnostic(Diagnostic.Severity.ERROR, "test:broken", "$", "bad skill");
        var warning = new Diagnostic(Diagnostic.Severity.WARNING, "test:ok", "$", "check value");
        var rejected = SkillCatalog.applyManualReload(candidate(error), 2, calls::incrementAndGet);
        assertEquals(2, rejected.skillCount());
        assertEquals(List.of(error.format()), rejected.errors());
        assertEquals(0, calls.get());

        var accepted = SkillCatalog.applyManualReload(candidate(warning), 2, calls::incrementAndGet);
        assertTrue(accepted.errors().isEmpty());
        assertEquals(1, accepted.skillCount());
        assertEquals(1, calls.get());
    }

    private static SkillCatalog.Snapshot candidate(Diagnostic diag) {
        var survivor = dev.runrender.engine.definition.SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:survivor","stage":{"motion":{"mode":"STATIONARY"}},
                 "vfx":{"asset":"test:fx"}}
                """);
        return new SkillCatalog.Snapshot(SkillSpec.EngineResourceConfig.DEFAULT, Map.of(survivor.id(), survivor), List.of(survivor.id()),
                List.of(), List.of(), Map.of(), List.of(diag));
    }
}
