package dev.runrender.lint;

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

    @Test void emptyOrUnrelatedFolderFailsRatherThanPassingSilently() throws IOException {
        put("assets/demo/models/block.json", "{}");
        assertTrue(check(1).contains("No RunRender JSON resources"));
    }
}
