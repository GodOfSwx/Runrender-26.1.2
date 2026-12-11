package dev.runrender.engine.definition;

import dev.runrender.engine.model.SkillSpec;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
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
    void hudAndToastFieldsAcceptExactlyTheProtocolLimit() {
        String id = "demo:" + "a".repeat(CatalogLimits.MAX_OPTION_CHARS - 5);
        String name = "🎵".repeat(CatalogLimits.MAX_OPTION_CHARS / 2);
        String passive = """
                {"display_name":"%s","rules":[{"hook":"ON_CAST","effects":[{"kind":"HEAL","target":"SELF","amount":1}]}]}
                """;
        String reaction = """
                {"existing":{"tags":["a"]},"incoming":{"tags":["b"]}}
                """;
        var atLimit = SkillPreprocessor.compileBundle(Map.of(), Map.of(id, reaction),
                Map.of(id, passive.formatted(name)), new SkillSpec.EngineResourceConfig(100, 1, id));
        assertFalse(atLimit.hasErrors(), () -> atLimit.diagnostics().toString());
        assertTrue(atLimit.reactions().containsKey(id));
        assertTrue(atLimit.passives().containsKey(id));

        var over = SkillPreprocessor.compileBundle(Map.of(), Map.of(id + "r", reaction),
                Map.of(id + "p", passive.formatted(name + "x")), new SkillSpec.EngineResourceConfig(100, 1, id + "s"));
        var paths = over.diagnostics().stream().filter(Diagnostic::isError).map(d -> d.skillId() + d.jsonPath()).toList();
        assertTrue(paths.contains(id + "r$.id"), paths::toString);
        assertTrue(paths.contains(id + "p$.id"), paths::toString);
        assertTrue(paths.contains(id + "p$.display_name"), paths::toString);
        assertTrue(paths.contains("skill_engine$.default_skill"), paths::toString);
    }

    @Test
    void beamParameterAndSignalLimitsUseTheCorrectPacketAndJsonPath() {
        String skill = """
                {"schema_version":2,"stage":{
                    "motion":{"mode":"CASTER_ATTACHED","range":12},
                    "detector":{"shape":"RAY_CAPSULE"},
                    "cadence":{"mode":"PERIODIC","duration_ticks":20,"interval_ticks":4},
                    "effects":{"length_param":"%s"}},
                 "vfx":{"asset":"test:beam","hit_signal":"%s","charge_param":"%s"}}
                """;
        String param = "p".repeat(CatalogLimits.MAX_VFX_START_PARAM_CHARS);
        String control = "c".repeat(CatalogLimits.MAX_VFX_CONTROL_CHARS);
        var valid = SkillPreprocessor.compileCatalog(Map.of("test:beam", skill.formatted(param, control, control)));
        assertFalse(valid.hasErrors(), () -> valid.diagnostics().toString());
        var invalid = SkillPreprocessor.compileCatalog(Map.of("test:beam",
                skill.formatted(param + "p", control + "c", control + "c")));
        var paths = invalid.diagnostics().stream().filter(Diagnostic::isError).map(Diagnostic::jsonPath).toList();
        assertTrue(paths.contains("$.stage.effects.length_param"), paths::toString);
        assertTrue(paths.contains("$.vfx.hit_signal"), paths::toString);
        assertTrue(paths.contains("$.vfx.charge_param"), paths::toString);
        String defaultDetector = skill.replace("RAY_CAPSULE", "NONE").formatted(param + "p", control, control);
        var fallback = SkillPreprocessor.compileCatalog(Map.of("test:beam", defaultDetector));
        assertTrue(fallback.diagnostics().stream().anyMatch(d -> d.isError()
                && d.jsonPath().equals("$.stage.effects.length_param")), () -> fallback.diagnostics().toString());
    }

    @Test
    void oversizedSignalsOnFallbackBranchesAreNotSkipped() {
        String skill = """
                {"schema_version":2,"stages":[
                  {"id":"start","motion":{"mode":"STRAIGHT"},"transitions":{"on_entity_hit":[
                    {"when":{"sneaking":true},"to":"end","signal":"hit"},
                    {"to":"end","signal":"%s"}]}},
                  {"id":"end","motion":{"mode":"STATIONARY"}}],"vfx":{"asset":"test:fx"}}
                """.formatted("a".repeat(CatalogLimits.MAX_VFX_CONTROL_CHARS + 1));
        var result = SkillPreprocessor.compileCatalog(Map.of("test:branch", skill));
        var paths = result.diagnostics().stream().filter(Diagnostic::isError).map(Diagnostic::jsonPath).toList();
        assertEquals(List.of("$.stages[0].transitions.on_entity_hit[1].signal"), paths);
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
