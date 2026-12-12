package dev.runrender.lint;

import dev.runrender.engine.definition.CatalogLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

import static org.junit.jupiter.api.Assertions.*;

class PackLintTest {
    @TempDir Path pack;
    private static final String VDF = """
        {"vdf_version":2,"id":"demo:flare","phases":{"show":{"duration":1,"elements":[{"id":"a","duration":1.0,"plane":{"width":1,"height":1}}]}}}
        """;
    private static final String SKILL = """
        {"schema_version":2,"id":"demo:skill","stage":{"motion":{"mode":"STATIONARY"}},
         "vfx":{"asset":"demo:flare"}}
        """;

    void put(String path, String content) throws IOException {
        Path file = pack.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    String check(int expected) {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            int code = PackLint.run(pack, stream);
            String output = bytes.toString(StandardCharsets.UTF_8);
            assertEquals(expected, code, output);
            return output;
        }
    }

    @Test void validCombinedPackWithSingleVdfPasses() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", SKILL);
        assertTrue(check(0).contains("0 error(s)"));
    }

    @Test void serverFileLimitAppliesToDataButNotVdf() throws IOException {
        String file = "data/demo/skills/renamed.json";
        String atLimit = SKILL + " ".repeat(CatalogLimits.MAX_JSON_BYTES - SKILL.length());
        put("assets/demo/vdf/flare.vdf.json", VDF + " ".repeat(CatalogLimits.MAX_JSON_BYTES));
        put(file, atLimit);
        check(0);
        put(file, atLimit + " ");
        String result = check(1);
        assertTrue(result.contains(file + ":$ [ERROR]"), result);
        assertTrue(result.contains(CatalogLimits.MAX_JSON_BYTES + "-byte limit"), result);
    }

    @Test void rejectsVdfOverClientFileLimit() throws IOException {
        int limit = dev.runrender.contract.VdfReadBudget.MAX_FILE_BYTES;
        put("assets/demo/vdf/flare.vdf.json", VDF + " ".repeat(limit + 1 - VDF.length()));
        String result = check(1);
        assertTrue(result.contains("VDF file exceeds " + limit), result);
    }

    @Test void engineConfigAndSkillsShareServerBudgetIndependentlyOfAssets() throws IOException {
        String padding = " ".repeat(CatalogLimits.MAX_JSON_BYTES);
        int count = CatalogLimits.MAX_BUNDLE_BYTES / CatalogLimits.MAX_JSON_BYTES;
        String template = "{\"abstract\":true}";
        for (int i = 1; i < count; i++) {
            put("data/demo/skills/template_" + i + ".json", template + padding.substring(template.length()));
        }
        put("data/runrender/skill_engine.json", "{}" + padding.substring(2));
        put("assets/demo/vdf/flare.vdf.json", VDF);
        check(0);
        put("data/demo/skills/extra.json", template);
        assertTrue(check(1).contains("Catalog"));
    }

    @Test void duplicatePassiveAndReactionIdsReportBothSourcesWithinEachKind() throws IOException {
        String passive = """
                {"id":"demo:buff","rules":[{"hook":"ON_CAST","effects":[{"kind":"HEAL","target":"SELF","amount":1}]}]}
                """;
        String reaction = """
                {"id":"demo:steam","existing":{"tags":["water"]},"incoming":{"tags":["heat"]}}
                """;
        for (String name : new String[]{"one.json", "two.json"}) {
            put("data/demo/skill_passives/" + name, passive);
            put("data/demo/skill_reactions/" + name, reaction);
        }
        String result = check(1);
        assertTrue(result.contains("Duplicate passive ID 'demo:buff'"), result);
        assertTrue(result.contains("Duplicate reaction ID 'demo:steam'"), result);
        for (String kind : new String[]{"skill_passives", "skill_reactions"}) {
            assertTrue(result.contains("data/demo/" + kind + "/one.json"), result);
            assertTrue(result.contains("data/demo/" + kind + "/two.json"), result);
        }
    }

    @Test void duplicateIdsAreOneCompilerErrorNamingBothFiles() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/second.json", SKILL);
        put("data/demo/skills/first.json", SKILL);
        String output = check(1);
        assertTrue(output.contains("1 error(s)"), output);
        assertTrue(output.contains("Duplicate skill ID 'demo:skill'"), output);
        assertTrue(output.contains("data/demo/skills/first.json"), output);
        assertTrue(output.contains("data/demo/skills/second.json"), output);
    }

    @Test void signalMismatchGivesFileAndPathEvenWithOneAssetAndRenamedId() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", SKILL.replace("\"stage\":{", "\"stage\":{\"on_enter_vfx_signal\":\"flash\","));
        String result = check(1);
        assertTrue(result.contains("data/demo/skills/renamed.json:$.stage.on_enter_vfx_signal [ERROR]"), result);
        assertTrue(result.contains("'flash'"), result);
    }

    @Test void usesCatalogPreprocessorRatherThanValidatingEachSkillInIsolation() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/template.json", SKILL.replace("\"id\":\"demo:skill\"", "\"abstract\":true"));
        put("data/demo/skills/child.json", "{\"extends\":\"template\",\"id\":\"demo:child\"}");
        check(0);
    }

    @Test void invalidVdfAndMissingReferenceAreBothReported() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", "{");
        put("data/demo/skills/renamed.json", SKILL);
        String result = check(1);
        assertTrue(result.contains("assets/demo/vdf/flare.vdf.json:$ [ERROR]"), result);
        assertTrue(result.contains("data/demo/skills/renamed.json:$.vfx.asset [ERROR]"), result);
    }

    @Test void missingBezierHandlesFailWithAssetAndControlPointPath() throws IOException {
        var asset = "assets/demo/vdf/flare.vdf.json";
        String broken = """
                {"vdf_version":2,"id":"demo:flare","paths":{"move":{"kind":"BEZIER","segments":[
                  {"p0":[10,0,0],"p3":[13,0,0]}]}},
                 "phases":{"show":{"duration":1,"elements":[
                   {"id":"a","duration":1,"path":"move","plane":{"width":1,"height":1}}]}}}
                """;
        put(asset, broken);
        String result = check(1);
        assertTrue(result.contains(asset + ":$.paths.move.segments[0].p1 [ERROR]"), result);
        assertTrue(result.contains("Required"), result);
        put(asset, broken.replace("\"p3\":", "\"p1\":[11,0,0],\"p2\":[12,0,0],\"p3\":"));
        assertTrue(check(0).contains("0 error(s)"));
    }

    @Test void emptyOrUnrelatedFolderFailsRatherThanPassingSilently() throws IOException {
        put("assets/demo/models/block.json", "{}");
        assertTrue(check(1).contains("No RunRender JSON resources"));
    }
}
