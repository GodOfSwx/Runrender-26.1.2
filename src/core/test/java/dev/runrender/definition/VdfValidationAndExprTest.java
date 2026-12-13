package dev.runrender.definition;

import com.google.gson.JsonParser;
import dev.runrender.model.ScalarExpr;
import dev.runrender.model.SkillDefinition;
import dev.runrender.model.Vec3;
import dev.runrender.model.VdfException;
import dev.runrender.model.VdfLimits;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class VdfValidationAndExprTest {
    @Test
    void rejectsUndeclaredParameterNamesAcrossAllElementExpressionSlots() {
        String template = """
                {
                  "vdf_version": 2,
                  "id": "test:undeclared_param",
                  "params": { "known": 1.0 },
                  "phases": {
                    "cast": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "e",
                        "duration": 1.0,
                        %s
                        "billboard": { "width": 1.0, "height": 1.0 }
                      }]
                    }
                  }
                }
                """;
        String[] snippets = {
                "\"offset\": [{ \"param\": \"powr\" }, 0, 0],",
                "\"scale\": [1, { \"add\": [{ \"param\": \"powr\" }, 1] }, 1],",
                "\"rotation\": [0, 0, { \"clamp\": [{ \"param\": \"powr\" }, 0, 1] }],",
                "\"material\": { \"color\": [{ \"sin\": { \"param\": \"powr\" } }, 1, 1] },",
                "\"material\": { \"color\": [1, 1, 1, { \"param\": \"powr\" }] },",
                "\"material\": { \"color\": { \"rgb\": [1, 1, 1], \"alpha\": { \"curve\": [[0, 0], [1, 1]], \"clock\": { \"param\": \"powr\" } } } },",
                "\"emit\": { \"rate\": { \"param\": \"powr\" }, \"particle\": { \"capacity\": 4, \"lifetime\": 0.5 } },"
        };
        for (String snippet : snippets) {
            VdfException ex = assertThrows(VdfException.class, () -> VdfJsonReader.load(template.formatted(snippet)));
            assertEquals("DEF_INVALID", ex.code());
            assertTrue(ex.getMessage().contains("powr"));
        }

        String billboardSpin = """
                {
                  "vdf_version": 2,
                  "id": "test:undeclared_spin",
                  "phases": {
                    "cast": {
                      "duration": 1.0,
                      "elements": [{
                        "id": "e",
                        "duration": 1.0,
                        "billboard": { "width": 1.0, "height": 1.0, "spin": { "param": "missingSpin" } }
                      }]
                    }
                  }
                }
                """;
        assertThrows(VdfException.class, () -> VdfJsonReader.load(billboardSpin));
    }

    @Test
    void rejectsPhasesExceedingMaxEmittersAtParseTime() {
        StringBuilder elements = new StringBuilder();
        for (int i = 0; i <= VdfLimits.MAX_EMITTERS_PER_PHASE; i++) {
            if (i > 0) elements.append(',');
            elements.append("""
                    {"id":"e%d","duration":1.0,"emit":{"burst":1,"particle":{"capacity":2,"lifetime":0.5}}}
                    """.formatted(i));
        }
        String json = """
                {
                  "vdf_version": 2,
                  "id": "test:too_many_emitters",
                  "phases": { "p": { "duration": 1.0, "elements": [%s] } }
                }
                """.formatted(elements);
        assertThrows(VdfException.class, () -> VdfJsonReader.load(json));
    }

    @Test
    void exercisesVdfValidatorAndExprParserBranches() {
        assertThrows(VdfException.class, () -> VdfValidator.parseObject("   "));
        assertThrows(VdfException.class, () -> VdfValidator.parseObject("[]"));
        assertThrows(VdfException.class, () -> VdfValidator.parseObject("{broken"));

        var obj = JsonParser.parseString("""
                {"arr":[1,2],"l":42,"b":false,"v":[1,2,3],"badLong":1.5}
                """).getAsJsonObject();
        assertNull(VdfValidator.optArr(obj, "missing", "$.missing"));
        assertEquals(2, VdfValidator.optArr(obj, "arr", "$.arr").size());
        assertEquals(42L, VdfValidator.optLong(obj, "l", 0L, "$.l"));
        assertEquals(7L, VdfValidator.optLong(obj, "missing", 7L, "$.m"));
        assertThrows(VdfException.class, () -> VdfValidator.optLong(obj, "badLong", 0L, "$.badLong"));
        assertFalse(VdfValidator.optBool(obj, "b", true, "$.b"));
        assertEquals(new Vec3(1, 2, 3), VdfValidator.optVec3(obj, "v", Vec3.ZERO, "$.v"));

        ScalarExpr.EvalContext ctx = () -> 0.5;
        assertEquals(0.0, VdfExprParser.parseScalar(JsonParser.parseString("{\"neg\":0}"), "e").eval(ctx, "e"), 1e-9);
        assertEquals(2.0, VdfExprParser.parseScalar(JsonParser.parseString("{\"abs\":-2}"), "e").eval(ctx, "e"), 1e-9);
        assertEquals(Math.cos(0.5), VdfExprParser.parseScalar(JsonParser.parseString("{\"cos\":{\"time\":\"PHASE\"}}"), "e").eval(ctx, "e"), 1e-9);
        assertEquals(2.0, VdfExprParser.parseScalar(JsonParser.parseString("{\"sqrt\":4}"), "e").eval(ctx, "e"), 1e-9);
        assertEquals(0.5, VdfExprParser.parseScalar(JsonParser.parseString("{\"curve\":[[0,0],[1,1]],\"clock\":\"EFFECT\"}"), "e").eval(ctx, "e"), 1e-9);
        assertThrows(VdfException.class, () -> VdfExprParser.parseScalar(JsonParser.parseString("{}"), "e"));
        assertThrows(VdfException.class, () -> VdfExprParser.parseScalar(JsonParser.parseString("{\"time\":\"BOGUS\"}"), "e"));
        assertThrows(VdfException.class, () -> VdfExprParser.parseScalar(JsonParser.parseString("{\"nope\":1}"), "e"));

        var c1 = VdfExprParser.parseColorCurve(JsonParser.parseString("[[0,[1,0.5,0]],[1,[0,1,0.5,0.5]]]"), "c");
        assertNotNull(c1);
        var c2 = VdfExprParser.parseColorCurve(JsonParser.parseString("[{\"time\":0,\"color\":[1,1,1,1]}]"), "c");
        assertNotNull(c2);
        assertThrows(VdfException.class, () -> VdfExprParser.parseColorCurve(JsonParser.parseString("[42]"), "c"));
    }

    @Test
    void rejectsTransitionWithMissingOrBlankTargetPhase() {
        String missingTo = """
                {
                  "vdf_version": 2,
                  "id": "test:missing_to",
                  "phases": {
                    "p": {
                      "duration": 1.0,
                      "elements": [{ "id": "e", "duration": 1.0, "plane": { "width": 1.0, "height": 1.0 } }],
                      "transitions": [{ "on": "COMPLETE" }]
                    }
                  }
                }
                """;
        VdfException exMissing = assertThrows(VdfException.class, () -> VdfJsonReader.load(missingTo));
        assertEquals("DEF_INVALID", exMissing.code());
        assertTrue(exMissing.path().endsWith(".to"));

        String blankTo = """
                {
                  "vdf_version": 2,
                  "id": "test:blank_to",
                  "phases": {
                    "p": {
                      "duration": 1.0,
                      "elements": [{ "id": "e", "duration": 1.0, "plane": { "width": 1.0, "height": 1.0 } }],
                      "transitions": [{ "on": "COMPLETE", "to": "   " }]
                    }
                  }
                }
                """;
        VdfException exBlank = assertThrows(VdfException.class, () -> VdfJsonReader.load(blankTo));
        assertEquals("DEF_INVALID", exBlank.code());
        assertTrue(exBlank.path().endsWith(".to"));

        VdfException exModel = assertThrows(VdfException.class, () ->
                new SkillDefinition.TransitionSpec(SkillDefinition.TransitionTrigger.COMPLETE, 0.0, null, null, null));
        assertEquals("MODEL_TRANSITION", exModel.code());
    }

    @Test
    void phaseDurationAllowsAutomaticAndShortTimingsButNotNegativeValues() {
        String template = """
                {"vdf_version":2,"id":"test:duration","phases":{"p":{%s
                  "elements":[{"id":"a","delay":0.25,"duration":0.5,"plane":{}}]
                }}}
                """;
        for (String field : new String[]{"", "\"duration\":0,"}) {
            assertEquals(0.75, VdfJsonReader.load(template.formatted(field)).phase("p").effectiveDuration());
        }
        assertEquals(0.02, VdfJsonReader.load(template.formatted("\"duration\":0.02,")).phase("p").effectiveDuration());
        for (String value : new String[]{"-0.001", "\"1\"", "1e999"}) {
            var ex = assertThrows(VdfException.class,
                    () -> VdfJsonReader.load(template.formatted("\"duration\":" + value + ",")));
            assertEquals("phases.p.duration", ex.path());
        }
    }

    @Test
    void eachScalarHasOneOperatorExceptForAnOptionalCurveClock() {
        String template = """
                {"vdf_version":2,"id":"test:operators","params":{"amp":1},"phases":{"p":{"elements":[
                  {"id":"a","plane":{},"scale":[%s,1,1]}
                ]}}}
                """;
        for (String expr : new String[]{
                "{\"curve\":[[0,0],[1,1]],\"clock\":{\"mul\":[{\"time\":\"life\"},{\"param\":\"amp\"}]}}",
                "{\"curve\":1,\"clock\":\"Element_Age\"}", "{\"curve\":1}", "{\"neg\":{\"abs\":3}}"}) {
            assertDoesNotThrow(() -> VdfJsonReader.load(template.formatted(expr)), expr);
        }
        for (String expr : new String[]{"{}", "{\"clock\":1}", "{\"foo\":1}", "{\"param\":\"  \"}",
                "{\"sin\":1,\"neg\":0}", "{\"abs\":1,\"clock\":0}", "{\"cos\":{\"abs\":1,\"sin\":2}}",
                "{\"curve\":1,\"clock\":\"not_a_clock\"}", "{\"curve\":1,\"clock\":1,\"extra\":2}"}) {
            assertThrows(VdfException.class, () -> VdfJsonReader.load(template.formatted(expr)), expr);
        }
    }
}
