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
        return check(expected, false);
    }

    String check(int expected, boolean checkPalClips) {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            int code = PackLint.run(pack, stream, checkPalClips);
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

    @Test void skillCooldownAcceptsBoundaryAndExpressionsButRejectsLargerLiterals() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        String file = "data/demo/skills/renamed.json";
        String skillWithCooldown = SKILL.replace("\"vfx\":", "\"cooldown_ticks\":%s,\"vfx\":");
        for (String value : new String[]{"0", "6000", "\"2 + 3 * charge_ratio\""}) {
            put(file, skillWithCooldown.formatted(value));
            check(0);
        }
        put(file, skillWithCooldown.formatted("6001"));
        String output = check(1);
        assertTrue(output.contains(file + ":$.cooldown_ticks [ERROR]"), output);
    }

    @Test void stageArraysRequireExplicitNonblankStageIds() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        String file = "data/demo/skills/renamed.json";
        String template = """
                {"schema_version":2,"id":"demo:skill","vfx":{"asset":"demo:flare"},
                 "stages":[{%s"motion":{"mode":"STATIONARY"}}]}
                """;
        for (String id : new String[]{"", "\"id\":\"  \","}) {
            put(file, template.formatted(id));
            String output = check(1);
            assertTrue(output.contains(file + ":$.stages[0].id [ERROR]"), output);
        }
        put(file, template.formatted("\"id\":\"main\","));
        check(0);
    }

    @Test void missingPalClipsAreOptInWarningsAtEachPhase() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", animatedSkill("demo:wind", "outside:active"));

        assertTrue(check(0).contains("0 warning(s)"));
        String checked = check(0, true);
        assertTrue(checked.contains("data/demo/skills/renamed.json:$.animation.windup [WARNING]"), checked);
        assertTrue(checked.contains("PAL clip 'demo:wind' not found in this pack root"), checked);
        assertTrue(checked.contains("data/demo/skills/renamed.json:$.animation.active [WARNING]"), checked);
        assertTrue(checked.contains("PAL clip 'outside:active' not found in this pack root"), checked);
        assertTrue(checked.contains("2 warning(s)"), checked);
    }

    @Test void palClipIdentityUsesNamespaceAndAnimationKeyNotFileOrMetadataName() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", animatedSkill("anim:wind", "anim:slash/heavy"));
        put("assets/anim/player_animations/nested/filename.json", """
                {"format_version":"1.8.0","animations":{
                  "wind":{"name":"metadata_ignored","animation_length":1,"bones":{}},
                  "slash/heavy":{"animation_length":1,"bones":{}}
                }}
                """);
        assertTrue(check(0, true).contains("0 warning(s)"));

        put("data/demo/skills/renamed.json", animatedSkill("anim:nested/filename", "anim:metadata_ignored"));
        assertTrue(check(0, true).contains("2 warning(s)"));
    }

    @Test void legacyPalClipsResolveNormalizedNamesAndExplicitUuid() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", animatedSkill("emotes:big_swing", "emotes:46cdaa3e-22a8-4d08-aa61-bec041c390f1"));
        put("assets/emotes/player_animations/one.json", """
                {"name":"Big \\\"Swing\\\"","emote":{"endTick":20,"moves":[]}}
                """);
        put("assets/emotes/player_animations/two.json", """
                {"uuid":"46cdaa3e-22a8-4d08-aa61-bec041c390f1","emote":{"endTick":20,"moves":[]}}
                """);
        assertTrue(check(0, true).contains("0 warning(s)"));
    }

    @Test void unreadablePalDeclarationsWarnWithoutHidingOtherClips() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", animatedSkill("demo:ok", "demo:bad"));
        put("assets/demo/player_animations/ok.json", "{\"animations\":{\"ok\":{\"bones\":{}}}}");
        put("assets/demo/player_animations/bad.json", "{");
        assertTrue(check(0).contains("0 warning(s)"));
        String checked = check(0, true);
        assertTrue(checked.contains("assets/demo/player_animations/bad.json:$ [WARNING] Could not index PAL clips"), checked);
        assertTrue(checked.contains("PAL clip 'demo:bad' not found"), checked);
        assertFalse(checked.contains("PAL clip 'demo:ok' not found"), checked);
    }

    private static String animatedSkill(String windup, String active) {
        return SKILL.replace("\"vfx\":", """
                "animation":{"windup":"%s","active":"%s"},"vfx":
                """.formatted(windup, active));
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

    @Test void vdfTransitionPayloadDependsOnTriggerForBothForms() throws IOException {
        String file = "assets/demo/vdf/flare.vdf.json";
        String valid = """
                {"vdf_version":2,"id":"demo:flare","phases":{
                  "show":{"elements":[{"id":"a","plane":{}}],
                    "next":{"on":"TIME","at":0,"to":"end"},
                    "transitions":[{"on":"SIGNAL","signal":"hit","to":"end"},{"on":"COMPLETE","to":"end"}]},
                  "end":{"elements":[{"id":"b","plane":{}}]}
                }}
                """;
        put(file, valid);
        check(0);
        put(file, valid.replace("\"at\":0,", ""));
        String time = check(1);
        assertTrue(time.contains("$.phases.show.next.at [ERROR]"), time);
        put(file, valid.replace("\"signal\":\"hit\",", ""));
        String signal = check(1);
        assertTrue(signal.contains("$.phases.show.transitions[0].signal [ERROR]"), signal);
        put(file, valid.replace("\"at\":0", "\"at\":-1"));
        check(1);
        put(file, valid.replace("\"hit\"", "\"  \""));
        check(1);
        put(file, valid.replace("\"to\":\"end\"", "\"to\":\"  \""));
        check(1);
    }

    @Test void rejectsOversizedParticlePoolBeforePlayback() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", """
                {"vdf_version":2,"id":"demo:flare","phases":{"show":{"duration":1,"elements":[
                  {"id":"a","duration":1,"emit":{"particle":{"capacity":4096,"lifetime":1}}},
                  {"id":"b","duration":1,"emit":{"particle":{"capacity":1,"lifetime":1}}}
                ]}}}
                """);
        String result = check(1);
        assertTrue(result.contains("assets/demo/vdf/flare.vdf.json:$.phases.show.elements [ERROR]"), result);
        assertTrue(result.contains("Total particle capacity per phase exceeds 4096"), result);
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

    @Test void shortPassiveIdsResolveAcrossDeclarationsAndReferences() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", SKILL.replace("\"stage\":", "\"passive_ids\":[\"buff\",\"runrender:buff\",\"demo:other\"],\"stage\":"));
        put("data/runrender/skill_engine.json", "{\"default_passives\":[\"buff\",\"runrender:buff\"]}");
        put("data/demo/skill_passives/first.json", passive("buff"));
        put("data/demo/skill_passives/second.json", passive("demo:other"));
        check(0);
    }

    @Test void shortAndQualifiedPassiveDeclarationsAreDuplicate() throws IOException {
        put("data/demo/skill_passives/short.json", passive("buff"));
        put("data/demo/skill_passives/qualified.json", passive("runrender:buff"));
        String result = check(1);
        assertTrue(result.contains("Duplicate passive ID 'runrender:buff'"), result);
        assertTrue(result.contains("short.json") && result.contains("qualified.json"), result);
        assertTrue(result.contains("1 error(s)"), result);
    }

    @Test void absentDefaultSkillWarnsWithoutRejectingThePack() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", SKILL);
        put("data/runrender/skill_engine.json", "{\"default_skill\":\"missing\"}");
        String result = check(0);
        assertTrue(result.contains("skill_engine.json:$.default_skill [WARNING]"), result);
        assertTrue(result.contains("'runrender:missing'"), result);
    }

    @Test void checksInteractionSlamAndNestedDisplacementVdfs() throws IOException {
        String path = "data/demo/skills/links.json";
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put(path, """
                {"schema_version":2,"id":"demo:links",
                 "stage":{
                   "motion":{"mode":"STRAIGHT","speed_per_tick":1.2,"max_range":14},
                   "interactions":[{"id":"boost","relation":"ALLY","target_tags":["projectile"],
                     "action":"AMPLIFY","damage_multiplier":1.5,"vfx_asset":"demo:interaction"}],
                   "on_hit_effects":[{"kind":"DISPLACE","displacement":{"mode":"PUSH","on_wall_slam":{
                     "vfx_asset":"demo:nested",
                     "statuses":[{"id":"demo:stun","kind":"STUN","duration_ticks":10,"vfx_asset":"demo:nested_status"}]
                   }}}]
                 },
                 "displacements":[
                   {"mode":"PUSH","on_wall_slam":{"vfx_asset":"slam",
                     "statuses":[{"id":"demo:stun","kind":"STUN","duration_ticks":20,"vfx_asset":"demo:status"}]}},
                   {"mode":"LAUNCH","on_wall_slam":{"enabled":false,"vfx_asset":"demo:disabled"}}
                 ],
                 "vfx":{"asset":"demo:flare","hit_signal":"optional_hit"}}
                """);
        String errors = check(1);
        assertTrue(errors.contains(path + ":$.stage.interactions[0].vfx_asset [ERROR]"), errors);
        assertTrue(errors.contains(path + ":$.stage.on_hit_effects[0].displacement.on_wall_slam.vfx_asset [ERROR]"), errors);
        assertTrue(errors.contains(path + ":$.stage.on_hit_effects[0].displacement.on_wall_slam.statuses[0].vfx_asset [ERROR]"), errors);
        assertTrue(errors.contains(path + ":$.displacements[0].on_wall_slam.vfx_asset [ERROR] Missing VDF 'runrender:slam'"), errors);
        assertTrue(errors.contains(path + ":$.displacements[0].on_wall_slam.statuses[0].vfx_asset [ERROR]"), errors);
        assertTrue(errors.contains("5 error(s)"), errors);

        for (String id : new String[]{"demo:interaction", "demo:nested", "demo:nested_status", "runrender:slam", "demo:status"}) {
            String[] parts = id.split(":", 2);
            put("assets/" + parts[0] + "/vdf/" + parts[1] + ".vdf.json", VDF.replace("demo:flare", id));
        }
        check(0);
    }

    @Test void checksReactionPassiveAndStageStatusVdfLinksWithExactSources() throws IOException {
        String status = """
                {"id":"demo:slow","kind":"STUN","duration_ticks":20,"vfx_asset":"demo:status"}
                """;
        String effect = "{\"kind\":\"APPLY_STATUS\",\"target\":\"SELF\",\"status\":" + status + "}";
        put("assets/demo/vdf/flare.vdf.json", VDF);
        put("data/demo/skills/renamed.json", SKILL.replace("\"stage\":{", "\"stage\":{\"on_hit_effects\":[" + effect + "],"));
        put("data/demo/skill_passives/renamed.json", """
                {"id":"buff","rules":[{"hook":"ON_CAST","effects":[%s]}]}
                """.formatted(effect));
        put("data/demo/skill_reactions/renamed.json", """
                {"id":"runrender:buff","existing":{"tags":["water"]},"incoming":{"tags":["heat"]},
                 "effects":{"vfx_asset":"demo:impact","apply_statuses":[%s],"extra_effects":[%s]}}
                """.formatted(status, effect));
        String result = check(1);
        assertTrue(result.contains("data/demo/skills/renamed.json:$.stage.on_hit_effects[0].status.vfx_asset [ERROR]"), result);
        assertTrue(result.contains("data/demo/skill_passives/renamed.json:$.rules[0].effects[0].status.vfx_asset [ERROR]"), result);
        assertTrue(result.contains("data/demo/skill_reactions/renamed.json:$.effects.vfx_asset [ERROR]"), result);
        assertTrue(result.contains("data/demo/skill_reactions/renamed.json:$.effects.apply_statuses[0].vfx_asset [ERROR]"), result);
        assertTrue(result.contains("data/demo/skill_reactions/renamed.json:$.effects.extra_effects[0].status.vfx_asset [ERROR]"), result);
        assertTrue(result.contains("5 error(s)"), result);
        put("assets/demo/vdf/status.vdf.json", VDF.replace("demo:flare", "demo:status"));
        put("assets/demo/vdf/impact.vdf.json", VDF.replace("demo:flare", "demo:impact"));
        check(0);
    }

    @Test void checksVdfForSelfStatusHitTriggersAtTheirExactPath() throws IOException {
        put("assets/demo/vdf/flare.vdf.json", VDF);
        String file = "data/demo/skills/renamed.json";
        put(file, SKILL.replace("\"vfx\":", """
                "hit_triggers":[{"id":"heal","action":"HEAL_SELF","value":1},
                  {"id":"guard","action":"APPLY_SELF_STATUS",
                   "status":{"id":"demo:guard","kind":"MARK","duration_ticks":20,"vfx_asset":"demo:guard_fx"}}],
                "vfx":
                """));
        String output = check(1);
        assertTrue(output.contains(file + ":$.hit_triggers[1].status.vfx_asset [ERROR] Missing VDF 'demo:guard_fx'"), output);
        assertTrue(output.contains("1 error(s)"), output);
        put("assets/demo/vdf/guard_fx.vdf.json", VDF.replace("demo:flare", "demo:guard_fx"));
        check(0);
    }

    private static String passive(String id) {
        return """
                {"id":"%s","rules":[{"hook":"ON_CAST","effects":[{"kind":"HEAL","target":"SELF","amount":1}]}]}
                """.formatted(id);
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

    @Test void ribbonPoolLimitReportsTheAssetAndDoesNotSilentlyClip() throws IOException {
        String file = "assets/demo/vdf/wide.vdf.json";
        String template = """
                {"vdf_version":2,"id":"demo:wide","phases":{
                  "wide":{"elements":[{"id":"a","ribbon":{"maxPoints":%d}}]},
                  "other":{"elements":[{"id":"b","ribbon":{}},{"id":"c","ribbon":{}},
                                       {"id":"d","ribbon":{}},{"id":"e","ribbon":{}}]}
                }}
                """;
        put(file, template.formatted(6553));
        assertTrue(check(0).contains("0 error(s)"));
        put(file, template.formatted(6554));
        String pool = check(1);
        assertTrue(pool.contains(file + ":$.phases [ERROR]"), pool);
        assertTrue(pool.contains("10 x 6554"), pool);
        put(file, template.formatted(8193));
        String width = check(1);
        assertTrue(width.contains(".ribbon.maxPoints [ERROR]"), width);
        assertTrue(width.contains("2..8192"), width);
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

    @Test void warnsOnlyForAnUnavoidableZeroTimeLoopAtDefaultStart() throws IOException {
        String file = "assets/demo/vdf/flare.vdf.json";
        String template = """
                {"vdf_version":2,"id":"demo:flare","initial_phase":"show","phases":{
                  "show":{"elements":[{"id":"a","plane":{}}],"transitions":[%s]},
                  "next":{"elements":[{"id":"b","plane":{}}],"next":{"on":"TIME","at":0,"to":"show"}},
                  "end":{"elements":[{"id":"c","plane":{}}]}
                }}
                """;
        String loop = "{\"on\":\"TIME\",\"at\":0,\"to\":\"next\"}";
        String exit = "{\"on\":\"TIME\",\"at\":0,\"to\":\"end\"}";
        String signal = "{\"on\":\"SIGNAL\",\"signal\":\"go\",\"to\":\"end\"}";
        String later = "{\"on\":\"TIME\",\"at\":0.1,\"to\":\"next\"}";
        for (String transitions : new String[]{loop, loop + "," + exit, later + "," + loop,
                loop.replace("next", "show")}) {
            put(file, template.formatted(transitions));
            String result = check(0);
            assertTrue(result.contains("$.phases.show [WARNING]"), result);
            assertTrue(result.contains("1 warning(s)"), result);
        }
        for (String transitions : new String[]{"", later, exit + "," + loop, loop + "," + signal, signal}) {
            put(file, template.formatted(transitions));
            assertTrue(check(0).contains("0 warning(s)"), transitions);
        }
    }
}
