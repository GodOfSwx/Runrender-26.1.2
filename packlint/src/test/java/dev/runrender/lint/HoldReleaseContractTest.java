package dev.runrender.lint;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SignalPayload;
import dev.runrender.playback.SkillSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HoldReleaseContractTest {
    private static final String RELEASE = "{\"on\":\"SIGNAL\",\"signal\":\"release\",\"to\":\"end\"}";
    private static final String DIAGNOSTIC = "data/test/skills/hold.json:$.vfx.release_signal ";

    @Test void rejectsReleaseSignalInUnreachablePhase(@TempDir Path pack) throws Exception {
        String vdf = vdf(phase("hold", "2", ""), phase("elsewhere", "2", RELEASE));
        var lint = lint(pack, vdf, false);
        assertEquals(1, lint.exitCode(), lint.output());
        assertTrue(lint.output().contains(DIAGNOSTIC + "[ERROR]"), lint.output());
        assertTrue(lint.output().contains("no reachable SIGNAL transition from initial phase 'hold'"), lint.output());
        assertEquals("hold", phaseAfterRelease(vdf, 0.15, 0.2));

        String fixed = vdf(phase("hold", "2", RELEASE), phase("elsewhere", "2", ""));
        var control = lint(pack, fixed, false);
        assertEquals(0, control.exitCode(), control.output());
        assertFalse(control.output().contains(DIAGNOSTIC), control.output());
        assertEquals("end", phaseAfterRelease(fixed, 0.15, 0.2));
    }

    @Test void acceptsPhaseReachedByTimeAndCompleteBeforeRelease(@TempDir Path pack) throws Exception {
        String vdf = vdf(phase("hold", "2", "{\"on\":\"TIME\",\"at\":0.05,\"to\":\"warmup\"}"),
                phase("warmup", "0.05", "{\"on\":\"COMPLETE\",\"to\":\"ready\"}"),
                phase("ready", "2", RELEASE));
        var lint = lint(pack, vdf, true);
        assertEquals(0, lint.exitCode(), lint.output());
        assertFalse(lint.output().contains(DIAGNOSTIC), lint.output());
        assertEquals("end", phaseAfterRelease(vdf, 0.2, 0.4));
    }

    @Test void warnsWhenPhaseIsReachableOnlyAfterAutoRelease(@TempDir Path pack) throws Exception {
        String vdf = vdf(phase("hold", "2", "{\"on\":\"TIME\",\"at\":0.3,\"to\":\"ready\"}"),
                phase("ready", "2", RELEASE));
        var lint = lint(pack, vdf, true);
        assertEquals(0, lint.exitCode(), lint.output());
        assertTrue(lint.output().contains(DIAGNOSTIC + "[WARNING]"), lint.output());
        assertTrue(lint.output().contains("only reachable after auto-release at 4 ticks"), lint.output());
        assertEquals("ready", phaseAfterRelease(vdf, 0.2, 0.4));

        var manual = lint(pack, vdf, false);
        assertEquals(0, manual.exitCode(), manual.output());
        assertFalse(manual.output().contains(DIAGNOSTIC), manual.output());
        assertEquals("end", phaseAfterRelease(vdf, 0.35, 0.4));
    }

    @Test void acceptsPathReachedByAnotherSignal(@TempDir Path pack) throws Exception {
        String vdf = vdf(phase("hold", "2", "{\"on\":\"SIGNAL\",\"signal\":\"open\",\"to\":\"ready\"}"),
                phase("ready", "2", RELEASE));
        var lint = lint(pack, vdf, true);
        assertEquals(0, lint.exitCode(), lint.output());
        assertFalse(lint.output().contains(DIAGNOSTIC), lint.output());
        var session = SkillSession.create(VdfJsonReader.load(vdf));
        session.start();
        assertTrue(session.signal("open"));
        assertTrue(session.signal("release"));
        assertEquals("end", session.currentPhaseId());
    }

    private static String vdf(String... phases) {
        return "{\"vdf_version\":2,\"id\":\"test:hold\",\"initial_phase\":\"hold\",\"phases\":{"
                + String.join(",", phases) + "," + phase("end", "2", "") + "}}";
    }

    private static String phase(String name, String duration, String transitions) {
        return "\"" + name + "\":{\"duration\":" + duration + ",\"elements\":["
                + "{\"id\":\"plane\",\"duration\":2,\"plane\":{\"width\":1,\"height\":1}}],"
                + "\"transitions\":[" + transitions + "]}";
    }

    private static String phaseAfterRelease(String vdf, double releaseTime, double sampleTime) {
        var session = SkillSession.create(VdfJsonReader.load(vdf));
        session.start();
        session.scheduleSignal(releaseTime, SignalPayload.of("release"));
        session.tick(sampleTime);
        return session.currentPhaseId();
    }

    private static LintResult lint(Path pack, String vdf, boolean autoRelease) throws Exception {
        var effect = pack.resolve("assets/test/vdf/hold.vdf.json");
        var skill = pack.resolve("data/test/skills/hold.json");
        Files.createDirectories(effect.getParent());
        Files.createDirectories(skill.getParent());
        Files.writeString(effect, vdf);
        Files.writeString(skill, """
                {"schema_version":2,"charge":{"min_ticks":0,"max_ticks":4,"auto_release_at_max":%s},
                 "stage":{"motion":{"mode":"STRAIGHT","speed_per_tick":1,"max_range":12}},
                 "vfx":{"asset":"test:hold","release_signal":"release"}}
                """.formatted(autoRelease));
        var bytes = new ByteArrayOutputStream();
        try (var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            int exit = PackLint.run(pack, out);
            return new LintResult(exit, bytes.toString(StandardCharsets.UTF_8));
        }
    }

    private record LintResult(int exitCode, String output) {}
}
