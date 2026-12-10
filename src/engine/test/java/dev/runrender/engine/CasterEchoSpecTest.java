package dev.runrender.engine;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.CasterEchoSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CasterEchoSpecTest {
    private static String skill(String extra) {
        return """
                {"schema_version":2,"id":"test:echo","stage":{
                  "motion":{"mode":"STATIONARY","cast_range":2},
                  "detector":{"shape":"POINT_SPHERE","radius":1},
                  "cadence":{"mode":"PERIODIC","duration_ticks":6,"interval_ticks":8},
                  "effects":{"damage":0}},
                 "vfx":{"asset":"runrender:aegis_ward"}%s}
                """.formatted(extra);
    }

    @Test void absentMeansNoNewBehaviourAndDefaultsAreBounded() {
        assertNull(SkillJsonReader.parseSkill(skill("")).casterEcho());
        var s = SkillJsonReader.parseSkill(skill(",\"caster_echo\":{\"mode\":\"REPEAT_STRIKE\"}")).casterEcho();
        assertEquals(new CasterEchoSpec(CasterEchoSpec.Mode.REPEAT_STRIKE, 80, 12, 3, 2, 6), s);
    }

    @Test void supportRequiresFilterThatCanTargetItsOwner() {
        String e = ",\"caster_echo\":{\"mode\":\"SUPPORT_HEAL\"}";
        assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(skill(e)));
        assertEquals(CasterEchoSpec.Mode.SUPPORT_HEAL, SkillJsonReader.parseSkill(skill(
                e + ",\"target_filter\":{\"mode\":\"SELF_ONLY\"}")).casterEcho().mode());
    }

    @Test void rejectsUnboundedUnknownAndFractionalOptions() {
        for (String bad : new String[]{"\"max_actions\":9","\"amount\":0","\"range\":13","\"range\":\"6\"",
                "\"interval_ticks\":2","\"duration_ticks\":301","\"max_actions\":2.3","\"skill_id\":\"test:recursive\""}) {
            assertThrows(IllegalArgumentException.class, () -> SkillJsonReader.parseSkill(
                    skill(",\"caster_echo\":{\"mode\":\"REPEAT_STRIKE\"," + bad + "}")), bad);
        }
    }
}
