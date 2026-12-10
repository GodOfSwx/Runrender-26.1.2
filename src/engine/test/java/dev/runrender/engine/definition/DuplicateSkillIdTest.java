package dev.runrender.engine.definition;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DuplicateSkillIdTest {
    private static final String BASE = """
            {"schema_version":2, "stage":{"motion":{"mode":"STATIONARY"}},
             "vfx":{"asset":"demo:flare"}}
            """;

    private static String withId(String id) {
        return BASE.replace("{\"schema_version\"", "{\"id\":\"" + id + "\", \"schema_version\"");
    }

    @Test void declaredAndFilenameIdsConflictWithoutChoosingEitherOwner() {
        var result = SkillPreprocessor.compileCatalog(Map.of(
                "demo:alias", withId("shared"), "demo:shared", BASE, "demo:ok", BASE));
        assertEquals(java.util.Set.of("demo:ok"), result.compiledSkills().keySet());
        var errors = result.diagnostics().stream().filter(Diagnostic::isError).toList();
        assertEquals(1, errors.size(), errors::toString);
        assertEquals("$.id", errors.getFirst().jsonPath());
        assertEquals("demo:shared", errors.getFirst().skillId());
        assertTrue(errors.getFirst().message().contains("data/demo/skills/alias.json"));
        assertTrue(errors.getFirst().message().contains("data/demo/skills/shared.json"));
    }

    @Test void differentEffectiveIdsMayOverlapFilenameAliasesOrUseDistinctNamespaces() {
        var result = SkillPreprocessor.compileCatalog(Map.of(
                "demo:alias", withId("renamed"), "demo:another", withId("alias"), "other:asset", withId("alias")));
        assertFalse(result.hasErrors(), () -> result.diagnostics().toString());
        assertEquals(java.util.Set.of("demo:alias", "demo:renamed", "other:alias"), result.compiledSkills().keySet());
    }

    @Test void substitutionCannotOverwriteAnEarlierSkill() {
        var result = SkillPreprocessor.compileCatalog(Map.of(
                "demo:a", BASE.replace("{\"schema_version\"", "{\"id\":\"${alias}\", \"variables\":{\"alias\":\"demo:z\"}, \"schema_version\""),
                "demo:z", BASE));
        assertTrue(result.hasErrors());
        assertFalse(result.compiledSkills().containsKey("demo:z"));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("Duplicate skill ID 'demo:z'")));
    }

    @Test void abstractOwnersAreAlsoCheckedBeforeInheritanceCanUseThem() {
        var result = SkillPreprocessor.compileCatalog(Map.of(
                "demo:a", "{\"abstract\":true,\"id\":\"base\"}",
                "demo:b", "{\"abstract\":true,\"id\":\"demo:base\"}",
                "demo:child", "{\"extends\":\"base\"}"));
        assertTrue(result.hasErrors());
        assertTrue(result.compiledSkills().isEmpty());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("Duplicate skill ID 'demo:base'")));
    }
}
