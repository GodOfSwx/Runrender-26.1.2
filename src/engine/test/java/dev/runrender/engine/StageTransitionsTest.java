package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.definition.SkillPreprocessor;
import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.model.ConditionSpec;
import dev.runrender.engine.model.StageTransitions;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StageTransitionsTest {
    private static final UUID SELF = new UUID(1, 2);
    private static final UUID HIT = new UUID(3, 4);

    private static String skill(String event, String routes) {
        return """
                {"id":"test:skill","stages":[
                {"id":"start","motion":{"mode":"STRAIGHT"},"transitions":{"%s":%s}},
                {"id":"one","motion":{"mode":"STATIONARY"}},
                {"id":"two","motion":{"mode":"STATIONARY"}}],"vfx":{"asset":"test:a"}}
                """.formatted(event, routes);
    }

    @Test void hitRoutesSelectOnlyFirstMatchIncludingSignalAndExclusion() {
        String json = skill("on_entity_hit", """
                [
                 {"when":{"all_of":[{"airborne":true,"role":"TARGET"},{"left":"target.hp","op":"<","right":10}]},
                  "to":"one","signal":"pop","exclude_trigger_target":true},
                 {"when":{"left":"charge_ratio","op":">=","right":0.5},"to":"two","signal":"release"},
                 {"to":"one","signal":"miss"}]
                """);
        var catalog = SkillPreprocessor.compileCatalog(Map.of("test:skill", json));
        assertTrue(catalog.diagnostics().isEmpty(), catalog.diagnostics().toString());
        var routes = catalog.compiledSkills().get("test:skill").spec().entryStage().transitions().entityHitRoutes();
        var env = new ConditionSpec.EnvironmentFacts();
        var expr = new ExprContext();
        env.targetAirborne = true;
        expr.setStageParams(.5, 1, 1, 1, 0);
        expr.setTarget(5, 20, 4);
        assertEquals(new StageTransitions.Target("one", "pop", true), routes.select(expr, null, SELF, HIT, env, 9));
        assertEquals("release", routes.select(expr, null, SELF, null, env, 9).vfxSignal());
        expr.setTarget(12, 20, 4);
        assertEquals("release", routes.select(expr, null, SELF, HIT, env, 9).vfxSignal());
        expr.setStageParams(.49, 1, 1, 1, 0);
        assertEquals("miss", routes.select(expr, null, SELF, HIT, env, 9).vfxSignal());
    }

    @Test void blockAndExpirySupportSingleConditionalNoMatchAndLegacyDestinations() {
        var env = new ConditionSpec.EnvironmentFacts();
        for (var field : new String[]{"on_block_hit", "on_expire"}) {
            var tr = SkillJsonReader.parseSkill(skill(field, "{\"to\":\"two\",\"when\":{\"sneaking\":true}}"))
                    .entryStage().transitions();
            var routes = field.equals("on_expire") ? tr.expireRoutes() : tr.blockHitRoutes();
            env.selfSneaking = false;
            assertSame(StageTransitions.Target.NONE, routes.select(null, null, SELF, null, env, 9));
            env.selfSneaking = true;
            assertEquals("two", routes.select(null, null, SELF, null, env, 9).nextStageId());
        }
        assertEquals("one", SkillJsonReader.parseSkill(skill("on_expire", "\"one\""))
                .entryStage().transitions().onExpire().nextStageId());
        assertEquals(new StageTransitions.Target("two", "pop", true),
                SkillJsonReader.parseSkill(skill("on_block_hit", "{\"to\":\"two\",\"signal\":\"pop\",\"exclude_trigger_target\":true}"))
                        .entryStage().transitions().onBlockHit());
    }

    private static void reject(String event, String routes, String detail) {
        var ex = assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(skill(event, routes)));
        assertTrue(ex.getMessage().contains(detail), ex.getMessage());
    }

    @Test void rejectsMalformedBranchesUnknownDestinationsAndUnavailableContext() {
        reject("on_entity_hit", "[]", "1 to 32");
        reject("on_entity_hit", "[\"one\"]", "on_entity_hit[0]");
        reject("on_expire", "[{\"to\":\"one\"},{\"to\":\"two\"}]", "fallback must be");
        reject("on_expire", "[{\"to\":\" \"}]", "on_expire[0].to");
        reject("on_expire", "[{\"to\":\"one\",\"whne\":{}}]", "on_expire[0].whne");
        reject("on_entity_hit", "[{\"to\":\"unknown\",\"when\":{\"sneaking\":true}},{\"to\":\"one\"}]", "on_entity_hit[0]");
        reject("on_block_hit", "[{\"to\":\"one\",\"when\":{\"not\":{\"has_status\":\"mark\"}}}]", "on_block_hit[0].when");
        reject("on_expire", "{\"to\":\"one\",\"when\":{\"backstab\":false}}", "on_expire.when");
        reject("on_entity_hit", "{\"to\":\"one\",\"when\":{\"left\":\"overkill_amount\",\"op\":\">\",\"right\":0}}", "overkill_amount");
        reject("on_recast", "[{\"to\":\"one\"}]", "on_recast");
        reject("on_block_hit", "[{\"when\":null,\"to\":\"one\"}]", "on_block_hit[0].when");
        reject("on_expire", "[{\"when\":{\"sneaking\":true},\"to\":\"start\"},{\"to\":\"one\"}]", "Zero-tick");
    }

    @Test void boundedConditionsFailBeforeCompilerOrPreprocessorRecursionCanGrow() {
        String leaf = "{\"sneaking\":true}";
        String atLimit = "{\"not\":".repeat(15) + leaf + "}".repeat(15);
        assertDoesNotThrow(() -> SkillJsonReader.parseSkill(skill("on_expire", "{\"to\":\"one\",\"when\":" + atLimit + "}")));
        reject("on_expire", "{\"to\":\"one\",\"when\":{\"not\":" + atLimit + "}}", "16 levels");
        String wide = String.join(",", Collections.nCopies(256, leaf));
        reject("on_expire", "{\"to\":\"one\",\"when\":{\"all_of\":[" + wide + "]}}", "256 nodes");
        reject("on_expire", "[" + String.join(",", Collections.nCopies(33, "{\"when\":" + leaf + ",\"to\":\"one\"}")) + "]", "1 to 32");
        String deeplyNested = "{\"not\":".repeat(200) + leaf + "}".repeat(200);
        var catalog = SkillPreprocessor.compileCatalog(Map.of("test:skill", skill("on_expire", "{\"to\":\"one\",\"when\":" + deeplyNested + "}")));
        assertTrue(catalog.hasErrors());
        assertTrue(catalog.compiledSkills().isEmpty());
    }
}
