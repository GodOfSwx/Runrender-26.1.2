package dev.runrender.engine.definition;

import dev.runrender.engine.model.SkillSpec;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class CatalogLimitsTest {
    @Test
    void inheritanceLimitIsIndependentOfResolutionOrder() {
        for (boolean parentFirst : new boolean[]{true, false}) {
            Map<String, String> pack = new LinkedHashMap<>();
            String parent = null;
            for (int depth = 0; depth <= CatalogLimits.MAX_EXTENDS_DEPTH + 1; depth++) {
                String id = "test:node_" + (parentFirst ? 100 + depth : 200 - depth);
                pack.put(id, parent == null ? "{\"abstract\":true}"
                        : "{\"abstract\":true,\"extends\":\"" + parent + "\"}");
                parent = id;
            }
            var result = SkillPreprocessor.compileCatalog(pack);
            var errors = result.diagnostics().stream().filter(Diagnostic::isError).toList();
            assertEquals(1, errors.size(), () -> errors.toString());
            assertEquals(parent, errors.getFirst().skillId());
            assertEquals("$.extends", errors.getFirst().jsonPath());
        }
    }

    @Test
    void bundleFitsTheCatalogProtocolOrProducesAnActionableError() {
        String json = "{\"schema_version\":2,\"stage\":{\"motion\":{\"mode\":\"STATIONARY\"}},"
                + "\"vfx\":{\"asset\":\"test:fx\"}}";
        Map<String, String> raw = new LinkedHashMap<>();
        for (int i = 0; i < CatalogLimits.MAX_SKILLS; i++) raw.put("test:s" + i, json);
        var atLimit = SkillPreprocessor.compileBundle(raw, Map.of(), Map.of(), SkillSpec.EngineResourceConfig.DEFAULT);
        assertEquals(CatalogLimits.MAX_SKILLS, atLimit.compiledSkills().size());
        assertFalse(atLimit.hasErrors(), () -> atLimit.diagnostics().toString());
        raw.put("test:extra", json);
        var over = SkillPreprocessor.compileBundle(raw, Map.of(), Map.of(), SkillSpec.EngineResourceConfig.DEFAULT);
        assertTrue(over.diagnostics().stream().anyMatch(d -> d.isError() && d.skillId().equals("<catalog>")));
    }

    @Test
    void uncompressedBytesAndResourceCountsShareAPerReloadBudget() throws IOException {
        var budget = new CatalogLimits.ReadBudget();
        budget.reserveFiles(CatalogLimits.MAX_RESOURCES - 1);
        budget.reserveFiles(1);
        assertThrows(IOException.class, () -> budget.reserveFiles(1));
        byte[] file = new byte[CatalogLimits.MAX_JSON_BYTES];
        for (int i = 0; i < CatalogLimits.MAX_BUNDLE_BYTES / file.length; i++) {
            assertEquals(file.length, budget.readJson(new ByteArrayInputStream(file)).length());
        }
        assertThrows(IOException.class, () -> budget.readJson(new ByteArrayInputStream(new byte[1])));
        assertThrows(IOException.class, () -> new CatalogLimits.ReadBudget()
                .readJson(new ByteArrayInputStream(new byte[CatalogLimits.MAX_JSON_BYTES + 1])));
    }
}
