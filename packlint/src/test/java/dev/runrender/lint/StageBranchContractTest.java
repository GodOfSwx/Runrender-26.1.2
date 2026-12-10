package dev.runrender.lint;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StageBranchContractTest {
    @Test void validatesSignalOnGuardedAndFallbackBranches(@TempDir Path pack) throws Exception {
        var vdf = pack.resolve("assets/test/vdf/flare.vdf.json");
        Files.createDirectories(vdf.getParent());
        Files.writeString(vdf, """
                {"vdf_version":2,"id":"test:flare","phases":{"p":{"duration":1,
                 "elements":[{"id":"p","duration":1,"plane":{"width":1,"height":1}}]}}}
                """);
        var skill = pack.resolve("data/test/skills/example.json");
        Files.createDirectories(skill.getParent());
        Files.writeString(skill, """
                {"schema_version":2,"stages":[
                 {"id":"start","motion":{"mode":"STRAIGHT"},"transitions":{"on_entity_hit":[
                  {"when":{"sneaking":true},"to":"end","signal":"first_missing"},
                  {"to":"end","signal":"last_missing"}]}},
                 {"id":"end","motion":{"mode":"STATIONARY"}}],"vfx":{"asset":"test:flare"}}
                """);
        var bytes = new ByteArrayOutputStream();
        try (var stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            assertEquals(1, PackLint.run(pack, stream));
        }
        String output = bytes.toString(StandardCharsets.UTF_8);
        for (int i = 0; i <= 1; i++) {
            assertTrue(output.contains("data/test/skills/example.json:$.stages[0].transitions.on_entity_hit[" + i + "].signal [ERROR]"), output);
        }
    }
}
